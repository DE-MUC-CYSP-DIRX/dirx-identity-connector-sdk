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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class AttributePathTest {

    private static final String ENTERPRISE = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";

    @ParameterizedTest
    @ValueSource(strings = {
        "userName",
        "name.givenName",
        "emails[type eq \"work\"]",
        "emails[type eq \"work\"].value",
        "emails[type eq \"work\" and primary eq true].value",
        "emails[not (type eq \"home\") or value co \"@x\"]",
        "emails[value pr]",
        "addresses[postalCode ge 1000 and postalCode lt 2.5]",
        "members[value eq \"2819c223\"]",
        ENTERPRISE + ":department",
        ENTERPRISE + ":manager.value",
        "urn:ietf:params:scim:schemas:core:2.0:User:emails[type eq \"a\\\"b\"].value",
    })
    void roundTrips(String text) {
        AttributePath path = AttributePath.parse(text);
        assertEquals(path, AttributePath.parse(path.toString()));
    }

    @Test
    void parsesComponents() {
        AttributePath p = AttributePath.parse("emails[type eq \"work\"].value");
        assertEquals("emails", p.attribute());
        assertEquals(Filters.eq("type", "work"), p.selector());
        assertEquals("value", p.subAttribute());
        assertEquals("emails[type eq \"work\"].value", p.toString());

        AttributePath ext = AttributePath.parse(ENTERPRISE + ":manager.value");
        assertEquals(ENTERPRISE + ":manager", ext.attribute());
        assertEquals("manager", ext.simpleName());
        assertEquals(ENTERPRISE, ext.schemaUri().orElseThrow());
        assertEquals("value", ext.subAttribute());
        assertTrue(ext.hasAttribute(ENTERPRISE.toUpperCase(java.util.Locale.ROOT) + ":MANAGER"));

        AttributePath plain = AttributePath.parse("name.givenName");
        assertEquals("name", plain.attribute());
        assertNull(plain.selector());
        assertFalse(plain.hasSelector());
        assertTrue(plain.hasSubAttribute());
    }

    @Test
    void parsesTypedLiterals() {
        AttributePath p = AttributePath.parse("x[a eq true and b eq 42 and c eq 1.5 and d eq 9999999999]");
        assertEquals(Filters.and(Filters.eq("a", Boolean.TRUE), Filters.eq("b", 42),
                Filters.eq("c", new BigDecimal("1.5")), Filters.eq("d", 9999999999L)), p.selector());
    }

    @Test
    void valueSelectorsOnScalars() {
        Modification m = Modification.removeValues("mail", "a@x", "b@x");
        assertEquals("mail[value eq \"a@x\" or value eq \"b@x\"]", m.path().toString());
        Modification c = Modification.removeValues("emails", ComplexValue.of("type", "work", "value", "a@x"));
        assertEquals("emails[type eq \"work\" and value eq \"a@x\"]", c.path().toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", " ", "1abc", "a b", "a.b.c", "emails[type eq \"x\"", "emails[type eq null]",
        "emails[type eq \"x\"]value", "emails[type eq \"x\"].", "emails[type]", "emails[type eq x]",
        "emails[sub[type eq \"x\"]]", "emails[a.b eq \"x\"]", "emails[type eq \"x\"] or 1 eq 1",
        "a\"b", "a;drop", "emails[type eq \"x\")]", "emails[(type eq \"x\"]",
    })
    void rejectsInvalidPaths(String text) {
        assertThrows(IllegalArgumentException.class, () -> AttributePath.parse(text));
    }

    @Test
    void rejectsInvalidComponents() {
        assertThrows(IllegalArgumentException.class, () -> AttributePath.of("a", "b.c"));
        assertThrows(IllegalArgumentException.class,
                () -> new AttributePath("a", Filters.elementMatch("x", Filters.eq("y", "z")), null));
        assertThrows(IllegalArgumentException.class, () -> new AttributePath("a", Filters.approx("x", "y"), null));
        assertThrows(IllegalArgumentException.class, () -> new AttributePath("a", Filters.eq("x.y", "z"), null));
    }

    @Test
    void filterParseAndFormat() {
        SearchFilter f = Filters.parse("emails[type eq \"work\" and value co \"@x\"] and not (active eq false)"
                + " or name.familyName sw \"Je\"");
        assertEquals(Filters.or(
                Filters.and(Filters.elementMatch("emails", Filters.and(Filters.eq("type", "work"),
                        Filters.contains("value", "@x"))), Filters.not(Filters.eq("active", false))),
                Filters.startsWith("name.familyName", "Je")), f);
        assertEquals(f, Filters.parse(Filters.format(f)));
    }
}