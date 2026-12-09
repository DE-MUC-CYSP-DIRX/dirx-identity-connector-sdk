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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static solutions.dirx.identity.connector.sdk.flat.FlatFixtures.ENTERPRISE;
import static solutions.dirx.identity.connector.sdk.flat.FlatFixtures.USER;
import static solutions.dirx.identity.connector.sdk.flat.FlatFixtures.projection;

import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;

/** The update table of the flat projection, cell by cell, and the sequential simulation. */
class FlatProjectionUpdateTest {

    private static final ComplexValue WORK = ComplexValue.of("value", "w@example.com", "type", "work", "primary", true);
    private static final ConnectorObject CURRENT = ConnectorObject.builder(USER, Identifier.of("1"))
            .attribute("userName", "bjensen")
            .attribute("title", "Boss")
            .attribute("active", true)
            .attribute("name", ComplexValue.of("givenName", "Barbara"))
            .attribute("emails", WORK)
            .attribute("addresses", ComplexValue.of("type", "work", "locality", "Munich"))
            .build();
    private static final ConnectorObject EMPTY = ConnectorObject.builder(USER, Identifier.of("1"))
            .attribute("userName", "bjensen").build();

    private final FlatProjection p;

    FlatProjectionUpdateTest() throws ConnectorException {
        p = projection();
    }

    private List<Modification> update(@Nullable ConnectorObject current, FlatModification... mods)
            throws ConnectorException {
        return p.toStructuredModifications(USER, List.of(mods), current);
    }

    private static List<Modification> mods(Modification... expected) {
        return List.of(expected);
    }

    @Test
    void singleValuedScalar() throws ConnectorException {
        assertEquals(mods(Modification.add("title", "x")), update(null, FlatModification.add("title", "x")));
        assertEquals(mods(Modification.replace("title", "x")), update(null, FlatModification.replace("title", "x")));
        assertEquals(mods(Modification.remove("title")), update(null, FlatModification.replace("title")));
        assertEquals(mods(Modification.remove("title")), update(null, FlatModification.delete("title")));
        assertEquals(mods(Modification.remove("title")), update(CURRENT, FlatModification.delete("title", "boss")),
                "cur: the current value matches (case-insensitively)");
        assertEquals(mods(), update(CURRENT, FlatModification.delete("title", "other")), "cur: no match");
        assertEquals(mods(), update(EMPTY, FlatModification.delete("title", "Boss")), "cur: no value");
    }

    @Test
    void multiValuedScalar() throws ConnectorException {
        assertEquals(mods(Modification.add("roles", "a", "b")), update(null, FlatModification.add("roles", "a", "b")));
        assertEquals(mods(Modification.replace("roles", "a")), update(null, FlatModification.replace("roles", "a")));
        assertEquals(mods(Modification.remove("roles")), update(null, FlatModification.replace("roles")));
        assertEquals(mods(Modification.remove("roles[value eq \"a\" or value eq \"b\"]")),
                update(null, FlatModification.delete("roles", "a", "b")));
        assertEquals(mods(Modification.remove("roles")), update(null, FlatModification.delete("roles")));
    }

    @Test
    void subAttributeOfSingleValuedComplex() throws ConnectorException {
        assertEquals(mods(Modification.add("name.givenName", "x")), update(null, FlatModification.add("name.givenName", "x")));
        assertEquals(mods(Modification.replace("name.givenName", "x")),
                update(null, FlatModification.replace("name.givenName", "x")));
        assertEquals(mods(Modification.remove("name.givenName")), update(null, FlatModification.replace("name.givenName")));
        assertEquals(mods(Modification.remove("name.givenName")), update(null, FlatModification.delete("name.givenName")));
        assertEquals(mods(Modification.remove("name.givenName")),
                update(CURRENT, FlatModification.delete("name.givenName", "Barbara")), "cur: match");
        assertEquals(mods(), update(CURRENT, FlatModification.delete("name.givenName", "Babs")), "cur: no match");
        assertEquals(mods(), update(EMPTY, FlatModification.delete("name.givenName", "Barbara")), "cur: no element");
    }

