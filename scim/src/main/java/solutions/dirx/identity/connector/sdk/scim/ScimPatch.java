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

import java.util.List;
import java.util.function.Predicate;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds SCIM PATCH requests (RFC 7644, section 3.5.2) and converts attribute values.
 *
 * <p>Complex values of multi-valued attributes (for example {@code emails}) are represented in
 * the SDK as JSON object strings such as <code>{"value":"a@example.com","type":"work"}</code>;
 * they are sent as JSON objects. The mapping of modifications is:
 * <ul>
 *   <li>{@code ADD} becomes an {@code add} operation;</li>
 *   <li>{@code REPLACE} becomes a {@code replace} operation, or {@code remove} without values;</li>
 *   <li>{@code DELETE} without values removes the attribute; with values of a multi-valued
 *       attribute, one {@code remove} operation with a value filter is created per value,
 *       e.g. {@code members[value eq "123"]}.</li>
 * </ul>
 */
public final class ScimPatch {

    /** The schema URI of PATCH requests. */
    public static final String PATCH_OP_SCHEMA = "urn:ietf:params:scim:api:messages:2.0:PatchOp";

    private ScimPatch() {
    }

    /**
     * Builds a PATCH request body.
     *
     * @param modifications the modifications
     * @param multiValued   tells whether an attribute is multi-valued
     * @return the request body
     */
    public static ObjectNode build(List<Modification> modifications, Predicate<String> multiValued) {
        ObjectNode body = Json.object();
        body.putArray("schemas").add(PATCH_OP_SCHEMA);
        ArrayNode ops = body.putArray("Operations");
        for (Modification m : modifications) {
            String path = m.attributeName();
            boolean multi = multiValued.test(path);
            switch (m.operation()) {
                case ADD -> {
                    if (!m.values().isEmpty()) {
                        op(ops, "add", path).set("value", value(m.values(), multi));
                    }
                }
                case REPLACE -> {
                    if (m.values().isEmpty()) {
                        op(ops, "remove", path);
                    } else {
                        op(ops, "replace", path).set("value", value(m.values(), multi));
                    }
                }
                case DELETE -> {
                    if (m.values().isEmpty() || !multi) {
                        op(ops, "remove", path);
                    } else {
                        for (Object v : m.values()) {
                            op(ops, "remove", path + "[value eq " + ScimFilterTranslator.quote(filterValue(v)) + "]");
                        }
                    }
                }
                default -> throw new IllegalStateException("unexpected operation " + m.operation());
            }
        }
        return body;
    }

    /**
     * Builds a PATCH request body from mapping names (see {@link ScimPath}), with values
     * converted by the schema model:
     * <ul>
     *   <li>typed names ({@code emails@work}): ADD becomes {@code add} on {@code emails} with
     *       <code>[{"type":"work","value":…}]</code>; REPLACE becomes {@code replace} on
     *       {@code emails[type eq "work"].value}, or with {@code removeAdd} a {@code remove} on
     *       {@code emails[type eq "work"]} followed by the {@code add}; REPLACE and DELETE without
     *       values remove the element, DELETE with values the elements with the value;</li>
     *   <li>the {@code value} sub-attribute of multi-valued complex attributes
     *       ({@code members.value}) addresses the elements: values are sent as
     *       <code>[{"value":…}]</code>, deleted values as {@code members[value eq "…"]};</li>
     *   <li>other names are sent with their attribute path, extension attributes qualified
     *       with the schema URI.</li>
     * </ul>
     *
     * @param modifications the modifications
     * @param writer        resolves names and converts values
     * @param removeAdd     whether REPLACE of typed names removes and adds the element
     * @return the request body
     * @throws IllegalArgumentException if a name or value is invalid
     */
    static ObjectNode build(List<Modification> modifications, ScimResourceWriter writer, boolean removeAdd) {
        ObjectNode body = Json.object();
        body.putArray("schemas").add(PATCH_OP_SCHEMA);
        ArrayNode ops = body.putArray("Operations");
        for (Modification m : modifications) {
            ScimPath path = writer.path(m.attributeName());
            List<JsonNode> values = m.values().stream().filter(java.util.Objects::nonNull)
                    .map(v -> writer.convert(path, v)).toList();
            if (path.isTyped()) {
                typed(ops, m.operation(), path, values, removeAdd);
            } else if (path.subAttribute() != null && writer.isMultiValued(path.parent())) {
                elements(ops, m.operation(), path, values);
            } else {
                plain(ops, m.operation(), path, values, writer.isMultiValued(path));
            }
        }
        return body;
    }

    private static void typed(ArrayNode ops, Modification.Operation operation, ScimPath path, List<JsonNode> values,
                              boolean removeAdd) {
        String sub = java.util.Objects.requireNonNull(path.valueSubAttribute());
        String explicit = path.subAttribute() == null ? "" : "." + path.subAttribute();
        if (values.isEmpty()) {
            if (operation != Modification.Operation.ADD) {
                op(ops, "remove", path.elementPath() + explicit);
            }
            return;
        }
        switch (operation) {
            case ADD -> op(ops, "add", path.attributePath()).set("value", element(path, sub, values));
            case REPLACE -> {
                if (removeAdd) {
                    op(ops, "remove", path.elementPath());
                    op(ops, "add", path.attributePath()).set("value", element(path, sub, values));
                } else {
                    op(ops, "replace", path.patchPath()).set("value", single(path, values));
                }
            }
            case DELETE -> values.forEach(v -> op(ops, "remove", path.valuePath(sub, literal(v)) + explicit));
            default -> throw new IllegalStateException("unexpected operation " + operation);
        }
    }

