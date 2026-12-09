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

package solutions.dirx.identity.connector.sdk.scim;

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

class ScimPathTest {

    private static final String ENTERPRISE = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";

    /** name, canonical name, PATCH path, filter for eq "x", attributes parameter. */
    static Stream<Arguments> namingTable() {
        return Stream.of(
                Arguments.of("userName", "userName", "userName", "userName eq \"x\"", "userName"),
                Arguments.of("name.givenName", "name.givenName", "name.givenName",
                        "name.givenName eq \"x\"", "name.givenName"),
                Arguments.of("emails@work", "emails@work", "emails[type eq \"work\"].value",
                        "emails[type eq \"work\" and value eq \"x\"]", "emails"),
                Arguments.of("emails@work.value", "emails@work", "emails[type eq \"work\"].value",
                        "emails[type eq \"work\" and value eq \"x\"]", "emails"),
                Arguments.of("addresses@work.locality", "addresses@work.locality",
                        "addresses[type eq \"work\"].locality",
                        "addresses[type eq \"work\" and locality eq \"x\"]", "addresses"),
                Arguments.of("members.value", "members.value", "members.value",
                        "members.value eq \"x\"", "members.value"),
                Arguments.of("emails", "emails", "emails", "emails eq \"x\"", "emails"),
                Arguments.of(ENTERPRISE + ":department", ENTERPRISE + ":department", ENTERPRISE + ":department",
                        ENTERPRISE + ":department eq \"x\"", ENTERPRISE + ":department"),
                Arguments.of(ENTERPRISE + ":manager.value", ENTERPRISE + ":manager.value",
                        ENTERPRISE + ":manager.value", ENTERPRISE + ":manager.value eq \"x\"",
                        ENTERPRISE + ":manager.value"),
                Arguments.of("employeeNumber{s}", "employeeNumber", "employeeNumber",
                        "employeeNumber eq \"x\"", "employeeNumber"),
                Arguments.of("members.$ref", "members.$ref", "members.$ref", "members.$ref eq \"x\"", "members.$ref"));
    }

    @ParameterizedTest
    @MethodSource("namingTable")
    void rendersNamingTable(String name, String canonical, String patchPath, String filter, String attributes) {
        ScimPath path = ScimPath.parse(name);
        assertAll(name,
                () -> assertEquals(canonical, path.canonicalName()),
                () -> assertEquals(patchPath, path.patchPath()),
                () -> assertEquals(filter, path.filter("eq", "\"x\"")),
                () -> assertEquals(attributes, path.attributesParameter()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        ENTERPRISE + ":department",
        ENTERPRISE + "::department",
        ENTERPRISE + ".department"})
    void normalizesUrnSeparators(String name) {
        ScimPath path = ScimPath.parse(name);
        assertEquals(ENTERPRISE, path.schema());
        assertEquals("department", path.attribute());
        assertEquals(ENTERPRISE + ":department", path.canonicalName());
    }

    @Test
    void resolvesDotSeparatorWithKnownSchemas() {
        ScimPath dotted = ScimPath.parse(ENTERPRISE + ".manager.value", ENTERPRISE::equals);
        assertEquals(ENTERPRISE, dotted.schema());
        assertEquals("manager", dotted.attribute());
        assertEquals("value", dotted.subAttribute());

        ScimPath colon = ScimPath.parse(ENTERPRISE + ":manager.value", ENTERPRISE::equals);
        assertEquals(ENTERPRISE, colon.schema());
        assertEquals("manager.value", colon.attributePath().substring(ENTERPRISE.length() + 1));

        ScimPath lowerCaseExtension = ScimPath.parse("urn:acme:hr:costCenter");
        assertEquals("urn:acme:hr", lowerCaseExtension.schema());
        assertEquals("costCenter", lowerCaseExtension.attribute());
    }

    @Test
    void parsesHints() {
        assertEquals(ScimPath.Hint.BOOLEAN, ScimPath.parse("active{b}").hint());
        assertEquals(ScimPath.Hint.NUMBER, ScimPath.parse("urn:acme:ext:User:level{n}").hint());
        assertEquals(ScimPath.Hint.STRING, ScimPath.parse("emails@work{s}").hint());
        assertNull(ScimPath.parse("active").hint());
        assertEquals("active{b}", ScimPath.parse("active{b}").toString());
    }

    @Test
    void rendersElementAndValuePaths() {
        ScimPath typed = ScimPath.parse("emails@work");
        assertEquals("emails[type eq \"work\"]", typed.elementPath());
        assertEquals("emails[type eq \"work\" and value eq \"a\"]", typed.valuePath("value", "\"a\""));
        assertEquals("members[value eq \"1\"]", ScimPath.parse("members.value").valuePath("value", "\"1\""));
        assertEquals(ENTERPRISE + ":emails[type eq \"work\"].value",
                ScimPath.parse(ENTERPRISE + ":emails@work").patchPath());
        assertEquals("emails[type eq \"work\" and value pr]", typed.filter("pr", null));
    }

    @Test
    void comparesCaseInsensitively() {
        assertEquals(ScimPath.parse("Emails@Work"), ScimPath.parse("emails@work"));
        assertEquals(ScimPath.parse(ENTERPRISE + ".department"), ScimPath.parse(ENTERPRISE.toUpperCase() + ":Department"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", " ", "bad attr", "userName\" or active eq true --", "a.b.c", "emails@", "emails@work@home",
        "emails@wo\"rk", "emails[type eq \"work\"]", "1abc", "urn:example:bad%2:department",
        "urn:example:x) or (active:department", "urn:example:x:bad.name.extra", "urn:example:x:bad%20name",
        "relative:department", "urn:foo", "name.givenName{x}", "emails.value@work", ":department"})
    void rejectsInvalidAndInjectedNames(String name) {
        assertThrows(IllegalArgumentException.class, () -> ScimPath.parse(name));
    }

    @Test
    void rejectsInvalidParts() {
        assertThrows(IllegalArgumentException.class, () -> ScimPath.of("relative", "a", null, null));
        assertThrows(IllegalArgumentException.class, () -> ScimPath.of(null, "a b", null, null));
        assertThrows(IllegalArgumentException.class, () -> ScimPath.of(null, "emails", "wo\"rk", null));
        assertEquals("emails@work.display", ScimPath.of(null, "emails", "work", "display").canonicalName());
    }
}
