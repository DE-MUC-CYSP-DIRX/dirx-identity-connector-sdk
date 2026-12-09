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
import static solutions.dirx.identity.connector.sdk.flat.FlatFixtures.schema;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;

/** Hints, the mode without schema, aliases, JSON attributes and the schema conversions. */
class FlatProjectionOptionsTest {

    @Test
    void hintsTypeValuesWithAndWithoutTargetSchema() throws ConnectorException {
        for (FlatProjection p : List.of(projection(), projection(null))) {
            assertEquals(List.of(Attribute.of("active", true), Attribute.of("level", 42L),
                            Attribute.of("ratio", new BigDecimal("1.5")), Attribute.of("code", "7")),
                    p.toStructured(USER, List.of(Attribute.of("active{b}", " TRUE "), Attribute.of("level{n}", "42"),
                            Attribute.of("ratio{n}", "1.5"), Attribute.of("code{s}", 7))));
            assertEquals(List.of(Modification.replace("emails[type eq \"work\"].primary", true)),
                    p.toStructuredModifications(USER, List.of(FlatModification.replace("emails@work.primary{b}", "true")),
                            ConnectorObject.builder(USER, Identifier.of("1"))
                                    .attribute("emails", ComplexValue.of("type", "work", "value", "w")).build()));
            assertEquals(element("emails", eq("type", "work"), eq("primary", false)),
                    p.toStructured(USER, eq("emails@work.primary{b}", "false")));
        }
    }