    private static ArrayNode element(ScimPath path, String sub, List<JsonNode> values) {
        ArrayNode array = Json.mapper().createArrayNode();
        ObjectNode element = array.addObject();
        element.put("type", path.type());
        element.set(sub, single(path, values));
        return array;
    }

    private static JsonNode single(ScimPath path, List<JsonNode> values) {
        if (values.size() != 1) {
            throw new IllegalArgumentException("SCIM attribute '" + path.canonicalName() + "' takes a single value");
        }
        return values.getFirst();
    }

    private static void elements(ArrayNode ops, Modification.Operation operation, ScimPath path,
                                 List<JsonNode> values) {
        String sub = java.util.Objects.requireNonNull(path.subAttribute());
        boolean value = sub.equalsIgnoreCase("value");
        String attribute = path.parent().attributePath();
        if (values.isEmpty()) {
            if (operation != Modification.Operation.ADD) {
                op(ops, "remove", value ? attribute : path.attributePath());
            }
            return;
        }
        switch (operation) {
            case ADD, REPLACE -> {
                String op = operation == Modification.Operation.ADD ? "add" : "replace";
                if (value) {
                    ArrayNode array = Json.mapper().createArrayNode();
                    values.forEach(v -> array.addObject().set("value", v));
                    op(ops, op, attribute).set("value", array);
                } else {
                    op(ops, op, path.attributePath()).set("value", values.size() == 1 ? values.getFirst()
                            : Json.mapper().createArrayNode().addAll(values));
                }
            }
            case DELETE -> values.forEach(v -> op(ops, "remove",
                    path.parent().valuePath(sub, literal(v)) + (value ? "" : "." + sub)));
            default -> throw new IllegalStateException("unexpected operation " + operation);
        }
    }

    private static void plain(ArrayNode ops, Modification.Operation operation, ScimPath path, List<JsonNode> values,
                              boolean multi) {
        String attribute = path.attributePath();
        if (values.isEmpty()) {
            if (operation != Modification.Operation.ADD) {
                op(ops, "remove", attribute);
            }
            return;
        }
        JsonNode value = !multi && values.size() == 1 ? values.getFirst()
                : Json.mapper().createArrayNode().addAll(values);
        switch (operation) {
            case ADD -> op(ops, "add", attribute).set("value", value);
            case REPLACE -> op(ops, "replace", attribute).set("value", value);
            case DELETE -> {
                if (multi) {
                    values.forEach(v -> op(ops, "remove", path.valuePath("value", literal(v))));
                } else {
                    op(ops, "remove", attribute);
                }
            }
            default -> throw new IllegalStateException("unexpected operation " + operation);
        }
    }

    /** Renders a value as filter literal; complex values by their {@code value} sub-attribute. */
    private static String literal(JsonNode value) {
        JsonNode v = value.isObject() && value.has("value") ? value.get("value") : value;
        if (v.isString()) {
            return ScimFilterTranslator.quote(v.asString());
        }
        return v.isValueNode() ? v.toString() : ScimFilterTranslator.quote(v.toString());
    }

    /**
     * Tells whether a PATCH body built by {@link #build} contains at least one operation.
     *
     * @param patch the PATCH request body
     * @return {@code true} if {@code Operations} is a non-empty array
     */
    public static boolean hasOperations(ObjectNode patch) {
        JsonNode ops = patch.path("Operations");
        return ops.isArray() && !ops.isEmpty();
    }

    /**
     * Converts a value to JSON. JSON object strings become objects.
     *
     * @param value the value
     * @return the JSON node
     */
    public static JsonNode toNode(Object value) {
        if (value instanceof String s && s.startsWith("{") && s.endsWith("}")) {
            try {
                JsonNode node = Json.mapper().readTree(s);
                if (node.isObject()) {
                    return node;
                }
            } catch (JacksonException e) {
                // not JSON, send as string
            }
        }
        return Json.toNode(value);
    }

    private static JsonNode value(List<Object> values, boolean multi) {
        if (!multi && values.size() == 1) {
            return toNode(values.getFirst());
        }
        ArrayNode array = Json.mapper().createArrayNode();
        values.forEach(v -> array.add(toNode(v)));
        return array;
    }

    private static String filterValue(Object value) {
        JsonNode node = toNode(value);
        if (node.isObject()) {
            JsonNode v = node.path("value");
            return v.isMissingNode() ? node.toString() : v.asString();
        }
        return Attribute.asString(value);
    }

    private static ObjectNode op(ArrayNode ops, String op, String path) {
        ObjectNode node = ops.addObject();
        node.put("op", op);
        node.put("path", path);
        return node;
    }
}
