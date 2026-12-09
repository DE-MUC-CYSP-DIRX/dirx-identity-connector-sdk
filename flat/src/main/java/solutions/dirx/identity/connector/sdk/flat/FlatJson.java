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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Converts complex values to and from JSON object strings. */
final class FlatJson {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private FlatJson() {
    }

    /**
     * Tells whether a string looks like a JSON object.
     *
     * @param text the text
     * @return {@code true} if it starts with <code>{</code>
     */
    static boolean isObject(String text) {
        return text.strip().startsWith("{");
    }

    /**
     * Parses a JSON object string. Numbers become {@link Integer}, {@link Long} or
     * {@link BigDecimal}, nested objects {@link ComplexValue}s, arrays multiple values;
     * {@code null} members are skipped.
     *
     * @param json the JSON text
     * @return the complex value
     * @throws IllegalArgumentException if the text is not a JSON object
     */
    static ComplexValue read(String json) {
        JsonNode node;
        try {
            node = MAPPER.readTree(json);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("invalid JSON object", e);
        }
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("not a JSON object");
        }
        return complex(node);
    }

    private static ComplexValue complex(JsonNode node) {
        List<Attribute> attributes = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : node.properties()) {
            List<Object> values = new ArrayList<>();
            if (e.getValue().isArray()) {
                for (JsonNode element : e.getValue().values()) {
                    addValue(element, values);
                }
            } else {
                addValue(e.getValue(), values);
            }
            if (!values.isEmpty()) {
                attributes.add(new Attribute(e.getKey(), values));
            }
        }
        return new ComplexValue(attributes);
    }

    private static void addValue(JsonNode node, List<Object> values) {
        Object v = value(node);
        if (v != null) {
            values.add(v);
        }
    }

    private static @Nullable Object value(JsonNode node) {
        if (node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isObject()) {
            return complex(node);
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isIntegralNumber() && node.canConvertToInt()) {
            return node.intValue();
        }
        if (node.isIntegralNumber() && node.canConvertToLong()) {
            return node.longValue();
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        if (node.isArray()) {
            return MAPPER.writeValueAsString(node);
        }
        return node.asString();
    }

    /**
     * Renders a complex value as JSON object string. A sub-attribute with one value becomes a
     * member, one with several values an array; {@code byte[]} values are Base64 encoded,
     * secrets revealed, instants rendered in ISO 8601.
     *
     * @param value the value
     * @return the JSON text
     */
    static String write(ComplexValue value) {
        return MAPPER.writeValueAsString(node(value));
    }

    private static ObjectNode node(ComplexValue value) {
        ObjectNode o = MAPPER.createObjectNode();
        for (Attribute a : value.attributes()) {
            List<Object> values = a.values();
            if (values.size() == 1) {
                o.set(a.name(), node(values.getFirst()));
            } else if (values.size() > 1) {
                ArrayNode array = o.putArray(a.name());
                values.forEach(v -> array.add(node(v)));
            }
        }
        return o;
    }

    private static JsonNode node(Object value) {
        JsonNodeFactory f = MAPPER.getNodeFactory();
        return switch (value) {
            case String s -> f.stringNode(s);
            case Boolean b -> f.booleanNode(b);
            case Integer i -> f.numberNode(i);
            case Long l -> f.numberNode(l);
            case BigDecimal d -> f.numberNode(d);
            case Instant i -> f.stringNode(i.toString());
            case byte[] bytes -> f.stringNode(Base64.getEncoder().encodeToString(bytes));
            case SecretValue s -> f.stringNode(s.reveal());
            case ComplexValue c -> node(c);
            default -> f.stringNode(String.valueOf(value));
        };
    }
}
