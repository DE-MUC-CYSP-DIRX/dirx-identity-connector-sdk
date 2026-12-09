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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;

class ModificationApplierTest {

    static final ObjectClassInfo USER = ObjectClassInfo.of("User",
            AttributeInfo.of("userName", AttributeType.STRING).asRequired(),
            AttributeInfo.of("displayName", AttributeType.STRING),
            AttributeInfo.of("age", AttributeType.INTEGER),
            AttributeInfo.of("mail", AttributeType.STRING).asMultiValued(),
            AttributeInfo.of("id", AttributeType.STRING).asReadOnly(),
            AttributeInfo.of("externalKey", AttributeType.STRING).asImmutable(),
            AttributeInfo.complex("name", AttributeInfo.of("givenName", AttributeType.STRING),
                    AttributeInfo.of("familyName", AttributeType.STRING)),
            AttributeInfo.complex("emails", AttributeInfo.of("value", AttributeType.STRING),
                    AttributeInfo.of("type", AttributeType.STRING),
                    AttributeInfo.of("primary", AttributeType.BOOLEAN)).asMultiValued());

    private static final ComplexValue WORK = ComplexValue.of("value", "w@x", "type", "work", "primary", true);
    private static final ComplexValue HOME = ComplexValue.of("value", "h@x", "type", "home");

    private static ConnectorObject user(Attribute... attributes) {
        return new ConnectorObject("User", Identifier.of("1"), List.of(attributes));
    }

    private static ConnectorObject apply(ConnectorObject o, Modification... mods) throws ConnectorException {
        return ModificationApplier.apply(o, List.of(mods), USER);
    }

    private static List<Object> values(ConnectorObject o, String name) {
        return o.attribute(name).map(Attribute::values).orElse(List.of());
    }

