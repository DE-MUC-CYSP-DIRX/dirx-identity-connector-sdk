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

package solutions.dirx.identity.connector.sdk.flat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static solutions.dirx.identity.connector.sdk.flat.FlatFixtures.ENTERPRISE;
import static solutions.dirx.identity.connector.sdk.flat.FlatFixtures.USER;
import static solutions.dirx.identity.connector.sdk.flat.FlatFixtures.element;
import static solutions.dirx.identity.connector.sdk.flat.FlatFixtures.eq;
import static solutions.dirx.identity.connector.sdk.flat.FlatFixtures.projection;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;

/** The create/read table of the flat projection, cell by cell. */
class FlatProjectionCreateReadTest {

    private final FlatProjection p;

    FlatProjectionCreateReadTest() throws ConnectorException {
        p = projection();
    }

    private List<Attribute> create(Attribute... flat) throws ConnectorException {
        return p.toStructured(USER, List.of(flat));
    }

    private SearchFilter filter(String name, Object value) throws ConnectorException {
        return p.toStructured(USER, eq(name, value));
    }

    private Set<String> toGet(String... names) throws ConnectorException {
        return p.toStructuredAttributesToGet(USER, List.of(names));
    }

    private List<Attribute> read(List<String> names, Attribute... structured) throws ConnectorException {
        return p.toFlat(USER, List.of(structured), names);
    }

    @Test
    void subAttributeOfSingleValuedComplex() throws ConnectorException {
        assertEquals(List.of(Attribute.of("name", ComplexValue.of("givenName", "Barbara", "familyName", "Jensen"))),
                create(Attribute.of("name.givenName", "Barbara"), Attribute.of("name.familyName", "Jensen")));
        assertEquals(eq("name.givenName", "x"), filter("name.givenName", "x"));
        assertEquals(Set.of("name.givenName"), toGet("name.givenName"));
        Attribute name = Attribute.of("name", ComplexValue.of("givenName", "Barbara", "familyName", "Jensen"));
        assertEquals(List.of(Attribute.of("name.givenName", "Barbara")), read(List.of("name.givenName"), name));
        assertEquals(List.of(Attribute.of("name.givenName", "Barbara"), Attribute.of("name.familyName", "Jensen")),
                read(List.of(), name));
    }

    @Test
    void typedValue() throws ConnectorException {
        assertEquals(List.of(Attribute.of("emails", ComplexValue.of("type", "work", "value", "a@example.com"))),
                create(Attribute.of("emails@work", "a@example.com")));
        assertEquals(element("emails", eq("type", "work"), eq("value", "x")), filter("emails@work", "x"));
        assertEquals(Set.of("emails"), toGet("emails@work"));
        Attribute emails = new Attribute("emails", List.of(
                ComplexValue.of("value", "a@example.com", "type", "work", "primary", true),
                ComplexValue.of("value", "b@example.com", "type", "home")));
        assertEquals(List.of(Attribute.of("emails@work", "a@example.com")), read(List.of("emails@work"), emails));
        assertEquals(List.of(Attribute.of("emails@work", "a@example.com"), Attribute.of("emails@work.primary", "true"),
                Attribute.of("emails@home", "b@example.com")), read(List.of(), emails));
    }

    @Test
    void typedSubAttributesMergeIntoOneElement() throws ConnectorException {
        assertEquals(List.of(new Attribute("addresses", List.of(
                        ComplexValue.of("type", "work", "locality", "Munich", "region", "Bavaria"),
                        ComplexValue.of("type", "home", "locality", "Berlin")))),
                create(Attribute.of("addresses@work.locality", "Munich"), Attribute.of("addresses@home.locality", "Berlin"),
                        Attribute.of("addresses@work.region", "Bavaria")));
        assertEquals(element("addresses", eq("type", "work"), eq("locality", "x")),
                filter("addresses@work.locality", "x"));
        assertEquals(Set.of("addresses"), toGet("addresses@work.locality"));
        Attribute addresses = Attribute.of("addresses", ComplexValue.of("type", "work", "locality", "Munich"));
        assertEquals(List.of(Attribute.of("addresses@work.locality", "Munich")),
                read(List.of("addresses@work.locality"), addresses));
        assertEquals(List.of(Attribute.of("addresses@work.locality", "Munich")), read(List.of(), addresses));
    }