    @Test
    void invalidHintedValuesAreRejectedWithoutTheValue() throws ConnectorException {
        FlatProjection p = projection();
        for (Attribute a : List.of(Attribute.of("active{b}", "secret-yes"), Attribute.of("level{n}", "secret-12a"))) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> p.toStructured(USER, List.of(a)));
            assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
            assertFalse(String.valueOf(e.getMessage()).contains("secret"), e.getMessage());
        }
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> p.toStructured(USER, eq("active{b}", "secret-yes")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
    }

    @Test
    void withoutSchemaNamesDecideTheShape() throws ConnectorException {
        FlatProjection p = projection(null);
        assertEquals(List.of(Attribute.of("title", "a", "b"),
                        Attribute.of("name", ComplexValue.of("givenName", "Barbara")),
                        Attribute.of("emails", ComplexValue.of("type", "work", "value", "w")),
                        Attribute.of(ENTERPRISE + ":department", "Sales"),
                        Attribute.of("phones", "{\"value\":\"1\"}")),
                p.toStructured(null, List.of(Attribute.of("title", "a", "b"), Attribute.of("name.givenName", "Barbara"),
                        Attribute.of("emails@work", "w"), Attribute.of(ENTERPRISE + ".department", "Sales"),
                        Attribute.of("phones", "{\"value\":\"1\"}"))));
        assertEquals(List.of(Modification.remove("title[value eq \"a\"]")),
                p.toStructuredModifications(null, List.of(FlatModification.delete("title", "a")), null),
                "a plain name is multi-valued: no current value needed");
        assertEquals(Set.of("name"), p.requiredAttributes(null, List.of(FlatModification.delete("name.givenName", "x"))));
        assertEquals(Set.of("emails"), p.requiredAttributes(null, List.of(FlatModification.add("emails@work", "x"))));
        assertEquals(List.of(Attribute.of("emails@work", "w"), Attribute.of("name.givenName", "Barbara")),
                p.toFlat(null, List.of(Attribute.of("emails", ComplexValue.of("type", "work", "value", "w")),
                        Attribute.of("name", ComplexValue.of("givenName", "Barbara"))), List.of()));
    }

    @Test
    void jsonAttributesWithoutSchema() throws ConnectorException {
        FlatProjection p = projection(null, FlatProjection.JSON_ATTRIBUTES, "phones");
        assertEquals(List.of(Attribute.of("phones", ComplexValue.of("value", "1", "type", "work"))),
                p.toStructured(null, List.of(Attribute.of("phones", "{\"value\":\"1\",\"type\":\"work\"}"))));
        assertEquals(List.of(Attribute.of("phones", ComplexValue.of("value", "1"), ComplexValue.of("value", "2"))),
                p.toStructured(null, List.of(Attribute.of("phones.value", "1", "2"))),
                "sub names of a JSON attribute are multi-valued");
        assertEquals(List.of(Attribute.of("phones", "{\"value\":\"AQI=\"}")),
                p.toFlat(null, List.of(Attribute.of("phones", ComplexValue.of("value", new byte[] {1, 2}))),
                        List.of("phones")), "byte[] becomes Base64 inside JSON");
    }

    @Test
    void aliasesApplyOnWriteReadFilterAndAttributesToGet() throws ConnectorException {
        FlatProjection p = projection(schema(), FlatProjection.ATTRIBUTE_ALIASES,
                "mail=emails@work, firstName=name.givenName, dept=" + ENTERPRISE + ":department, addr=addresses");
        assertEquals(List.of(Attribute.of("emails", ComplexValue.of("type", "work", "value", "w")),
                        Attribute.of("name", ComplexValue.of("givenName", "Barbara")),
                        Attribute.of(ENTERPRISE + ":department", "Sales"),
                        Attribute.of("addresses", ComplexValue.of("type", "home", "locality", "Berlin"))),
                p.toStructured(USER, List.of(Attribute.of("mail", "w"), Attribute.of("FIRSTNAME", "Barbara"),
                        Attribute.of("dept", "Sales"), Attribute.of("addr@home.locality", "Berlin"))));
        assertEquals(element("emails", eq("type", "work"), eq("value", "x")), p.toStructured(USER, eq("mail", "x")));
        assertEquals(Set.of("emails", "name.givenName", ENTERPRISE + ":department"),
                p.toStructuredAttributesToGet(USER, List.of("mail", "firstName", "dept")));
        List<Attribute> structured = List.of(Attribute.of("emails", ComplexValue.of("type", "work", "value", "w")),
                Attribute.of("name", ComplexValue.of("givenName", "Barbara")),
                Attribute.of(ENTERPRISE + ":department", "Sales"),
                Attribute.of("addresses", ComplexValue.of("type", "home", "locality", "Berlin")));
        assertEquals(List.of(Attribute.of("mail", "w"), Attribute.of("firstName", "Barbara"),
                        Attribute.of("dept", "Sales"), Attribute.of("addr@home.locality", "Berlin")),
                p.toFlat(USER, structured, List.of()));
        assertEquals(List.of(Attribute.of("mail", "w")), p.toFlat(USER, structured, List.of("mail")));
        assertEquals(List.of(Modification.replace("emails[type eq \"work\"].value", "x")),
                p.toStructuredModifications(USER, List.of(FlatModification.replace("mail", "x")),
                        new ConnectorObject(USER, Identifier.of("1"), structured)));
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> p.toStructured(USER, List.of(Attribute.of("mail@home", "x"))));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode(), "alias target is typed already");
    }

    @Test
    void invalidConfigurationIsRejected() {
        for (String[] props : List.of(new String[] {FlatProjection.ATTRIBUTE_ALIASES, "mail"},
                new String[] {FlatProjection.ATTRIBUTE_ALIASES, "=emails"},
                new String[] {FlatProjection.ATTRIBUTE_ALIASES, "mail@work=emails"},
                new String[] {FlatProjection.ATTRIBUTE_ALIASES, "a=b@"},
                new String[] {FlatProjection.ATTRIBUTE_ALIASES, "mail=emails, MAIL=emails@work"},
                new String[] {FlatProjection.JSON_ATTRIBUTES, "emails.value"},
                new String[] {FlatProjection.JSON_ATTRIBUTES, "emails@work"})) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> projection(schema(), props),
                    String.join(" ", props));
            assertEquals(ErrorCode.CONFIGURATION, e.getErrorCode());
        }
    }

    @Test
    void flatSchemaListsDerivedNames() throws ConnectorException {
        Schema flat = projection(schema(), FlatProjection.ATTRIBUTE_ALIASES, "mail=emails@work").toFlat(schema());
        ObjectClassInfo oc = flat.objectClass(USER).orElseThrow();
        AttributeInfo emails = oc.attribute("emails").orElseThrow();
        assertEquals(AttributeType.STRING, emails.type());
        assertTrue(emails.multiValued());
        assertTrue(emails.subAttributes().isEmpty());
        assertTrue(oc.attribute("emails.value").orElseThrow().multiValued());
        assertEquals(AttributeType.BOOLEAN, oc.attribute("emails.primary").orElseThrow().type());
        assertEquals(List.of("work", "home"), oc.attribute("emails.type").orElseThrow().canonicalValues());
        AttributeInfo work = oc.attribute("emails@work").orElseThrow();
        assertFalse(work.multiValued());
        assertFalse(oc.attribute("emails@home.primary").orElseThrow().multiValued());
        assertTrue(oc.attribute("emails@work.type").isEmpty());
        assertTrue(oc.attribute("emails@work.value").isEmpty());
        assertFalse(oc.attribute("name.givenName").orElseThrow().multiValued());
        assertTrue(oc.attribute("members.value").orElseThrow().multiValued());
        assertTrue(oc.attribute("members@User").isEmpty(), "no typed names for references");
        assertTrue(oc.attribute("addresses@work").isEmpty(), "no canonical type values");
        assertTrue(oc.attribute(ENTERPRISE + ":department").isPresent());
        AttributeInfo display = oc.attribute(ENTERPRISE + ":manager.displayName").orElseThrow();
        assertFalse(display.creatable() || display.updatable());
        assertFalse(oc.attribute("userName").orElseThrow().multiValued());
        assertEquals("mail", oc.attribute("mail").orElseThrow().name());
        assertFalse(oc.attribute("mail").orElseThrow().multiValued());
    }

    @Test
    void deriveSchemaFromFlatNames() {
        Schema derived = FlatProjection.deriveSchema(USER, List.of("id", "active{b}", "level{n}", "name.givenName",
                "name.familyName", "emails@work", "emails@home.primary", "phones", "Last Name",
                ENTERPRISE + ".department"), List.of("phones"));
        ObjectClassInfo oc = derived.objectClass(USER).orElseThrow();
        assertEquals(List.of("id", "active", "level", "name", "emails", "phones", "Last Name", ENTERPRISE + ":department"),
                oc.attributes().stream().map(AttributeInfo::name).toList());
        AttributeInfo id = oc.attribute("id").orElseThrow();
        assertEquals(AttributeType.STRING, id.type());
        assertTrue(id.multiValued());
        assertEquals(AttributeType.BOOLEAN, oc.attribute("active").orElseThrow().type());
        assertEquals(AttributeType.DECIMAL, oc.attribute("level").orElseThrow().type());
        AttributeInfo name = oc.attribute("name").orElseThrow();
        assertTrue(name.isComplex());
        assertFalse(name.multiValued());
        assertEquals(List.of("givenName", "familyName"), name.subAttributes().stream().map(AttributeInfo::name).toList());
        AttributeInfo emails = oc.attribute("emails").orElseThrow();
        assertTrue(emails.isComplex() && emails.multiValued());
        assertEquals(List.of("value", "display", "type", "primary"),
                emails.subAttributes().stream().map(AttributeInfo::name).toList());
        assertEquals(List.of("work", "home"), emails.subAttribute("type").orElseThrow().canonicalValues());
        assertEquals(AttributeType.BOOLEAN, emails.subAttribute("primary").orElseThrow().type());
        AttributeInfo phones = oc.attribute("phones").orElseThrow();
        assertTrue(phones.isComplex() && phones.multiValued());
        assertTrue(phones.subAttribute("type").orElseThrow().canonicalValues().isEmpty());
        assertFalse(oc.attribute("Last Name").orElseThrow().isComplex());
    }

    @Test
    void deriveSchemaRejectsConflicts() {
        assertThrows(IllegalArgumentException.class,
                () -> FlatProjection.deriveSchema(USER, List.of("name", "name.givenName"), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> FlatProjection.deriveSchema(USER, List.of("emails", "emails@work"), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> FlatProjection.deriveSchema(USER, List.of("emails@work", "emails"), List.of()));
        assertTrue(FlatProjection.deriveSchema(USER, List.of("emails", "emails@work"), List.of("emails"))
                .objectClass(USER).orElseThrow().attribute("emails").orElseThrow().isComplex());
        assertThrows(IllegalArgumentException.class,
                () -> FlatProjection.deriveSchema(USER, List.of("emails@"), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> FlatProjection.deriveSchema(USER, List.of("a"), List.of("a.b")));
    }

    @Test
    void derivedSchemaRoundTrips() throws ConnectorException {
        List<String> columns = List.of("userName", "name.givenName", "emails@work", "emails@work.primary{b}", "roles");
        Schema derived = FlatProjection.deriveSchema(USER, columns, List.of());
        FlatProjection p = projection(derived);
        List<Attribute> flat = List.of(Attribute.of("userName", "bjensen"), Attribute.of("name.givenName", "Barbara"),
                Attribute.of("emails@work", "w"), Attribute.of("emails@work.primary{b}", "true"),
                Attribute.of("roles", "a", "b"));
        List<Attribute> structured = p.toStructured(USER, flat);
        assertEquals(List.of(Attribute.of("userName", "bjensen"),
                        Attribute.of("name", ComplexValue.of("givenName", "Barbara")),
                        Attribute.of("emails", ComplexValue.of("type", "work", "value", "w", "primary", true)),
                        Attribute.of("roles", "a", "b")), structured);
        assertEquals(flat, p.toFlat(USER, structured, columns));
    }

    @Test
    void bareJsonNameMergesWithTypedNamesInAnyOrder() throws ConnectorException {
        FlatProjection p = projection(FlatProjection.deriveSchema(USER, List.of("emails@work", "emails"),
                List.of("emails")));
        Attribute typed = Attribute.of("emails@work", "w");
        Attribute json = Attribute.of("emails", "{\"type\":\"work\",\"value\":\"w\"}", "{\"type\":\"home\",\"value\":\"h\"}");
        List<Attribute> expected = List.of(Attribute.of("emails",
                ComplexValue.of("type", "work", "value", "w"), ComplexValue.of("type", "home", "value", "h")));
        assertEquals(expected, p.toStructured(USER, List.of(typed, json)));
        assertEquals(expected, p.toStructured(USER, List.of(json, typed)));
    }
}
