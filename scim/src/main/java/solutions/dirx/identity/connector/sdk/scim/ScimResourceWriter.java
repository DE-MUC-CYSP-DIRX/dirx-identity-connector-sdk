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
import java.math.BigInteger;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.rest.Json;
import solutions.dirx.identity.connector.sdk.scim.ScimAttributeDefinition.Type;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes connector attributes into SCIM resources, following the naming grammar of
 * {@link ScimPath} and the types of the {@link ScimSchemaModel}:
 *
 * <ul>
 *   <li>{@code attr}: the value, or an array for multi-valued attributes; elements of complex
 *       attributes are JSON object strings, or plain values for the {@code value}
 *       sub-attribute</li>
 *   <li>{@code attr.sub}: the sub-attribute of a complex attribute; for multi-valued attributes
 *       the n-th value goes into the n-th element without {@code type}</li>
 *   <li>{@code attr@type[.sub]}: the sub-attribute ({@code value} by default) of the element
 *       with the type; names with the same type share one element</li>
 *   <li>{@code urn:…:attr}: the same inside the extension object, whose URI is added to
 *       {@code schemas}</li>
 * </ul>
 *
 * <p>Values are converted by their type. Invalid values raise an
 * {@link IllegalArgumentException} that names the attribute but never contains the value.
 */
final class ScimResourceWriter {

    private static final JsonNodeFactory NODES = Json.mapper().getNodeFactory();
    private static final Pattern INTEGER = Pattern.compile("-?\\d+");
    private static final Pattern DECIMAL = Pattern.compile("-?\\d+\\.\\d+");

    private final ScimSchemaModel model;
    private final @Nullable String objectType;
    private final boolean strict;
    private final boolean infer;
    private final Predicate<ScimPath> multiValued;
    private final Function<String, ScimPath> resolver;

    /**
     * Creates a writer.
     *
     * @param model       the schema model
     * @param objectType  the object type
     * @param resolver    resolves attribute names
     * @param strict      whether unknown attributes are rejected
     * @param infer       whether values of unknown attributes are converted to booleans and
     *                    numbers when they look like ones
     * @param multiValued tells whether a top-level attribute is multi-valued
     */
    ScimResourceWriter(ScimSchemaModel model, @Nullable String objectType, Function<String, ScimPath> resolver,
                       boolean strict, boolean infer, Predicate<ScimPath> multiValued) {
        this.model = model;
        this.objectType = objectType;
        this.resolver = resolver;
        this.strict = strict;
        this.infer = infer;
        this.multiValued = multiValued;
    }

    /**
     * Resolves an attribute name.
     *
     * @param name the name
     * @return the path
     * @throws IllegalArgumentException if the name is invalid, or unknown in strict mode
     */
    ScimPath path(String name) {
        ScimPath path = resolver.apply(name);
        if (strict && !model.isKnown(objectType, path)) {
            throw new IllegalArgumentException("unknown SCIM attribute '" + name + "'");
        }
        return path;
    }

    /**
     * Builds a new resource.
     *
     * @param attributes the attributes
     * @param schemas    the schema URIs every resource contains
     * @return the resource, with {@code schemas} first
     * @throws IllegalArgumentException if a name or value is invalid
     */
    ObjectNode toResource(Collection<Attribute> attributes, List<String> schemas) {
        ObjectNode resource = Json.object();
        for (Attribute a : attributes) {
            List<Object> values = nonNull(a.values());
            if (!values.isEmpty()) {
                add(resource, path(a.name()), values, true);
            }
        }
        List<String> uris = schemaUris(resource, schemas, Set.of());
        if (uris.isEmpty()) {
            return resource;
        }
        ObjectNode ordered = Json.object();
        ArrayNode array = ordered.putArray("schemas");
        uris.forEach(array::add);
        resource.remove("schemas");
        ordered.setAll(resource);
        return ordered;
    }

