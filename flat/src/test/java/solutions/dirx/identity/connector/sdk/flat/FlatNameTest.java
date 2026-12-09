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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class FlatNameTest {

    private static final String ENTERPRISE = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";

    /** name, canonical name, structured attribute, structured path. */
    static Stream<Arguments> namingTable() {
        return Stream.of(
                Arguments.of("userName", "userName", "userName", "userName"),
                Arguments.of("name.givenName", "name.givenName", "name", "name.givenName"),
                Arguments.of("emails@work", "emails@work", "emails", "emails"),
                Arguments.of("emails@work.value", "emails@work", "emails", "emails"),
                Arguments.of("addresses@work.locality", "addresses@work.locality", "addresses", "addresses"),
                Arguments.of("members.value", "members.value", "members", "members.value"),
                Arguments.of("emails", "emails", "emails", "emails"),
                Arguments.of(ENTERPRISE + ":department", ENTERPRISE + ":department", ENTERPRISE + ":department",
                        ENTERPRISE + ":department"),
                Arguments.of(ENTERPRISE + ":manager.value", ENTERPRISE + ":manager.value", ENTERPRISE + ":manager",
                        ENTERPRISE + ":manager.value"),
                Arguments.of("employeeNumber{s}", "employeeNumber", "employeeNumber", "employeeNumber"),
                Arguments.of("members.$ref", "members.$ref", "members", "members.$ref"));
    }

    @ParameterizedTest
    @MethodSource("namingTable")
    void rendersNamingTable(String name, String canonical, String attribute, String path) {
        FlatName n = FlatName.parse(name);
        assertAll(name,
                () -> assertEquals(canonical, n.canonicalName()),
                () -> assertEquals(attribute, n.structuredAttribute()),
                () -> assertEquals(path, n.structuredPath()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        ENTERPRISE + ":department",
        ENTERPRISE + "::department",
        ENTERPRISE + ".department"})
    void normalizesUrnSeparators(String name) {
        FlatName n = FlatName.parse(name);
        assertEquals(ENTERPRISE, n.schema());
        assertEquals("department", n.attribute());
        assertEquals(ENTERPRISE + ":department", n.canonicalName());
    }

    @Test
    void resolvesDotSeparatorWithKnownSchemas() {
        FlatName dotted = FlatName.parse(ENTERPRISE + ".manager.value", ENTERPRISE::equals);
        assertEquals(ENTERPRISE, dotted.schema());
        assertEquals("manager", dotted.attribute());
        assertEquals("value", dotted.subAttribute());

        FlatName colon = FlatName.parse(ENTERPRISE + ":manager.value", ENTERPRISE::equals);
        assertEquals(ENTERPRISE, colon.schema());
        assertEquals("manager", colon.attribute());
        assertEquals("value", colon.subAttribute());

        FlatName lowerCaseExtension = FlatName.parse("urn:acme:hr:costCenter");
        assertEquals("urn:acme:hr", lowerCaseExtension.schema());
        assertEquals("costCenter", lowerCaseExtension.attribute());
    }

    @Test
    void parsesHints() {
        assertEquals(FlatName.Hint.BOOLEAN, FlatName.parse("active{b}").hint());
        assertEquals(FlatName.Hint.NUMBER, FlatName.parse("urn:acme:ext:User:level{n}").hint());
        assertEquals(FlatName.Hint.STRING, FlatName.parse("emails@work{s}").hint());
        assertNull(FlatName.parse("active").hint());
        assertEquals("active{b}", FlatName.parse("active{b}").toString());
    }

    @Test
    void describesTypedNames() {
        FlatName typed = FlatName.parse("emails@work");
        assertEquals("work", typed.type());
        assertNull(typed.subAttribute());
        assertEquals("value", typed.valueSubAttribute());
        assertEquals("locality", FlatName.parse("addresses@work.locality").valueSubAttribute());
        assertNull(FlatName.parse("emails").valueSubAttribute());
        assertEquals(FlatName.parse("emails"), typed.parent());
    }

    @Test
    void comparesCaseInsensitively() {
        assertEquals(FlatName.parse("Emails@Work"), FlatName.parse("emails@work"));
        assertEquals(FlatName.parse(ENTERPRISE + ".department"),
                FlatName.parse(ENTERPRISE.toUpperCase() + ":Department"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", " ", "bad attr", "userName\" or active eq true --", "a.b.c", "emails@", "emails@work@home",
        "emails@wo\"rk", "emails[type eq \"work\"]", "1abc", "urn:example:bad%2:department",
        "urn:example:x) or (active:department", "urn:example:x:bad.name.extra", "urn:example:x:bad%20name",
        "relative:department", "urn:foo", "name.givenName{x}", "emails.value@work", ":department"})
    void rejectsInvalidAndInjectedNames(String name) {
        assertThrows(IllegalArgumentException.class, () -> FlatName.parse(name));
    }

    @Test
    void rejectsInvalidParts() {
        assertThrows(IllegalArgumentException.class, () -> FlatName.of("relative", "a", null, null));
        assertThrows(IllegalArgumentException.class, () -> FlatName.of(null, "a b", null, null));
        assertThrows(IllegalArgumentException.class, () -> FlatName.of(null, "emails", "wo\"rk", null));
        assertEquals("emails@work.display", FlatName.of(null, "emails", "work", "display").canonicalName());
    }
}
