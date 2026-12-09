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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.ModificationApplier;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.api.model.ValueConversion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Conversion between JSON documents and SDK attributes.
 *
 * <p>JSON objects become {@link ComplexValue}s and arrays become multi-valued attributes, so
 * {@code "emails":[{"value":"a@x","type":"work"}]} is the attribute {@code emails} with one
 * complex value. Integral numbers become {@code Integer} or {@code Long}, other numbers
 * {@code BigDecimal}. {@code null} values, empty arrays and empty objects are omitted. Arrays
 * nested directly in arrays are kept as JSON strings.
 *
 * <p>In the other direction, {@link #toObject(Collection, ObjectClassInfo)} converts the values
 * of described attributes with {@link ValueConversion} and writes multi-valued attributes as
 * arrays. Without schema, only attributes (and sub-attributes) with several values become arrays.
 */
public final class Json {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private Json() {
    }

    /**
     * Returns the shared JSON mapper.
     *
     * @return the mapper
     */
    public static JsonMapper mapper() {
        return MAPPER;
    }

    /**
     * Creates an empty JSON object.
     *
     * @return the object
     */
    public static ObjectNode object() {
        return MAPPER.createObjectNode();
    }

    /**
     * Converts a JSON object into attributes.
     *
     * @param node    the object
     * @param exclude top-level property names to skip (case-sensitive), e.g. the id property
     * @return the attributes in document order
     */
    public static List<Attribute> toAttributes(@Nullable JsonNode node, String... exclude) {
        List<Attribute> result = new ArrayList<>();
        if (node != null && node.isObject()) {
            List<String> excluded = List.of(exclude);
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                if (!excluded.contains(e.getKey())) {
                    List<Object> values = values(e.getValue());
                    if (!values.isEmpty()) {
                        result.add(new Attribute(e.getKey(), values));
                    }
                }
            }
        }
        return result;
    }

    private static List<Object> values(JsonNode value) {
        List<Object> list = new ArrayList<>();
        if (value.isArray()) {
            for (JsonNode element : value.values()) {
                Object v = element.isArray() ? MAPPER.writeValueAsString(element) : structured(element);
                if (v != null) {
                    list.add(v);
                }
            }
        } else {
            Object v = structured(value);
            if (v != null) {
                list.add(v);
            }
        }
        return list;
    }

    private static @Nullable Object structured(JsonNode node) {
        if (node.isObject()) {
            ComplexValue c = new ComplexValue(toAttributes(node));
            return c.isEmpty() ? null : c;
        }
        return toValue(node);
    }

    /**
     * Converts a scalar JSON node into an attribute value. Containers become JSON strings.
     *
     * @param node the node
     * @return the value, or {@code null} for JSON {@code null}
     */
    public static @Nullable Object toValue(@Nullable JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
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
        if (node.isContainer()) {
            return MAPPER.writeValueAsString(node);
        }
        return node.asString();
    }

    /**
     * Converts an attribute value into a JSON node. Secrets are revealed, binary values are
     * Base64 encoded, instants are ISO 8601 strings, and complex values become objects whose
     * sub-attributes with several values are arrays.
     *
     * @param value the value
     * @return the node
     */
    public static JsonNode toNode(@Nullable Object value) {
        JsonNodeFactory f = MAPPER.getNodeFactory();
        return switch (value) {
            case null -> f.nullNode();
            case String s -> f.stringNode(s);
            case Boolean b -> f.booleanNode(b);
            case Integer i -> f.numberNode(i);
            case Long l -> f.numberNode(l);
            case BigDecimal d -> f.numberNode(d);
            case Instant i -> f.stringNode(i.toString());
            case byte[] bytes -> f.stringNode(Base64.getEncoder().encodeToString(bytes));
            case SecretValue s -> f.stringNode(s.reveal());
            case ComplexValue c -> {
                ObjectNode o = f.objectNode();
                for (Attribute a : c.attributes()) {
                    put(o, a.name(), a.values(), false);
                }
                yield o;
            }
            case JsonNode n -> n;
            default -> f.stringNode(String.valueOf(value));
        };
    }

    /**
     * Builds a JSON object from attributes, using a schema for value types and arrays.
     *
     * @param attributes the attributes
     * @param schema     the object class, or {@code null}; attributes it does not describe are
     *                   written as without schema
     * @return the object
     * @throws ConnectorException {@code SCHEMA_VIOLATION} if a value does not fit the schema type
     */
    public static ObjectNode toObject(Collection<Attribute> attributes, @Nullable ObjectClassInfo schema)
            throws ConnectorException {
        ObjectNode root = object();
        for (Attribute a : attributes) {
            Optional<AttributeInfo> info = schema == null ? Optional.empty() : schema.attribute(a.name());
            if (info.isPresent()) {
                put(root, a.name(), ValueConversion.convertAll(a.name(), a.values(), info.get()), info.get());
            } else {
                put(root, a.name(), a.values(), false);
            }
        }
        return root;
    }

    /**
     * Builds a JSON object from attributes; only attributes with several values become arrays.
     *
     * @param attributes the attributes
     * @return the object
     */
    public static ObjectNode toObject(Collection<Attribute> attributes) {
        ObjectNode root = object();
        for (Attribute a : attributes) {
            put(root, a.name(), a.values(), false);
        }
        return root;
    }

    /**
     * Applies modifications to a JSON object, for read-modify-write APIs. The modifications follow
     * RFC 7644 section 3.5.2 ({@link ModificationApplier}); properties they touch are rewritten as
     * by {@link #toObject(Collection, ObjectClassInfo)}, all other properties stay unchanged.
     *
     * @param target        the object to modify
     * @param modifications the modifications
     * @param schema        the object class, or {@code null}
     * @throws ConnectorException as {@link ModificationApplier#apply}, or {@code SCHEMA_VIOLATION}
     *                            if a value does not fit the schema type
     */
    public static void apply(ObjectNode target, List<Modification> modifications, @Nullable ObjectClassInfo schema)
            throws ConnectorException {
        ConnectorObject current = new ConnectorObject(null, Identifier.of("json"), toAttributes(target));
        ConnectorObject updated = ModificationApplier.apply(current, modifications, schema);
        Set<String> touched = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        modifications.forEach(m -> touched.add(m.path().attribute()));
        for (String name : touched) {
            List<String> existing = new ArrayList<>();
            target.propertyNames().forEach(p -> {
                if (p.equalsIgnoreCase(name)) {
                    existing.add(p);
                }
            });
            Optional<Attribute> value = updated.attribute(name);
            String property = existing.isEmpty() ? value.map(Attribute::name).orElse(name) : existing.getFirst();
            existing.stream().skip(1).forEach(target::remove);
            if (value.isPresent()) {
                ObjectNode rendered = toObject(List.of(new Attribute(property, value.get().values())), schema);
                target.set(property, rendered.get(property));
            } else {
                target.remove(property);
            }
        }
    }

    private static void put(ObjectNode parent, String name, List<Object> values, AttributeInfo info) {
        if (values.isEmpty()) {
            return;
        }
        if (!info.multiValued() && values.size() == 1) {
            parent.set(name, node(values.getFirst(), info));
        } else {
            ArrayNode array = parent.putArray(name);
            values.forEach(v -> array.add(node(v, info)));
        }
    }

    private static JsonNode node(Object value, AttributeInfo info) {
        if (value instanceof ComplexValue c && info.isComplex()) {
            ObjectNode o = object();
            for (Attribute a : c.attributes()) {
                Optional<AttributeInfo> sub = info.subAttribute(a.name());
                if (sub.isPresent()) {
                    put(o, a.name(), a.values(), sub.get());
                } else {
                    put(o, a.name(), a.values(), false);
                }
            }
            return o;
        }
        return toNode(value);
    }

    private static void put(ObjectNode parent, String name, List<Object> values, boolean asArray) {
        if (values.isEmpty()) {
            return;
        }
        if (values.size() == 1 && !asArray) {
            parent.set(name, toNode(values.getFirst()));
        } else {
            ArrayNode array = parent.putArray(name);
            values.forEach(v -> array.add(toNode(v)));
        }
    }
}