    /**
     * Applies modifications to a resource read from the provider, for PUT.
     *
     * @param resource      the resource
     * @param modifications the modifications
     * @param schemas       the schema URIs every resource contains
     * @throws IllegalArgumentException if a name or value is invalid
     */
    void apply(ObjectNode resource, List<Modification> modifications, List<String> schemas) {
        Set<String> touched = new LinkedHashSet<>();
        for (Modification m : modifications) {
            ScimPath path = path(m.attributeName());
            if (path.schema() != null) {
                touched.add(path.schema());
            }
            List<Object> values = nonNull(m.values());
            switch (m.operation()) {
                case REPLACE -> {
                    if (path.isTyped() && !values.isEmpty()) {
                        // keeps the other sub-attributes of the element, e.g. primary
                        add(resource, path, values, true);
                    } else {
                        clear(resource, path);
                        add(resource, path, values, true);
                    }
                }
                case ADD -> add(resource, path, values, false);
                case DELETE -> {
                    if (values.isEmpty()) {
                        clear(resource, path);
                    } else {
                        remove(resource, path, values);
                    }
                }
                default -> throw new IllegalStateException("unexpected operation " + m.operation());
            }
        }
        List<String> uris = schemaUris(resource, schemas, touched);
        if (!uris.isEmpty() || resource.has("schemas")) {
            ArrayNode array = NODES.arrayNode();
            uris.forEach(array::add);
            resource.set("schemas", array);
        }
    }

    private static List<Object> nonNull(List<Object> values) {
        return values.stream().filter(java.util.Objects::nonNull).toList();
    }

    // ---- schemas ------------------------------------------------------------------------

    private List<String> schemaUris(ObjectNode resource, List<String> base, Set<String> touched) {
        List<String> uris = new ArrayList<>();
        for (JsonNode s : resource.path("schemas").values()) {
            if (s.isString()) {
                addIgnoreCase(uris, s.asString());
            }
        }
        base.forEach(u -> addIgnoreCase(uris, u));
        Set<String> extensions = new LinkedHashSet<>();
        model.resourceType(objectType).ifPresent(t -> t.extensions().forEach(e -> extensions.add(lower(e.schema()))));
        touched.forEach(u -> extensions.add(lower(u)));
        for (Map.Entry<String, JsonNode> e : resource.properties()) {
            if (e.getValue().isObject() && e.getKey().indexOf(':') > 0 && ScimPath.validSchemaUri(e.getKey())) {
                addIgnoreCase(uris, e.getKey());
            }
        }
        uris.removeIf(u -> extensions.contains(lower(u)) && base.stream().noneMatch(u::equalsIgnoreCase)
                && existingKey(resource, u) == null);
        return uris;
    }

    private static void addIgnoreCase(List<String> list, String value) {
        if (list.stream().noneMatch(value::equalsIgnoreCase)) {
            list.add(value);
        }
    }

    // ---- write operations ---------------------------------------------------------------

    /**
     * Adds values. Single-valued targets are replaced; values of multi-valued targets are
     * appended unless present ({@code append} skips the presence check).
     */
    private void add(ObjectNode resource, ScimPath path, List<Object> values, boolean append) {
        if (values.isEmpty()) {
            return;
        }
        ObjectNode container = container(resource, path, true);
        String attr = name(container, path.attribute(), definition(path).map(ScimAttributeDefinition::name));
        String sub = path.valueSubAttribute();
        if (path.isTyped()) {
            ObjectNode element = typedElement(array(container, attr), path.type());
            element.set(subName(path, element), single(path, values));
        } else if (sub != null && isMultiComplex(path)) {
            ArrayNode array = array(container, attr);
            if (append) {
                List<ObjectNode> untyped = new ArrayList<>();
                for (JsonNode e : array.values()) {
                    if (e.isObject() && !e.has("type") && !has(e, sub)) {
                        untyped.add((ObjectNode) e);
                    }
                }
                for (int i = 0; i < values.size(); i++) {
                    ObjectNode element = i < untyped.size() ? untyped.get(i) : array.addObject();
                    element.set(subName(path, element), convert(path, values.get(i)));
                }
            } else {
                for (Object v : values) {
                    JsonNode converted = convert(path, v);
                    boolean present = false;
                    for (JsonNode e : array.values()) {
                        present |= e.isObject() && matches(field(e, sub), converted);
                    }
                    if (!present) {
                        ObjectNode element = array.addObject();
                        element.set(subName(path, element), converted);
                    }
                }
            }
        } else if (sub != null) {
            ObjectNode object = object(container, attr);
            object.set(subName(path, object), many(path, values, false));
        } else if (multiValued.test(path)) {
            ArrayNode array = array(container, attr);
            for (Object v : values) {
                JsonNode converted = convert(path, v);
                if (append || !contains(array, converted)) {
                    array.add(converted);
                }
            }
        } else {
            container.set(attr, many(path, values, false));
        }
    }

