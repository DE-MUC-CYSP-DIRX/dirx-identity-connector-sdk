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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.ValueConversion;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes attribute values as SCIM JSON with the types of a {@link ScimSchemaModel}.
 *
 * <p>Each value is converted with {@link ValueConversion} to the type of its attribute, then
 * rendered: strings as strings, booleans as booleans, numbers as numbers, instants as
 * {@code dateTime} strings, {@code byte[]} as Base64, secrets revealed, and {@link ComplexValue}s
 * as objects. The schema decides whether an attribute is an array. Complex values nested deeper
 * than one level are rejected. Extension attributes ({@code urn:…:User:department}) are written
 * into the object of their schema, whose URI is added to {@code schemas}. Attributes unknown to
 * the model keep their Java types (several values become an array); with {@code inferValueTypes},
 * their strings that look like booleans or numbers are written as such.
 */
final class ScimResourceWriter {

    private static final Pattern NUMBER = Pattern.compile("-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");

    private final ScimSchemaModel model;
    private final @Nullable String objectType;
    private final boolean strictSchema;
    private final boolean inferValueTypes;
    private final UnaryOperator<AttributePath> resolver;

    /**
     * Creates a writer.
     *
     * @param model           the schema model
     * @param objectType      the object type
     * @param strictSchema    reject attributes unknown to the model
     * @param inferValueTypes write strings of unknown attributes that look like booleans or numbers as such
     */
    ScimResourceWriter(ScimSchemaModel model, @Nullable String objectType, boolean strictSchema,
                       boolean inferValueTypes) {
        this(model, objectType, strictSchema, inferValueTypes, p -> model.resolve(objectType, p));
    }

    /**
     * Creates a writer with a custom resolution of paths.
     *
     * @param model           the schema model
     * @param objectType      the object type
     * @param strictSchema    reject attributes unknown to the model
     * @param inferValueTypes write strings of unknown attributes that look like booleans or numbers as such
     * @param resolver        resolves paths, see {@link ScimSchemaModel#resolve}
     */
    ScimResourceWriter(ScimSchemaModel model, @Nullable String objectType, boolean strictSchema,
                       boolean inferValueTypes, UnaryOperator<AttributePath> resolver) {
        this.model = model;
        this.objectType = objectType;
        this.strictSchema = strictSchema;
        this.inferValueTypes = inferValueTypes;
        this.resolver = resolver;
    }

