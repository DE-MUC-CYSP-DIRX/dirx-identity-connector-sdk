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

package solutions.dirx.identity.connector.sdk.api.model;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelTest {

    @Test
    void attributeValidatesValueTypes() {
        assertThrows(IllegalArgumentException.class, () -> Attribute.of("x", 1.5d));
        assertThrows(NullPointerException.class, () -> Attribute.of("x", (Object) null));
        assertThrows(IllegalArgumentException.class, () -> Attribute.of(" ", "v"));
        Attribute a = Attribute.of("Mail", "a@b", 7L, true, "x".getBytes(StandardCharsets.UTF_8));
        assertTrue(a.hasName("mail"));
        assertEquals(List.of("a@b", "7", "true", "x"), a.strings());
    }

    @Test
    void attributeComparesBinaryValuesByContent() {
        byte[] raw = {1, 2};
        Attribute a = Attribute.of("b", (Object) raw);
        raw[0] = 9;
        assertEquals(Attribute.of("b", (Object) new byte[] {1, 2}), a);
        assertEquals(Attribute.of("b", (Object) new byte[] {1, 2}).hashCode(), a.hashCode());
        assertNotEquals(a, Attribute.of("b", (Object) new byte[] {1, 3}));
    }

    @Test
    void secretValueIsMaskedAndClearable() {
        SecretValue s = SecretValue.of("pa$$");
        assertEquals("****", s.toString());
        assertEquals("pa$$", s.reveal());
        assertArrayEquals("pa$$".getBytes(StandardCharsets.UTF_8), s.revealUtf8());
        assertEquals(SecretValue.of("pa$$"), s);
        assertEquals("pw=[****]", Attribute.of("pw", s).toString());
        s.clear();
        assertTrue(s.isCleared());
        assertThrows(IllegalStateException.class, s::reveal);
        SecretValue s2 = SecretValue.of("other");
        assertFalse(s.equals(s2));
        s2.clear();
        assertEquals(s, s2);
    }

    @Test
    void secretValueEqualsIsSafeUnderConcurrentClear() throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            SecretValue a = SecretValue.of("secret-" + i);
            SecretValue b = SecretValue.of("secret-" + i);
            Thread clearer = new Thread(a::clear);
            clearer.start();
            // Must never throw IllegalStateException even if clear() races with equals()
            a.equals(b);
            b.equals(a);
            clearer.join();
        }
    }

    @Test
    void connectorObjectLooksUpCaseInsensitively() {
        ConnectorObject o = ConnectorObject.builder("user", Identifier.of("42"))
                .attribute("givenName", "Ann")
                .attribute("empty")
                .attribute("withNull", java.util.Arrays.asList("x", null))
                .build();
        assertEquals("Ann", o.firstString("GIVENNAME").orElseThrow());
        assertFalse(o.attribute("empty").isPresent());
        assertEquals(List.of("x"), o.attribute("withnull").orElseThrow().strings());
    }

    @Test
    void operationOptionsAreCaseInsensitive() {
        OperationOptions o = OperationOptions.builder().add("PageSize", "10").add("sort", "a", "b").build();
        assertEquals("10", o.get("pagesize").orElseThrow());
        assertEquals(List.of("a", "b"), o.getAll("SORT"));
        assertTrue(OperationOptions.empty().isEmpty());
    }

    @Test
    void modificationFactories() {
        Modification m = Modification.remove("member");
        assertEquals(Modification.Operation.REMOVE, m.operation());
        assertTrue(m.values().isEmpty());
        assertTrue(Modification.replace("pw", SecretValue.of("x")).hasName("PW"));
        assertThrows(IllegalArgumentException.class, () -> Modification.add("a", (Object[]) null));
        assertThrows(IllegalArgumentException.class, () -> Modification.replace("a"));
        assertThrows(IllegalArgumentException.class,
                () -> new Modification(Modification.Operation.REMOVE, AttributePath.of("a"), List.of("x")));

        byte[] raw = {1, 2, 3};
        Modification m1 = Modification.add("cert", (Object) raw);
        raw[0] = 9;
        Modification m2 = Modification.add("cert", (Object) new byte[] {1, 2, 3});
        assertEquals(m1, m2);
        assertEquals(m1.hashCode(), m2.hashCode());
        assertTrue(m1.toString().contains("<3 bytes>"));
    }

    @Test
    void schemaLookups() {
        Schema s = Schema.of(Schema.ObjectClassInfo.of("user",
                Schema.AttributeInfo.of("id", Schema.AttributeType.STRING).asReadOnly(),
                Schema.AttributeInfo.of("password", Schema.AttributeType.SECRET)));
        Schema.AttributeInfo id = s.objectClass("USER").orElseThrow().attribute("ID").orElseThrow();
        assertFalse(id.creatable());
        assertFalse(s.objectClass("user").orElseThrow().attribute("password").orElseThrow().readable());
    }

    @Test
    void complexValues() {
        byte[] raw = {1, 2};
        ComplexValue a = ComplexValue.of("Type", "work", "cert", raw);
        raw[0] = 9;
        ComplexValue b = ComplexValue.of("cert", new byte[] {1, 2}, "type", "work");
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertEquals("work", a.first("TYPE").orElseThrow());
        ((byte[]) a.first("cert").orElseThrow())[1] = 7;
        assertEquals(b, a);
        assertNotEquals(a, ComplexValue.of("type", "home"));
        assertThrows(IllegalArgumentException.class, () -> ComplexValue.of("p", SecretValue.of("x")));
        assertThrows(IllegalArgumentException.class, () -> ComplexValue.of("a", "1", "A", "2"));
        assertTrue(new ComplexValue(List.of(Attribute.of("x"))).isEmpty());
        assertTrue(ComplexValue.of("a", "1").without("A").isEmpty());
        assertEquals(List.of("z"), ComplexValue.of("a", "1").with("a", List.of("z")).attribute("a").orElseThrow().values());
        assertThrows(UnsupportedOperationException.class, () -> a.attributes().clear());
    }

    @Test
    void modificationValueCountsAndRemoveValues() {
        Modification add = Modification.add("emails[type eq \"work\"].value", "a@x");
        assertEquals(AttributePath.parse("emails[type eq \"work\"].value"), add.path());
        assertTrue(add.hasName("EMAILS"));
        assertThrows(IllegalArgumentException.class, () -> Modification.removeValues("mail"));
        assertThrows(IllegalArgumentException.class, () -> Modification.removeValues("cert", (Object) new byte[] {1}));
        assertThrows(IllegalArgumentException.class, () -> Modification.removeValues("pw", SecretValue.of("x")));
        assertThrows(IllegalArgumentException.class,
                () -> Modification.removeValues("x", ComplexValue.of("a", ComplexValue.of("b", "c"))));
        Modification r = Modification.removeValues("mail", "a");
        assertEquals(Modification.Operation.REMOVE, r.operation());
        assertEquals(Filters.eq("value", "a"), r.path().selector());
    }

    @Test
    void structureCheckRejectsSubAttributeFilterLeaves() throws Exception {
        var e = assertThrows(solutions.dirx.identity.connector.sdk.api.ConnectorException.class,
                () -> StructureCheck.requireScalar(solutions.dirx.identity.connector.sdk.api.SearchRequest.of("User",
                        Filters.or(Filters.eq("mail", "a"), Filters.not(Filters.eq("name.givenName", "x"))))));
        assertEquals(solutions.dirx.identity.connector.sdk.api.ErrorCode.INVALID_REQUEST, e.getErrorCode());
        StructureCheck.requireScalar(solutions.dirx.identity.connector.sdk.api.SearchRequest.of("User",
                Filters.eq("urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department", "x")));
    }

    @Test
    void structureCheckRejectsSubAttributePathsOnCreate() {
        var e = assertThrows(solutions.dirx.identity.connector.sdk.api.ConnectorException.class,
                () -> StructureCheck.requireScalar(new solutions.dirx.identity.connector.sdk.api.CreateRequest(
                        "User", Identifier.of("u1"), List.of(Attribute.of("mail.value", "a@example.com")))));
        assertEquals(solutions.dirx.identity.connector.sdk.api.ErrorCode.INVALID_REQUEST, e.getErrorCode());
    }
}