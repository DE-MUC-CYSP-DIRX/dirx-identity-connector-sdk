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

import java.util.List;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

class JsonAndPagingTest {

    @Test
    void flattensJson() {
        JsonNode node = Json.mapper().readTree("""
                {"id":"7","userName":"jdoe","active":true,"age":42,"big":12345678901,"score":1.5,
                 "name":{"givenName":"John","familyName":null},"roles":["a","b"],"empty":[],
                 "emails":[{"value":"j@x","primary":true}]}
                """);
        List<Attribute> attrs = Json.toAttributes(node, "id");
        assertEquals(List.of(
                Attribute.of("userName", "jdoe"),
                Attribute.of("active", true),
                Attribute.of("age", 42),
                Attribute.of("big", 12345678901L),
                Attribute.of("score", "1.5"),
                Attribute.of("name.givenName", "John"),
                Attribute.of("roles", "a", "b"),
                Attribute.of("emails", "{\"value\":\"j@x\",\"primary\":true}")), attrs);
    }

    @Test
    void buildsJson() {
        ObjectNode o = Json.toObject(List.of(
                Attribute.of("userName", "jdoe"),
                Attribute.of("name.givenName", "John"),
                Attribute.of("roles", "a"),
                Attribute.of("password", SecretValue.of("pw")),
                Attribute.of("tags", "x", "y")), n -> n.equals("roles"));
        assertEquals("{\"userName\":\"jdoe\",\"name\":{\"givenName\":\"John\"},\"roles\":[\"a\"],"
                + "\"password\":\"pw\",\"tags\":[\"x\",\"y\"]}", o.toString());
    }

    @Test
    void appliesModifications() {
        ObjectNode o = (ObjectNode) Json.mapper().readTree(
                "{\"mail\":\"a@x\",\"roles\":[\"a\",\"b\"],\"name\":{\"givenName\":\"J\"}}");
        Json.apply(o, List.of(
                Modification.replace("mail", "b@x"),
                Modification.add("displayName", "Alice"),
                Modification.add("roles", "b", "c"),
                Modification.delete("roles", "a"),
                Modification.delete("name.givenName"),
                Modification.replace("name.familyName", "Doe")), n -> n.equals("roles"));
        assertEquals(
                "{\"mail\":\"b@x\",\"roles\":[\"b\",\"c\"],\"name\":{\"familyName\":\"Doe\"},\"displayName\":\"Alice\"}",
                o.toString());
        assertThrows(IllegalArgumentException.class,
                () -> Json.apply(Json.object(), List.of(Modification.replace(".", "x")), n -> false));
        assertThrows(IllegalArgumentException.class,
                () -> Json.toObject(List.of(Attribute.of("a..b", "x"))));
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