    @Test
    void typedNamesTakeOneValue() {
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> create(Attribute.of("emails@work", "a@example.com", "b@example.com")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
        assertThrows(ConnectorException.class, () -> create(Attribute.of("emails@work", "a@example.com"),
                Attribute.of("emails@work.value", "b@example.com")));
    }

    @Test
    void subAttributeOfMultiValuedComplex() throws ConnectorException {
        assertEquals(List.of(new Attribute("members", List.of(ComplexValue.of("value", "a"), ComplexValue.of("value", "b")))),
                create(Attribute.of("members.value", "a", "b")));
        assertEquals(eq("members.value", "x"), filter("members.value", "x"));
        assertEquals(Set.of("members.value"), toGet("members.value"));
        Attribute members = new Attribute("members", List.of(ComplexValue.of("value", "a", "type", "User"),
                ComplexValue.of("value", "b", "type", "Group")));
        assertEquals(List.of(Attribute.of("members.value", "a", "b")), read(List.of("members.value"), members));
        assertEquals(List.of(Attribute.of("members.value", "a", "b"), Attribute.of("members.type", "User", "Group")),
                read(List.of(), members), "reference attributes are never typed");
    }

    @Test
    void untypedElementsAggregate() throws ConnectorException {
        Attribute emails = new Attribute("emails", List.of(ComplexValue.of("value", "a@example.com", "type", "work"),
                ComplexValue.of("value", "b@example.com"), ComplexValue.of("value", "c@example.com", "type", "home")));
        assertEquals(List.of(Attribute.of("emails@work", "a@example.com"), Attribute.of("emails.value", "b@example.com"),
                Attribute.of("emails@home", "c@example.com")), read(List.of(), emails));
        assertEquals(List.of(Attribute.of("emails.value", "a@example.com", "b@example.com", "c@example.com")),
                read(List.of("emails.value"), emails), "requested alone, attr.sub has all elements");
        assertEquals(List.of(Attribute.of("emails@work", "a@example.com"),
                        Attribute.of("emails.value", "b@example.com", "c@example.com")),
                read(List.of("emails@work", "emails.value"), emails), "attr.sub has the elements of no typed name");
    }

    @Test
    void jsonObjectStrings() throws ConnectorException {
        assertEquals(List.of(new Attribute("emails", List.of(
                        ComplexValue.of("value", "a@example.com", "type", "work", "primary", true),
                        ComplexValue.of("value", "plain@example.com")))),
                create(Attribute.of("emails", "{\"value\":\"a@example.com\",\"type\":\"work\",\"primary\":true}",
                        "plain@example.com")));
        assertEquals(eq("emails", "x"), filter("emails", "x"));
        assertEquals(Set.of("emails"), toGet("emails"));
        Attribute emails = Attribute.of("emails", ComplexValue.of("value", "a@example.com", "type", "work",
                "primary", true));
        assertEquals(List.of(Attribute.of("emails", "{\"value\":\"a@example.com\",\"type\":\"work\",\"primary\":true}")),
                read(List.of("emails"), emails));
        assertTrue(read(List.of(), emails).stream().noneMatch(a -> a.hasName("emails")),
                "JSON only if requested explicitly");
        ConnectorException e = assertThrows(ConnectorException.class, () -> create(Attribute.of("emails", "{broken")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
    }

    @Test
    void qualifiedNames() throws ConnectorException {
        List<Attribute> expected = List.of(Attribute.of(ENTERPRISE + ":department", "Sales"));
        assertEquals(expected, create(Attribute.of(ENTERPRISE + ".department", "Sales")));
        assertEquals(expected, create(Attribute.of(ENTERPRISE + "::department", "Sales")));
        assertEquals(expected, create(Attribute.of(ENTERPRISE + ":department", "Sales")));
        assertEquals(eq(ENTERPRISE + ":department", "x"), filter(ENTERPRISE + ".department", "x"));
        assertEquals(Set.of(ENTERPRISE + ":department"), toGet(ENTERPRISE + "::department"));
        assertEquals(expected, read(List.of(), expected.getFirst()));
        assertEquals(List.of(Attribute.of(ENTERPRISE + ":manager", ComplexValue.of("value", "boss"))),
                create(Attribute.of(ENTERPRISE + ".manager.value", "boss")), "known schema resolves the dot form");
        assertEquals(List.of(Attribute.of(ENTERPRISE + ":manager.value", "boss")),
                read(List.of(), Attribute.of(ENTERPRISE + ":manager", ComplexValue.of("value", "boss"))));
    }

    @Test
    void valuesStayStrings() throws ConnectorException {
        assertEquals(List.of(Attribute.of("active", "true")), create(Attribute.of("active", "true")));
        assertEquals(eq("active", "true"), filter("active", "true"));
        assertEquals(Set.of("active"), toGet("active"));
        assertEquals(List.of(Attribute.of("active", "true")), read(List.of("active"), Attribute.of("active", true)));
    }

    @Test
    void stringHint() throws ConnectorException {
        assertEquals(List.of(Attribute.of("employeeNumber", "42")), create(Attribute.of("employeeNumber{s}", 42)));
        assertEquals(eq("employeeNumber", "42"), filter("employeeNumber{s}", 42));
        assertEquals(Set.of("employeeNumber"), toGet("employeeNumber{s}"));
        assertEquals(List.of(Attribute.of("employeeNumber{s}", "42")),
                read(List.of("employeeNumber{s}"), Attribute.of("employeeNumber", "42")));
    }

    @Test
    void readValuesBecomeCanonicalText() throws ConnectorException {
        SecretValue secret = SecretValue.of("s3cr3t");
        assertEquals(List.of(Attribute.of("roles", "1.50", "42", "AQI="), Attribute.of("password", secret)),
                read(List.of(), new Attribute("roles", List.of(new BigDecimal("1.50"), 42L, new byte[] {1, 2})),
                        Attribute.of("password", secret)));
    }

    @Test
    void filtersKeepStructure() throws ConnectorException {
        SearchFilter flat = new SearchFilter.And(List.of(new SearchFilter.Not(eq("emails@work", "x")),
                new SearchFilter.Present("name.givenName"),
                new SearchFilter.Substring("emails@home", "a", List.of(), null),
                new SearchFilter.ElementMatch("emails@work", eq("primary", true)),
                new SearchFilter.ElementMatch("emails", eq("primary", true))));
        SearchFilter expected = new SearchFilter.And(List.of(
                new SearchFilter.Not(element("emails", eq("type", "work"), eq("value", "x"))),
                new SearchFilter.Present("name.givenName"),
                element("emails", eq("type", "home"), new SearchFilter.Substring("value", "a", List.of(), null)),
                element("emails", eq("type", "work"), eq("primary", true)),
                new SearchFilter.ElementMatch("emails", eq("primary", true))));
        assertEquals(expected, p.toStructured(USER, flat));
    }

    @Test
    void rejectsNamesThatDoNotFitTheSchema() {
        for (String name : List.of("title@work", "title.sub", "name@work", "emails@", "a.b.c")) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> create(Attribute.of(name, "x")), name);
            assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode(), name);
        }
    }

    @Test
    void opaqueNamesPassUnchanged() throws ConnectorException {
        assertEquals(List.of(Attribute.of("Last Name", "Jensen")), create(Attribute.of("Last Name", "Jensen")));
        assertEquals(eq("Last Name", "x"), filter("Last Name", "x"));
        assertEquals(List.of(Attribute.of("Last Name", "Jensen")),
                read(List.of("Last Name"), Attribute.of("Last Name", "Jensen")));
    }

    @Test
    void emptyAttributesAreSkipped() throws ConnectorException {
        assertTrue(create(Attribute.of("title")).isEmpty());
        assertFalse(read(List.of("title", "emails@work"), Attribute.of("title", "Boss")).stream()
                .anyMatch(a -> a.hasName("emails@work")));
    }
}