    /**
     * Resolves a path with the model.
     *
     * @param path the path
     * @return the resolved path
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for unknown attributes of a
     *                            strict schema
     */
    AttributePath resolve(AttributePath path) throws ConnectorException {
        AttributePath resolved = resolver.apply(path);
        if (strictSchema && !model.isKnown(objectType, resolved)) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "unknown SCIM attribute '"
                    + ScimPaths.attributesEntry(resolved) + "'");
        }
        return resolved;
    }

    /**
     * Resolves an attribute name of a create or replace request, which must not have a
     * sub-attribute or selector.
     *
     * @param name the attribute name
     * @return the resolved attribute name
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} if the name is invalid
     */
    String resolveName(String name) throws ConnectorException {
        AttributePath path;
        try {
            path = AttributePath.parse(name);
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "invalid SCIM attribute name '" + name + "'", e);
        }
        if (path.hasSelector() || path.hasSubAttribute()) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "invalid SCIM attribute name '" + name
                    + "': write complex attributes as ComplexValue");
        }
        return resolve(path).attribute();
    }

    /**
     * Builds a resource from attributes.
     *
     * @param attributes  the attributes; values of {@code schemas} are added to the schema URIs
     * @param baseSchemas the schema URIs of the resource
     * @return the resource, starting with {@code schemas} if any
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for invalid names or value
     *                            counts, {@link ErrorCode#SCHEMA_VIOLATION} if a value does not
     *                            fit the type
     */
    ObjectNode toResource(List<Attribute> attributes, List<String> baseSchemas) throws ConnectorException {
        List<String> schemas = new ArrayList<>(baseSchemas);
        ObjectNode body = Json.object();
        for (Attribute a : attributes) {
            if (a.values().isEmpty()) {
                continue;
            }
            if (a.name().equalsIgnoreCase("schemas")) {
                for (Object v : a.values()) {
                    addIgnoreCase(schemas, ValueConversion.toText(v));
                }
                continue;
            }
            String name = resolveName(a.name());
            put(body, name, attributeValue(name, a.values()), schemas);
        }
        ObjectNode resource = Json.object();
        if (!schemas.isEmpty()) {
            ArrayNode array = resource.putArray("schemas");
            schemas.forEach(array::add);
        }
        resource.setAll(body);
        return resource;
    }

    /**
     * Converts the values of a top-level attribute: an array if the attribute is multi-valued,
     * otherwise one value.
     *
     * @param attribute the resolved attribute name
     * @param values    the values
     * @return the JSON value
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} if a single-valued attribute
     *                            gets several values, {@link ErrorCode#SCHEMA_VIOLATION} if a value
     *                            does not fit the type
     */
    JsonNode attributeValue(String attribute, List<Object> values) throws ConnectorException {
        Optional<AttributeInfo> info = model.attributeInfo(objectType, attribute);
        boolean multi = info.map(attributeInfo -> attributeInfo.multiValued() || model.isMultiValued(objectType, attribute)).orElseGet(() -> values.size() > 1 || model.isMultiValued(objectType, attribute));
        return shape(attribute, convert(attribute, values, info.orElse(null), 0), multi);
    }

    /**
     * Converts the values of a PATCH operation for its target: one value for single-valued
     * targets and selector targets, an array for multi-valued targets.
     *
     * @param path   the resolved target
     * @param values the values
     * @return the JSON value
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for invalid value counts,
     *                            {@link ErrorCode#SCHEMA_VIOLATION} if a value does not fit the type
     */
    JsonNode patchValue(AttributePath path, List<Object> values) throws ConnectorException {
        String attribute = path.attribute();
        String sub = path.subAttribute();
        Optional<AttributeInfo> top = model.attributeInfo(objectType, attribute);
        if (sub != null) {
            Optional<AttributeInfo> info = top.flatMap(i -> i.subAttribute(sub));
            String name = attribute + "." + sub;
            boolean multi = info.map(AttributeInfo::multiValued).orElseGet(() -> values.size() > 1);
            return shape(name, convert(name, values, info.orElse(null), 1), multi);
        }
        if (path.hasSelector()) {
            return shape(attribute, convert(attribute, values, top.orElse(null), 0), false);
        }
        return attributeValue(attribute, values);
    }

    private static JsonNode shape(String name, List<JsonNode> nodes, boolean multi) throws ConnectorException {
        if (multi) {
            ArrayNode array = Json.mapper().createArrayNode();
            nodes.forEach(array::add);
            return array;
        }
        if (nodes.size() != 1) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "attribute " + name + " takes one value");
        }
        return nodes.getFirst();
    }

    private List<JsonNode> convert(String name, List<Object> values, @Nullable AttributeInfo info, int depth)
            throws ConnectorException {
        List<JsonNode> result = new ArrayList<>(values.size());
        for (Object v : values) {
            Object converted = info != null ? ValueConversion.convert(name, v, info) : v;
            result.add(node(name, converted, info, depth));
        }
        return result;
    }

    private JsonNode node(String name, Object value, @Nullable AttributeInfo info, int depth) throws ConnectorException {
        if (value instanceof ComplexValue(List<Attribute> attributes)) {
            if (depth > 0) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST,
                        "complex values of " + name + " cannot be nested deeper than one level");
            }
            ObjectNode object = Json.object();
            for (Attribute sub : attributes) {
                Optional<AttributeInfo> subInfo = info == null ? Optional.empty() : info.subAttribute(sub.name());
                String subName = subInfo.map(AttributeInfo::name).orElse(sub.name());
                List<JsonNode> nodes = new ArrayList<>();
                for (Object v : sub.values()) {
                    nodes.add(node(name + "." + subName, v, subInfo.orElse(null), depth + 1));
                }
                if (!nodes.isEmpty()) {
                    boolean multi = subInfo.map(AttributeInfo::multiValued).orElseGet(() -> nodes.size() > 1);
                    object.set(subName, shape(name + "." + subName, nodes, multi));
                }
            }
            return object;
        }
        if (info == null && inferValueTypes && value instanceof String s) {
            return infer(s);
        }
        return Json.toNode(value);
    }

    private static JsonNode infer(String value) {
        String v = value.strip();
        if (v.equalsIgnoreCase("true") || v.equalsIgnoreCase("false")) {
            return Json.toNode(Boolean.parseBoolean(v));
        }
        if (NUMBER.matcher(v).matches()) {
            return Json.toNode(new BigDecimal(v));
        }
        return Json.toNode(value);
    }

    /**
     * Sets a top-level attribute of a resource; extension attributes go into the object of their
     * schema, whose URI is added to the schema URIs.
     *
     * @param resource  the resource
     * @param attribute the resolved attribute name
     * @param value     the value
     * @param schemas   the schema URIs, extended by extension URIs
     */
    static void put(ObjectNode resource, String attribute, JsonNode value, List<String> schemas) {
        int colon = attribute.lastIndexOf(':');
        if (colon < 0) {
            resource.set(attribute, value);
            return;
        }
        String uri = attribute.substring(0, colon);
        ObjectNode extension = null;
        for (Map.Entry<String, JsonNode> e : resource.properties()) {
            if (e.getKey().equalsIgnoreCase(uri) && e.getValue().isObject()) {
                extension = (ObjectNode) e.getValue();
            }
        }
        if (extension == null) {
            extension = resource.putObject(uri);
        }
        extension.set(attribute.substring(colon + 1), value);
        addIgnoreCase(schemas, uri);
    }

    private static void addIgnoreCase(List<String> list, String value) {
        if (list.stream().noneMatch(s -> s.equalsIgnoreCase(value))) {
            list.add(value);
        }
    }
}