    @Test
    void typedValue() throws ConnectorException {
        Modification replace = Modification.replace("emails[type eq \"work\"].value", "x");
        Modification add = Modification.add("emails", ComplexValue.of("type", "work", "value", "x"));
        assertEquals(mods(replace), update(CURRENT, FlatModification.add("emails@work", "x")), "cur: element exists");
        assertEquals(mods(add), update(EMPTY, FlatModification.add("emails@work", "x")), "cur: no element");
        assertEquals(mods(replace), update(CURRENT, FlatModification.replace("emails@work", "x")), "cur: element exists");
        assertEquals(mods(add), update(EMPTY, FlatModification.replace("emails@work", "x")), "cur: no element");
        assertEquals(mods(Modification.remove("emails[type eq \"work\"]")),
                update(null, FlatModification.replace("emails@work")));
        assertEquals(mods(Modification.remove("emails[type eq \"work\" and value eq \"x\"]")),
                update(null, FlatModification.delete("emails@work", "x")));
        assertEquals(mods(Modification.remove("emails[type eq \"work\"]")),
                update(null, FlatModification.delete("emails@work")));
    }

    @Test
    void typedSubAttribute() throws ConnectorException {
        assertEquals(mods(Modification.replace("addresses[type eq \"work\"].locality", "x")),
                update(CURRENT, FlatModification.add("addresses@work.locality", "x")), "cur: element exists");
        assertEquals(mods(Modification.add("addresses", ComplexValue.of("type", "work", "locality", "x", "region", "y"))),
                update(EMPTY, FlatModification.add("addresses@work.locality", "x"),
                        FlatModification.replace("addresses@work.region", "y")), "cur: no element, merged");
        assertEquals(mods(Modification.replace("addresses[type eq \"work\"].locality", "x")),
                update(CURRENT, FlatModification.replace("addresses@work.locality", "x")));
        assertEquals(mods(Modification.remove("addresses[type eq \"work\"].locality")),
                update(null, FlatModification.replace("addresses@work.locality")));
        assertEquals(mods(Modification.remove("addresses[type eq \"work\" and locality eq \"x\"].locality")),
                update(null, FlatModification.delete("addresses@work.locality", "x")));
        assertEquals(mods(Modification.remove("addresses[type eq \"work\"].locality")),
                update(null, FlatModification.delete("addresses@work.locality")));
    }

