/*
 * Copyright 2026 Atos Secure Digital GmbH
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License, version 3,
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package solutions.dirx.identity.connector.sdk.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.UpdateRequest;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;

class JdbcStructuredMappingTest {

    private String url;
    private JdbcConnector connector;

    @BeforeEach
    void setUp() throws ConnectorException {
        url = TestDatabase.create();
        connector = new JdbcConnector();
        connector.init(ConnectorContext.of("jdbc-test", TestDatabase.structuredConfiguration(url).build()));
    }

    @AfterEach
    void tearDown() {
        connector.close();
    }

    @Test
    void schemaReportsComplexAndMultiValuedAttributes() throws ConnectorException {
        ObjectClassInfo user = connector.schema().objectClass("User").orElseThrow();
        assertEquals(List.of("ID", "userName", "name", "emails", "roles"),
                user.attributes().stream().map(AttributeInfo::name).toList());
        AttributeInfo name = user.attribute("name").orElseThrow();
        assertTrue(name.isComplex() && !name.multiValued());
        assertEquals(List.of("givenName", "familyName"),
                name.subAttributes().stream().map(AttributeInfo::name).toList());
        AttributeInfo emails = user.attribute("emails").orElseThrow();
        assertTrue(emails.isComplex() && emails.multiValued());
        assertEquals(List.of("value", "type", "primary"),
                emails.subAttributes().stream().map(AttributeInfo::name).toList());
        AttributeInfo roles = user.attribute("roles").orElseThrow();
        assertTrue(!roles.isComplex() && roles.multiValued());
    }

    @Test
    void scalarChildTableNeedsExactlyOneValueColumn() {
        JdbcConnector bad = new JdbcConnector();
        try {
            bad.init(ConnectorContext.of("jdbc-test", TestDatabase.structuredConfiguration(url)
                    .property(JdbcConnector.PROP_CHILD_TABLES, "User.phones=user_phone:user_id:scalar").build()));
            assertEquals(ErrorCode.CONFIGURATION,
                    assertThrows(ConnectorException.class, () -> bad.schema()).getErrorCode());
        } catch (ConnectorException e) {
            throw new AssertionError(e);
        } finally {
            bad.close();
        }
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class, () -> new JdbcConnector().init(
                ConnectorContext.of("jdbc-test", TestDatabase.structuredConfiguration(url)
                        .property(JdbcConnector.PROP_CHILD_TABLES, "Nobody.phones=user_phone:user_id").build())))
                .getErrorCode());
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class, () -> new JdbcConnector().init(
                ConnectorContext.of("jdbc-test", TestDatabase.structuredConfiguration(url)
                        .property(JdbcConnector.PROP_CHILD_TABLES, "User.phones=user_phone").build())))
                .getErrorCode());
    }

    @Test
    void elementMatchBecomesOneExistsSubquery() throws ConnectorException {
        SqlFilterTranslator translator = new SqlFilterTranslator(connector.table("User"), connector.childTables("User"));
        SqlFragment sql = translator.translate(new SearchFilter.ElementMatch("emails", new SearchFilter.And(List.of(
                new SearchFilter.Equals("type", "work"), new SearchFilter.Equals("primary", Boolean.TRUE)))));
        assertEquals("EXISTS (SELECT 1 FROM \"USER_EMAIL\" WHERE \"USER_EMAIL\".\"USER_ID\" = \"USERS\".\"ID\" "
                + "AND ((\"TYPE\" = ? AND \"IS_PRIMARY\" = ?)))", sql.sql());
        assertEquals(List.of("work", Boolean.TRUE), sql.parameters());
        SqlFragment leaf = translator.translate(new SearchFilter.Equals("roles", "admin"));
        assertEquals("EXISTS (SELECT 1 FROM \"USER_ROLE\" WHERE \"USER_ROLE\".\"USER_ID\" = \"USERS\".\"ID\" "
                + "AND (\"ROLE\" = ?))", leaf.sql());
    }

    @Test
    void selectorsUpdateMatchingRowsAndRollBackWithoutMatch() throws ConnectorException {
        connector.create(new CreateRequest("User", Identifier.of("u1"), List.of(
                Attribute.of("name", ComplexValue.of("givenName", "Barbara")),
                new Attribute("emails", List.of(
                        ComplexValue.of("value", "w@example.com", "type", "work", "primary", true),
                        ComplexValue.of("value", "h@example.com", "type", "home"))),
                new Attribute("roles", List.of("admin", "user")))));

        connector.update(new UpdateRequest("User", Identifier.of("u1"), List.of(
                Modification.add("emails[type eq \"home\"]", ComplexValue.of("primary", true)),
                Modification.replace("roles[value eq \"user\"]", "auditor"))));
        ConnectorObject o = read("u1");
        assertEquals(java.util.Set.of(ComplexValue.of("value", "w@example.com", "type", "work", "primary", false),
                ComplexValue.of("value", "h@example.com", "type", "home", "primary", true)),
                java.util.Set.copyOf(o.attribute("emails").orElseThrow().values()));
        assertEquals(List.of("admin", "auditor"), o.attribute("roles").orElseThrow().values().stream().sorted().toList());

        ConnectorException e = assertThrows(ConnectorException.class, () -> connector.update(
                new UpdateRequest("User", Identifier.of("u1"), List.of(
                        Modification.replace("name.familyName", "Jensen"),
                        Modification.remove("roles"),
                        Modification.replace("emails[type eq \"other\"].value", "x@example.com")))));
        assertEquals(ErrorCode.NO_SUCH_ATTRIBUTE, e.getErrorCode());
        ConnectorObject unchanged = read("u1");
        assertEquals(o.attribute("roles"), unchanged.attribute("roles"));
        assertEquals(List.of(ComplexValue.of("givenName", "Barbara")), unchanged.attribute("name").orElseThrow().values());

        connector.delete(new solutions.dirx.identity.connector.sdk.api.DeleteRequest("User", Identifier.of("u1")));
        assertTrue(search(new SearchFilter.Equals("roles", "admin")).isEmpty());
    }

    @Test
    void primaryResetKeepsUpdatedElementAndIsNullSafe() throws ConnectorException {
        connector.create(new CreateRequest("User", Identifier.of("u2"), List.of(
                new Attribute("emails", List.of(
                        ComplexValue.of("value", "h@example.com", "type", "home"),
                        ComplexValue.of("value", "w@example.com", "type", "work", "primary", true),
                        ComplexValue.of("value", "n@example.com", "primary", true))))));

        ConnectorException e = assertThrows(ConnectorException.class, () -> connector.update(
                new UpdateRequest("User", Identifier.of("u2"), List.of(
                        Modification.replace("emails[type eq \"other\"].primary", true)))));
        assertEquals(ErrorCode.NO_SUCH_ATTRIBUTE, e.getErrorCode());
        assertEquals(2, read("u2").attribute("emails").orElseThrow().values().stream()
                .filter(v -> Boolean.TRUE.equals(((ComplexValue) v).first("primary").orElse(null))).count());

        connector.update(new UpdateRequest("User", Identifier.of("u2"), List.of(
                Modification.replace("emails[type eq \"home\"]",
                        ComplexValue.of("value", "x@example.com", "type", "work", "primary", true)))));
        assertEquals(java.util.Set.of(ComplexValue.of("value", "x@example.com", "type", "work", "primary", true),
                ComplexValue.of("value", "w@example.com", "type", "work", "primary", false),
                ComplexValue.of("value", "n@example.com", "primary", false)),
                java.util.Set.copyOf(read("u2").attribute("emails").orElseThrow().values()));
    }

    @Test
    void addWithoutSelectorSkipsValuesContainedInCurrentElements() throws ConnectorException {
        connector.create(new CreateRequest("User", Identifier.of("u3"), List.of(
                Attribute.of("emails", ComplexValue.of("value", "x@example.com", "type", "work")))));

        connector.update(new UpdateRequest("User", Identifier.of("u3"), List.of(
                Modification.add("emails", ComplexValue.of("value", "x@example.com")))));
        assertEquals(List.of(ComplexValue.of("value", "x@example.com", "type", "work")),
                read("u3").attribute("emails").orElseThrow().values());

        connector.update(new UpdateRequest("User", Identifier.of("u3"), List.of(
                Modification.add("emails",
                        ComplexValue.of("value", "y@example.com", "type", "home"),
                        ComplexValue.of("value", "y@example.com")))));
        assertEquals(3, read("u3").attribute("emails").orElseThrow().values().size());
    }

    private ConnectorObject read(String id) throws ConnectorException {
        List<ConnectorObject> hits = new ArrayList<>();
        connector.search(SearchRequest.read("User", Identifier.of(id)), hits::add);
        assertEquals(1, hits.size());
        return hits.getFirst();
    }

    private List<ConnectorObject> search(SearchFilter filter) throws ConnectorException {
        List<ConnectorObject> hits = new ArrayList<>();
        connector.search(SearchRequest.of("User", filter), hits::add);
        return hits;
    }
}