    /** Removes the values a path addresses. */
    private void clear(ObjectNode resource, ScimPath path) {
        ObjectNode container = container(resource, path, false);
        String attr = container == null ? null : existingKey(container, path.attribute());
        if (attr == null) {
            return;
        }
        JsonNode target = container.get(attr);
        String sub = path.valueSubAttribute();
        if (target.isArray()) {
            ArrayNode array = (ArrayNode) target;
            for (int i = array.size() - 1; i >= 0; i--) {
                JsonNode e = array.get(i);
                if (path.isTyped() && !isType(e, path.type())) {
                    continue;
                }
                if (sub == null || sub.equalsIgnoreCase("value") || !e.isObject()) {
                    array.remove(i);
                } else {
                    removeField((ObjectNode) e, sub);
                    if (isEmptyElement(e)) {
                        array.remove(i);
                    }
                }
            }
        } else if (sub != null && target.isObject()) {
            removeField((ObjectNode) target, sub);
        } else if (sub == null) {
            container.remove(attr);
        }
        cleanUp(resource, container, attr, path);
    }

    /** Removes the given values (DELETE with values). */
    private void remove(ObjectNode resource, ScimPath path, List<Object> values) {
        ObjectNode container = container(resource, path, false);
        String attr = container == null ? null : existingKey(container, path.attribute());
        if (attr == null) {
            return;
        }
        List<JsonNode> converted = values.stream().map(v -> convert(path, v)).toList();
        JsonNode target = container.get(attr);
        String sub = path.valueSubAttribute();
        if (target.isArray()) {
            ArrayNode array = (ArrayNode) target;
            for (int i = array.size() - 1; i >= 0; i--) {
                JsonNode e = array.get(i);
                if (path.isTyped() && !isType(e, path.type())) {
                    continue;
                }
                JsonNode current = sub == null ? e : field(e, sub);
                if (converted.stream().noneMatch(c -> matches(current, c))) {
                    continue;
                }
                if (sub == null || sub.equalsIgnoreCase("value") || !e.isObject()) {
                    array.remove(i);
                } else {
                    removeField((ObjectNode) e, sub);
                    if (isEmptyElement(e)) {
                        array.remove(i);
                    }
                }
            }
        } else if (sub != null && target.isObject()) {
            JsonNode current = field(target, sub);
            if (converted.stream().anyMatch(c -> matches(current, c))) {
                removeField((ObjectNode) target, sub);
            }
        } else if (sub == null && converted.stream().anyMatch(c -> matches(target, c))) {
            container.remove(attr);
        }
        cleanUp(resource, container, attr, path);
    }

    private static void cleanUp(ObjectNode resource, ObjectNode container, String attr, ScimPath path) {
        JsonNode target = container.get(attr);
        if (target != null && target.isContainer() && target.isEmpty()) {
            container.remove(attr);
        }
        if (path.schema() != null && container.isEmpty()) {
            String key = existingKey(resource, path.schema());
            if (key != null) {
                resource.remove(key);
            }
        }
    }

    private static boolean isEmptyElement(JsonNode element) {
        for (Map.Entry<String, JsonNode> e : element.properties()) {
            if (!e.getKey().equalsIgnoreCase("type") && !e.getKey().equalsIgnoreCase("primary")) {
                return false;
            }
        }
        return true;
    }

    // ---- JSON navigation ----------------------------------------------------------------

    private static @Nullable ObjectNode container(ObjectNode resource, ScimPath path, boolean create) {
        if (path.schema() == null) {
            return resource;
        }
        String key = existingKey(resource, path.schema());
        if (key != null && resource.get(key).isObject()) {
            return (ObjectNode) resource.get(key);
        }
        return create ? resource.putObject(key == null ? path.schema() : key) : null;
    }

    private static ArrayNode array(ObjectNode container, String attr) {
        JsonNode node = container.get(attr);
        if (node != null && node.isArray()) {
            return (ArrayNode) node;
        }
        ArrayNode array = container.putArray(attr);
        if (node != null && !node.isNull()) {
            array.add(node);
        }
        return array;
    }

