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

package solutions.dirx.identity.connector.sdk.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

class JsonAndPagingTest {

    @Test
    void convertsJsonToStructuredAttributes() {
        JsonNode node = Json.mapper().readTree("""
                {"id":"7","userName":"jdoe","active":true,"age":42,"big":12345678901,"score":1.5,
                 "name":{"givenName":"John","familyName":null},"roles":["a","b"],"empty":[],"none":{},
                 "emails":[{"value":"j@x","primary":true}]}
                """);
        List<Attribute> attrs = Json.toAttributes(node, "id");
        assertEquals(List.of(
                Attribute.of("userName", "jdoe"),
                Attribute.of("active", true),
                Attribute.of("age", 42),
                Attribute.of("big", 12345678901L),
                Attribute.of("score", new BigDecimal("1.5")),
                Attribute.of("name", ComplexValue.of("givenName", "John")),
                Attribute.of("roles", "a", "b"),
                Attribute.of("emails", ComplexValue.of("value", "j@x", "primary", true))), attrs);
    }

    private static final ObjectClassInfo USER = ObjectClassInfo.of("User",
            AttributeInfo.of("active", AttributeType.BOOLEAN),
            AttributeInfo.of("roles", AttributeType.STRING).asMultiValued(),
            AttributeInfo.complex("name", AttributeInfo.of("givenName", AttributeType.STRING),
                    AttributeInfo.of("familyName", AttributeType.STRING)),
            AttributeInfo.complex("emails", AttributeInfo.of("value", AttributeType.STRING),
                    AttributeInfo.of("primary", AttributeType.BOOLEAN)).asMultiValued());

    @Test
    void buildsJson() throws ConnectorException {
        ObjectNode o = Json.toObject(List.of(
                Attribute.of("userName", "jdoe"),
                Attribute.of("active", "true"),
                Attribute.of("name", ComplexValue.of("givenName", "John")),
                Attribute.of("roles", "a"),
                Attribute.of("emails", ComplexValue.of("value", "j@x", "primary", "true")),
                Attribute.of("password", SecretValue.of("pw")),
                Attribute.of("tags", "x", "y")), USER);
        assertEquals("{\"userName\":\"jdoe\",\"active\":true,\"name\":{\"givenName\":\"John\"},\"roles\":[\"a\"],"
                + "\"emails\":[{\"value\":\"j@x\",\"primary\":true}],\"password\":\"pw\",\"tags\":[\"x\",\"y\"]}",
                o.toString());
        assertEquals("{\"roles\":\"a\",\"name\":{\"givenName\":\"John\"}}", Json.toObject(List.of(
                Attribute.of("roles", "a"), Attribute.of("name", ComplexValue.of("givenName", "John")))).toString());
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> Json.toObject(List.of(Attribute.of("active", "maybe")), USER));
        assertEquals(ErrorCode.SCHEMA_VIOLATION, e.getErrorCode());
    }

    @Test
    void appliesModifications() throws ConnectorException {
        ObjectNode o = (ObjectNode) Json.mapper().readTree(
                "{\"mail\":\"a@x\",\"roles\":[\"a\",\"b\"],\"name\":{\"givenName\":\"J\"},\"keep\":1.50}");
        Json.apply(o, List.of(
                Modification.replace("mail", "b@x"),
                Modification.add("displayName", "Alice"),
                Modification.add("roles", "b", "c"),
                Modification.removeValues("roles", "a"),
                Modification.remove("name.givenName"),
                Modification.replace("name.familyName", "Doe")), USER);
        assertEquals("{\"mail\":\"b@x\",\"roles\":[\"b\",\"c\"],\"name\":{\"familyName\":\"Doe\"},\"keep\":1.5,"
                + "\"displayName\":\"Alice\"}", o.toString());
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> Json.apply(o, List.of(Modification.replace("roles[value eq \"x\"]", "y")), USER));
        assertEquals(ErrorCode.NO_SUCH_ATTRIBUTE, e.getErrorCode());
    }
    @Test
    void pageCookiesRoundTrip() throws Exception {
        assertEquals(40, PageCookies.offset(PageCookies.ofOffset(40), 0));
        assertEquals(1, PageCookies.offset(null, 1));
        assertEquals("https://h/next?x=1", PageCookies.token(PageCookies.ofToken("https://h/next?x=1")));
        assertNull(PageCookies.token(null));
        assertThrows(IllegalArgumentException.class, () -> PageCookies.ofOffset(-1));
        assertThrows(NullPointerException.class, () -> PageCookies.ofToken(null));
        String negCookie = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("o:-5".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ConnectorException neg = assertThrows(ConnectorException.class, () -> PageCookies.offset(negCookie, 0));
        assertEquals(ErrorCode.INVALID_REQUEST, neg.getErrorCode());
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> PageCookies.offset(PageCookies.ofToken("t"), 0));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
        assertThrows(ConnectorException.class, () -> PageCookies.token("%%%"));
    }
}