    private static void fails(ErrorCode code, ConnectorObject o, @Nullable ObjectClassInfo schema, Modification... mods) {
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> ModificationApplier.apply(o, List.of(mods), schema));
        assertEquals(code, e.getErrorCode(), e.getMessage());
    }

    @Test
    void singleValuedScalar() throws ConnectorException {
        ConnectorObject o = user(Attribute.of("displayName", "A"));
        assertEquals(List.of("B"), values(apply(o, Modification.add("displayName", "B")), "displayName"));
        assertEquals(List.of("C"), values(apply(o, Modification.replace("displayName", "C")), "displayName"));
        assertTrue(apply(o, Modification.remove("displayName")).attribute("displayName").isEmpty());
        assertEquals(List.of(42), values(apply(o, Modification.replace("age", "42")), "age"));
        fails(ErrorCode.INVALID_REQUEST, o, USER, Modification.replace("displayName", "a", "b"));
        fails(ErrorCode.SCHEMA_VIOLATION, o, USER, Modification.replace("age", "x"));
    }

    @Test
    void multiValuedScalar() throws ConnectorException {
        ConnectorObject o = user(new Attribute("mail", List.of("a", "b")));
        assertEquals(List.of("a", "b", "c"), values(apply(o, Modification.add("mail", "c", "a")), "mail"));
        assertEquals(List.of("c"), values(apply(o, Modification.replace("mail", "c")), "mail"));
        assertTrue(apply(o, Modification.remove("mail")).attribute("mail").isEmpty());
    }

    @Test
    void multiValuedScalarWithSelector() throws ConnectorException {
        ConnectorObject o = user(new Attribute("mail", List.of("a", "b")));
        fails(ErrorCode.INVALID_REQUEST, o, USER, Modification.add("mail[value eq \"a\"]", "z"));
        assertEquals(List.of("z", "b"), values(apply(o, Modification.replace("mail[value eq \"a\"]", "z")), "mail"));
        fails(ErrorCode.NO_SUCH_ATTRIBUTE, o, USER, Modification.replace("mail[value eq \"q\"]", "z"));
        assertEquals(List.of("b"), values(apply(o, Modification.removeValues("mail", "a")), "mail"));
        assertEquals(o, apply(o, Modification.removeValues("mail", "q")));
        assertTrue(apply(o, Modification.removeValues("mail", "a", "b")).attribute("mail").isEmpty());
    }

    @Test
    void singleValuedComplex() throws ConnectorException {
        ConnectorObject o = user(Attribute.of("name", ComplexValue.of("givenName", "Barbara", "familyName", "Jensen")));
        assertEquals(List.of(ComplexValue.of("givenName", "Babs", "familyName", "Jensen")),
                values(apply(o, Modification.add("name", ComplexValue.of("givenName", "Babs"))), "name"));
        assertEquals(List.of(ComplexValue.of("givenName", "Babs", "familyName", "Jensen")),
                values(apply(o, Modification.replace("name", ComplexValue.of("givenName", "Babs"))), "name"));
        assertTrue(apply(o, Modification.remove("name")).attribute("name").isEmpty());
    }

    @Test
    void singleValuedComplexSubAttribute() throws ConnectorException {
        ConnectorObject o = user(Attribute.of("name", ComplexValue.of("givenName", "Barbara", "familyName", "Jensen")));
        assertEquals(List.of(ComplexValue.of("givenName", "Babs", "familyName", "Jensen")),
                values(apply(o, Modification.add("name.givenName", "Babs")), "name"));
        assertEquals(List.of(ComplexValue.of("givenName", "Barbara", "familyName", "J")),
                values(apply(o, Modification.replace("name.familyName", "J")), "name"));
        assertEquals(List.of(ComplexValue.of("familyName", "Jensen")),
                values(apply(o, Modification.remove("name.givenName")), "name"));
        assertEquals(List.of(ComplexValue.of("givenName", "X")),
                values(apply(user(), Modification.replace("name.givenName", "X")), "name"));
        assertTrue(apply(user(Attribute.of("name", ComplexValue.of("givenName", "X"))),
                Modification.remove("name.givenName")).attribute("name").isEmpty());
    }

    @Test
    void multiValuedComplex() throws ConnectorException {
        ConnectorObject o = user(new Attribute("emails", List.of(WORK)));
        assertEquals(List.of(WORK, HOME), values(apply(o, Modification.add("emails", HOME, WORK)), "emails"));
        assertEquals(List.of(HOME), values(apply(o, Modification.replace("emails", HOME)), "emails"));
        assertTrue(apply(o, Modification.remove("emails")).attribute("emails").isEmpty());
        fails(ErrorCode.INVALID_REQUEST, o, USER, Modification.replace("emails.value", "x"));
    }

    @Test
    void multiValuedComplexWithSelector() throws ConnectorException {
        ConnectorObject o = user(new Attribute("emails", List.of(WORK, HOME)));
        assertEquals(List.of(WORK, HOME.with("display", List.of("Home"))), values(apply(o,
                Modification.add("emails[type eq \"home\"]", ComplexValue.of("display", "Home"))), "emails"));
        fails(ErrorCode.NO_SUCH_ATTRIBUTE, o, USER, Modification.add("emails[type eq \"other\"]",
                ComplexValue.of("display", "x")));
        ComplexValue other = ComplexValue.of("value", "o@x", "type", "other");
        assertEquals(List.of(WORK, other),
                values(apply(o, Modification.replace("emails[type eq \"home\"]", other)), "emails"));
        fails(ErrorCode.NO_SUCH_ATTRIBUTE, o, USER, Modification.replace("emails[type eq \"other\"]", other));
        assertEquals(List.of(WORK), values(apply(o, Modification.remove("emails[type eq \"home\"]")), "emails"));
        assertEquals(o, apply(o, Modification.remove("emails[type eq \"other\"]")));
    }

    @Test
    void multiValuedComplexSelectorAndSubAttribute() throws ConnectorException {
        ConnectorObject o = user(new Attribute("emails", List.of(WORK, HOME)));
        assertEquals(List.of(WORK, HOME.with("value", List.of("n@x"))),
                values(apply(o, Modification.replace("emails[type eq \"home\"].value", "n@x")), "emails"));
        assertEquals(List.of(WORK, HOME.with("value", List.of("n@x"))),
                values(apply(o, Modification.add("emails[type eq \"home\"].value", "n@x")), "emails"));
        fails(ErrorCode.NO_SUCH_ATTRIBUTE, o, USER, Modification.replace("emails[type eq \"other\"].value", "x"));
        assertEquals(List.of(WORK.without("primary"), HOME),
                values(apply(o, Modification.remove("emails[type eq \"work\"].primary")), "emails"));
        assertEquals(o, apply(o, Modification.remove("emails[type eq \"other\"].value")));
    }

    @Test
    void selectorOnSingleValuedFails() {
        ConnectorObject o = user(Attribute.of("displayName", "A"));
        fails(ErrorCode.INVALID_REQUEST, o, USER, Modification.replace("displayName[value eq \"A\"]", "B"));
        fails(ErrorCode.INVALID_REQUEST, o, USER, Modification.replace("displayName.x", "B"));
    }

    @Test
    void replaceOfUnassignedAdds() throws ConnectorException {
        assertEquals(List.of("x"), values(apply(user(), Modification.replace("mail", "x")), "mail"));
        assertEquals(List.of(WORK), values(apply(user(), Modification.replace("emails", WORK)), "emails"));
    }

    @Test
    void primaryIsReset() throws ConnectorException {
        ConnectorObject o = user(new Attribute("emails", List.of(WORK, HOME)));
        ConnectorObject r = apply(o, Modification.replace("emails[type eq \"home\"].primary", true));
        assertEquals(List.of(WORK.with("primary", List.of(false)), HOME.with("primary", List.of(true))),
                values(r, "emails"));
        ComplexValue newPrimary = ComplexValue.of("value", "n@x", "primary", true);
        assertEquals(List.of(WORK.with("primary", List.of(false)), HOME, newPrimary),
                values(apply(o, Modification.add("emails", newPrimary)), "emails"));
        assertEquals(List.of(WORK, HOME.with("primary", List.of(false))),
                values(apply(o, Modification.add("emails[type eq \"home\"].primary", "false")), "emails"));
    }

    @Test
    void emptyComplexValuesAreDropped() throws ConnectorException {
        ConnectorObject o = user(new Attribute("emails", List.of(ComplexValue.of("value", "a"), HOME)));
        assertEquals(List.of(HOME), values(apply(o, Modification.remove("emails[value eq \"a\"].value")), "emails"));
    }

    @Test
    void isAtomic() throws ConnectorException {
        ConnectorObject o = user(Attribute.of("displayName", "A"));
        fails(ErrorCode.NO_SUCH_ATTRIBUTE, o, USER, Modification.replace("displayName", "B"),
                Modification.replace("mail[value eq \"x\"]", "y"));
        assertEquals(List.of("A"), values(o, "displayName"));
        ConnectorObject r = apply(o, Modification.replace("displayName", "B"), Modification.add("displayName", "C"));
        assertEquals(List.of("C"), values(r, "displayName"));
    }

    @Test
    void mutability() throws ConnectorException {
        ConnectorObject o = user(Attribute.of("userName", "bjensen"), Attribute.of("id", "1"));
        fails(ErrorCode.SCHEMA_VIOLATION, o, USER, Modification.replace("id", "2"));
        assertEquals(List.of("k"), values(apply(o, Modification.add("externalKey", "k")), "externalKey"));
        ConnectorObject withKey = apply(o, Modification.add("externalKey", "k"));
        fails(ErrorCode.SCHEMA_VIOLATION, withKey, USER, Modification.add("externalKey", "j"));
        fails(ErrorCode.SCHEMA_VIOLATION, withKey, USER, Modification.replace("externalKey", "j"));
        fails(ErrorCode.SCHEMA_VIOLATION, withKey, USER, Modification.remove("externalKey"));
        fails(ErrorCode.SCHEMA_VIOLATION, o, USER, Modification.remove("userName"));
        assertEquals(List.of("b"), values(apply(o, Modification.replace("userName", "b")), "userName"));
    }

    @Test
    void withoutSchema() throws ConnectorException {
        ConnectorObject o = user(new Attribute("mail", List.of("a")));
        ConnectorObject r = ModificationApplier.apply(o, List.of(
                Modification.add("mail", "b"),
                Modification.replace("name.givenName", "X"),
                Modification.add("emails", ComplexValue.of("value", "a@x", "type", "work")),
                Modification.replace("emails[type eq \"work\"].value", "b@x")), null);
        assertEquals(List.of("a", "b"), values(r, "mail"));
        assertEquals(List.of(ComplexValue.of("givenName", "X")), values(r, "name"));
        assertEquals(List.of(ComplexValue.of("value", "b@x", "type", "work")), values(r, "emails"));
        fails(ErrorCode.INVALID_REQUEST, r, null, Modification.replace("mail.x", "y"));
        assertFalse(r.attribute("mail.x").isPresent());
        ConnectorObject two = user(new Attribute("emails", List.of(WORK, HOME)));
        fails(ErrorCode.INVALID_REQUEST, two, null, Modification.replace("emails.value", "x"));
        assertEquals(List.of(ComplexValue.of("givenName", "Y")), values(ModificationApplier.apply(r,
                List.of(Modification.replace("name.givenName", "Y")), null), "name"));
    }

    @Test
    void givenValuesAreDeduplicatedStructurally() throws ConnectorException {
        ComplexValue typed = ComplexValue.of("value", "x", "type", "work");
        ComplexValue bare = ComplexValue.of("value", "x");
        assertEquals(List.of(typed, bare),
                values(apply(user(), Modification.replace("emails", typed, bare, typed)), "emails"));
        ConnectorObject o = user(new Attribute("emails", List.of(typed)));
        assertEquals(List.of(typed), values(apply(o, Modification.add("emails", bare)), "emails"));
    }
}