    private static ObjectNode object(ObjectNode container, String attr) {
        JsonNode node = container.get(attr);
        if (node != null && node.isObject()) {
            return (ObjectNode) node;
        }
        return container.putObject(attr);
    }

    private static ObjectNode typedElement(ArrayNode array, @Nullable String type) {
        for (JsonNode e : array.values()) {
            if (isType(e, type)) {
                return (ObjectNode) e;
            }
        }
        ObjectNode element = array.addObject();
        element.put("type", type);
        return element;
    }

    private static boolean isType(JsonNode element, @Nullable String type) {
        return element.isObject() && type != null && field(element, "type").isString()
                && field(element, "type").asString().equalsIgnoreCase(type);
    }

    private static JsonNode field(JsonNode node, String name) {
        if (!node.isObject()) {
            return NODES.missingNode();
        }
        String key = existingKey((ObjectNode) node, name);
        return key == null ? NODES.missingNode() : node.get(key);
    }

    private static boolean has(JsonNode node, String name) {
        return !field(node, name).isMissingNode();
    }

    private static void removeField(ObjectNode node, String name) {
        String key = existingKey(node, name);
        if (key != null) {
            node.remove(key);
        }
    }

    private static @Nullable String existingKey(ObjectNode node, String name) {
        for (Map.Entry<String, JsonNode> e : node.properties()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getKey();
            }
        }
        return null;
    }

    private static String name(ObjectNode node, String name, Optional<String> defined) {
        String key = existingKey(node, name);
        return key != null ? key : defined.orElse(name);
    }

    private String subName(ScimPath path, ObjectNode element) {
        String sub = path.valueSubAttribute();
        if (sub == null) {
            throw new IllegalStateException("path without sub-attribute: " + path);
        }
        Optional<String> defined = model.valueDefinition(objectType, path).map(ScimAttributeDefinition::name);
        return name(element, sub, defined);
    }

    private Optional<ScimAttributeDefinition> definition(ScimPath path) {
        return model.definition(objectType, path);
    }

    private boolean isMultiComplex(ScimPath path) {
        return multiValued.test(path.parent());
    }

    /**
     * Tells whether the attribute of a path is multi-valued.
     *
     * @param path the path
     * @return {@code true} if multi-valued
     */
    boolean isMultiValued(ScimPath path) {
        return multiValued.test(path);
    }

    private static boolean contains(ArrayNode array, JsonNode value) {
        for (JsonNode e : array.values()) {
            if (matches(e, value)) {
                return true;
            }
        }
        return false;
    }

    /** Compares values; complex elements match by their {@code value} sub-attribute if both have one. */
    static boolean matches(JsonNode current, JsonNode value) {
        if (current.isMissingNode()) {
            return false;
        }
        if (current.equals(value)) {
            return true;
        }
        if (current.isObject() && value.isObject()) {
            JsonNode a = field(current, "value");
            JsonNode b = field(value, "value");
            return !a.isMissingNode() && matches(a, b);
        }
        if (current.isObject() != value.isObject()) {
            JsonNode element = current.isObject() ? current : value;
            JsonNode scalar = current.isObject() ? value : current;
            return matches(field(element, "value"), scalar);
        }
        return current.isValueNode() && value.isValueNode() && current.asString().equals(value.asString());
    }

    // ---- values ---------------------------------------------------------------------------

    private JsonNode single(ScimPath path, List<Object> values) {
        if (values.size() != 1) {
            throw new IllegalArgumentException("SCIM attribute '" + path.canonicalName() + "' takes a single value");
        }
        return convert(path, values.getFirst());
    }

    private JsonNode many(ScimPath path, List<Object> values, boolean asArray) {
        if (values.size() == 1 && !asArray) {
            return convert(path, values.getFirst());
        }
        ArrayNode array = NODES.arrayNode();
        values.forEach(v -> array.add(convert(path, v)));
        return array;
    }

    /**
     * Converts a value by the type of the path: booleans, integers and decimals become JSON
     * booleans and numbers, date-times are validated, binary values are Base64 encoded, complex
     * values are JSON objects. Values of unknown attributes are sent as given (JSON object strings
     * as objects), or inferred if enabled.
     *
     * @param path  the path
     * @param value the value
     * @return the JSON value
     * @throws IllegalArgumentException if the value does not match the type; the message does
     *                                  not contain the value
     */
    JsonNode convert(ScimPath path, Object value) {
        if (path.hint() == null && !model.isKnown(objectType, path)) {
            return infer ? infer(value) : ScimPatch.toNode(value);
        }
        Type type = model.type(objectType, path);
        try {
            return switch (type) {
                case BOOLEAN -> toBoolean(value);
                case INTEGER -> toInteger(value);
                case DECIMAL -> toDecimal(value);
                case DATE_TIME -> toDateTime(value);
                case BINARY -> toBinary(value);
                case COMPLEX -> toComplex(path, value);
                case STRING, REFERENCE -> NODES.stringNode(text(value));
            };
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw new IllegalArgumentException("invalid value for SCIM attribute '" + path.canonicalName()
                    + "': expected " + type.scimName(), null);
        }
    }

    private static String text(Object value) {
        return switch (value) {
            case String s -> s;
            case SecretValue s -> s.reveal();
            case byte[] bytes -> Base64.getEncoder().encodeToString(bytes);
            default -> String.valueOf(value);
        };
    }

    private static JsonNode toBoolean(Object value) {
        if (value instanceof Boolean b) {
            return NODES.booleanNode(b);
        }
        if (value instanceof String s) {
            String v = s.strip().toLowerCase(Locale.ROOT);
            if (v.equals("true") || v.equals("false")) {
                return NODES.booleanNode(Boolean.parseBoolean(v));
            }
        }
        throw new IllegalArgumentException();
    }

    private static JsonNode toInteger(Object value) {
        return switch (value) {
            case Integer i -> NODES.numberNode(i);
            case Long l -> integral(l);
            case String s -> integral(Long.parseLong(s.strip()));
            default -> throw new IllegalArgumentException();
        };
    }

    private static JsonNode integral(long value) {
        return value == (int) value ? NODES.numberNode((int) value) : NODES.numberNode(value);
    }

    private static JsonNode toDecimal(Object value) {
        return switch (value) {
            case Integer i -> NODES.numberNode(i);
            case Long l -> integral(l);
            case String s -> NODES.numberNode(new BigDecimal(s.strip()));
            default -> throw new IllegalArgumentException();
        };
    }

    private static JsonNode toDateTime(Object value) {
        if (!(value instanceof String s)) {
            throw new IllegalArgumentException();
        }
        DateTimeFormatter.ISO_DATE_TIME.parse(s.strip());
        return NODES.stringNode(s.strip());
    }

    private static JsonNode toBinary(Object value) {
        if (value instanceof byte[] bytes) {
            return NODES.stringNode(Base64.getEncoder().encodeToString(bytes));
        }
        if (value instanceof String s) {
            Base64.getDecoder().decode(s.strip());
            return NODES.stringNode(s.strip());
        }
        throw new IllegalArgumentException();
    }

    private JsonNode toComplex(ScimPath path, Object value) {
        if (value instanceof String s) {
            String v = s.strip();
            if (v.startsWith("{")) {
                try {
                    JsonNode node = Json.mapper().readTree(v);
                    if (node.isObject()) {
                        return node;
                    }
                } catch (JacksonException e) {
                    throw new IllegalArgumentException();
                }
            }
        }
        boolean hasValue = path.subAttribute() == null && !path.isTyped()
                && model.definition(objectType, path).flatMap(d -> d.subAttribute("value")).isPresent();
        if (!hasValue) {
            throw new IllegalArgumentException();
        }
        ObjectNode element = NODES.objectNode();
        element.set("value", convert(ScimPath.of(path.schema(), path.attribute(), null, "value"), value));
        return element;
    }

    private static JsonNode infer(Object value) {
        if (value instanceof String s) {
            String v = s.strip();
            if (v.equalsIgnoreCase("true") || v.equalsIgnoreCase("false")) {
                return NODES.booleanNode(Boolean.parseBoolean(v.toLowerCase(Locale.ROOT)));
            }
            if (INTEGER.matcher(v).matches() || DECIMAL.matcher(v).matches()) {
                if (v.indexOf('.') >= 0) {
                    return NODES.numberNode(new BigDecimal(v));
                }
                BigInteger number = new BigInteger(v);
                return number.bitLength() < 64 ? integral(number.longValue()) : NODES.numberNode(number);
            }
        }
        return ScimPatch.toNode(value);
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