    @Test
    void typedNamesTakeOneValue() {
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> update(CURRENT, FlatModification.add("emails@work", "a", "b")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
    }

    @Test
    void subAttributeOfMultiValuedComplex() throws ConnectorException {
        assertEquals(mods(Modification.add("members", ComplexValue.of("value", "a"), ComplexValue.of("value", "b"))),
                update(null, FlatModification.add("members.value", "a", "b")));
        assertEquals(mods(Modification.replace("members", ComplexValue.of("value", "a"))),
                update(null, FlatModification.replace("members.value", "a")));
        assertEquals(mods(Modification.remove("members")), update(null, FlatModification.replace("members.value")));
        assertEquals(mods(Modification.remove("members[value eq \"a\" or value eq \"b\"]")),
                update(null, FlatModification.delete("members.value", "a", "b")));
        assertEquals(mods(Modification.remove("members")), update(null, FlatModification.delete("members.value")));
        assertEquals(mods(Modification.add("members", ComplexValue.of("value", "a"))),
                update(null, FlatModification.add("members", "a")), "bare name of a complex attribute");
        assertEquals(mods(Modification.remove("members[value eq \"a\"]")),
                update(null, FlatModification.delete("members", "a")));
    }

    @Test
    void jsonObjectStrings() throws ConnectorException {
        String json = "{\"value\":\"a@example.com\",\"type\":\"other\"}";
        ComplexValue parsed = ComplexValue.of("value", "a@example.com", "type", "other");
        assertEquals(mods(Modification.add("emails", parsed)), update(null, FlatModification.add("emails", json)));
        assertEquals(mods(Modification.replace("emails", parsed)), update(null, FlatModification.replace("emails", json)));
        assertEquals(mods(Modification.remove("emails")), update(null, FlatModification.replace("emails")));
        assertEquals(mods(Modification.remove("emails[value eq \"a@example.com\" and type eq \"other\"]")),
                update(null, FlatModification.delete("emails", json)));
        assertEquals(mods(Modification.remove("emails")), update(null, FlatModification.delete("emails")));
    }

    @Test
    void qualifiedNames() throws ConnectorException {
        assertEquals(mods(Modification.replace(ENTERPRISE + ":department", "Sales")),
                update(null, FlatModification.replace(ENTERPRISE + ".department", "Sales")));
        assertEquals(mods(Modification.remove(ENTERPRISE + ":department")),
                update(null, FlatModification.delete(ENTERPRISE + "::department")));
    }

    @Test
    void requiredAttributesListTheCurCells() throws ConnectorException {
        List<FlatModification> flat = List.of(FlatModification.delete("title", "x"),
                FlatModification.delete("name.givenName", "x"), FlatModification.add("emails@work", "x"),
                FlatModification.replace("addresses@home.locality", "x"), FlatModification.delete("roles", "x"),
                FlatModification.replace("title", "y"), FlatModification.delete("emails@home", "x"),
                FlatModification.replace("emails@home"));
        assertEquals(Set.of("title", "name", "emails", "addresses"), p.requiredAttributes(USER, flat));
        assertEquals(Set.of(), p.requiredAttributes(USER, List.of(FlatModification.delete("roles", "x"),
                FlatModification.replace("emails@work"))));
        assertThrows(IllegalArgumentException.class, () -> p.toStructuredModifications(USER, flat, null));
    }

    @Test
    void twoUpsertsOfAnAbsentElementGiveAddAndReplace() throws ConnectorException {
        assertEquals(mods(Modification.add("emails", ComplexValue.of("type", "work", "value", "a")),
                        Modification.replace("emails[type eq \"work\"].value", "b")),
                update(EMPTY, FlatModification.add("emails@work", "a"), FlatModification.replace("emails@work", "b")));
    }

    @Test
    void deleteAfterReplaceTestsTheNewValue() throws ConnectorException {
        assertEquals(mods(Modification.replace("title", "New"), Modification.remove("title")),
                update(CURRENT, FlatModification.replace("title", "New"), FlatModification.delete("title", "New")));
        assertEquals(mods(Modification.replace("title", "New")),
                update(CURRENT, FlatModification.replace("title", "New"), FlatModification.delete("title", "Boss")));
    }

    @Test
    void curComparisonConvertsTheValue() throws ConnectorException {
        assertEquals(mods(Modification.remove("active")), update(CURRENT, FlatModification.delete("active", "true")));
        assertEquals(mods(Modification.remove("active")), update(CURRENT, FlatModification.delete("active{b}", "TRUE")));
        assertEquals(mods(), update(CURRENT, FlatModification.delete("active", "false")));
    }

    @Test
    void mergeStopsAtOtherModificationsOfTheAttribute() throws ConnectorException {
        assertEquals(mods(Modification.add("addresses", ComplexValue.of("type", "work", "locality", "x")),
                        Modification.replace("title", "t"),
                        Modification.remove("addresses[type eq \"home\"]"),
                        Modification.replace("addresses[type eq \"work\"].region", "y")),
                update(EMPTY, FlatModification.add("addresses@work.locality", "x"), FlatModification.replace("title", "t"),
                        FlatModification.delete("addresses@home"), FlatModification.add("addresses@work.region", "y")));
        assertEquals(mods(Modification.add("addresses", ComplexValue.of("type", "work", "locality", "x", "region", "y")),
                        Modification.replace("title", "t")),
                update(EMPTY, FlatModification.add("addresses@work.locality", "x"), FlatModification.replace("title", "t"),
                        FlatModification.add("addresses@work.region", "y")),
                "modifications of other attributes do not stop the merge");
    }

    @Test
    void simulationErrorsPropagate() {
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> update(CURRENT, FlatModification.replace(ENTERPRISE + ":manager.displayName", "x")));
        assertEquals(ErrorCode.SCHEMA_VIOLATION, e.getErrorCode());
    }
}
