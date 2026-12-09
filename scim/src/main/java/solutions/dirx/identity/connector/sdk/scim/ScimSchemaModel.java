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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.rest.Json;
import solutions.dirx.identity.connector.sdk.scim.ScimAttributeDefinition.Mutability;
import solutions.dirx.identity.connector.sdk.scim.ScimAttributeDefinition.Returned;
import solutions.dirx.identity.connector.sdk.scim.ScimAttributeDefinition.Type;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * The SCIM schema model of a connector: resource types, schemas and attribute definitions,
 * plus the adjustments of the configuration. The model is immutable; it is built with a
 * {@link Builder}, where later sources override earlier ones:
 *
 * <ol>
 * <li>the built-in RFC 7643 definitions ({@link #builtIn()}): the core User and Group schemas,
 *     the EnterpriseUser extension and the User and Group resource types</li>
 * <li>discovered and configured definitions ({@link Builder#definitions(JsonNode)}) in the format
 *     of {@code /Schemas} and {@code /ResourceTypes}; an attribute definition replaces the
 *     attribute of the same name, other attributes of the schema are kept</li>
 * <li>adjustments: endpoints of object types, additional multi-valued attributes, attribute
 *     types and the attributes written unquoted in filters</li>
 * </ol>
 *
 * <p>Attributes are addressed with {@link AttributePath}s ({@code userName},
 * {@code name.givenName}, {@code emails[type eq "work"].value},
 * {@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department}) and resolved per
 * object type ({@link #resolve}): the object type selects a resource type, by its endpoint if one
 * is configured, otherwise by name. Unqualified names refer to the core schema of the resource
 * type; names qualified with the core schema URI are reduced to unqualified names, extension
 * attributes keep their qualified names. Names are compared ignoring case.
 */
public final class ScimSchemaModel {

    /** The schema URI of SCIM {@code Schema} resources. */
    public static final String SCHEMA_RESOURCE = "urn:ietf:params:scim:schemas:core:2.0:Schema";
    /** The schema URI of SCIM {@code ResourceType} resources. */
    public static final String RESOURCE_TYPE_RESOURCE = "urn:ietf:params:scim:schemas:core:2.0:ResourceType";

    private static final Pattern SCHEMA_URI = Pattern.compile("[A-Za-z0-9._~:/?#@!$&'*+,;=%-]+");

    private static final AttributeInfo META = AttributeInfo.complex("meta",
            AttributeInfo.of("resourceType", AttributeType.STRING).asReadOnly(),
            AttributeInfo.of("created", AttributeType.DATE_TIME).asReadOnly(),
            AttributeInfo.of("lastModified", AttributeType.DATE_TIME).asReadOnly(),
            AttributeInfo.of("location", AttributeType.STRING).asReadOnly(),
            AttributeInfo.of("version", AttributeType.STRING).asReadOnly()).asReadOnly();

    private final Map<String, SchemaDefinition> schemas;
    private final Map<String, ScimResourceType> resourceTypes;
    private final Map<String, Endpoint> endpoints;
    private final Set<String> multiValued;
    private final Map<String, Type> attributeTypes;
    private final @Nullable Set<String> nonString;
    private final List<ScimResourceType> orderedResourceTypes;
    private final List<Endpoint> orderedEndpoints;

    private record SchemaDefinition(String uri, Map<String, ScimAttributeDefinition> attributes) {
    }

    private record Endpoint(String objectType, String path) {
    }

    private ScimSchemaModel(Builder b) {
        this.schemas = copy(b.schemas);
        this.resourceTypes = Map.copyOf(b.resourceTypes);
        this.endpoints = Map.copyOf(b.endpoints);
        Set<String> core = new LinkedHashSet<>();
        b.resourceTypes.values().forEach(t -> core.add(lower(t.schema())));
        Set<String> mv = new LinkedHashSet<>();
        for (String name : b.multiValued) {
            mv.add(normalize(name, core));
        }
        this.multiValued = Set.copyOf(mv);
        Map<String, Type> types = new LinkedHashMap<>();
        b.attributeTypes.forEach((name, type) -> types.put(normalize(name, core), type));
        this.attributeTypes = Map.copyOf(types);
        if (b.nonString == null) {
            this.nonString = null;
        } else {
            Set<String> ns = new LinkedHashSet<>();
            for (String name : b.nonString) {
                ns.add(normalize(name, core));
            }
            this.nonString = Set.copyOf(ns);
        }
        this.orderedResourceTypes = List.copyOf(b.resourceTypes.values());
        this.orderedEndpoints = List.copyOf(b.endpoints.values());
    }

    private static Map<String, SchemaDefinition> copy(Map<String, SchemaDefinition> source) {
        Map<String, SchemaDefinition> result = new LinkedHashMap<>();
        source.forEach((k, v) -> result.put(k, new SchemaDefinition(v.uri(),
                java.util.Collections.unmodifiableMap(new LinkedHashMap<>(v.attributes())))));
        return java.util.Collections.unmodifiableMap(result);
    }

    /** Normalizes a configured name ({@code [urn:]attr[.sub]}) to a lookup key. */
    private static String normalize(String name, Set<String> coreSchemas) {
        AttributePath path;
        try {
            path = AttributePath.parse(name.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid SCIM attribute name '" + name.strip() + "'", e);
        }
        if (path.hasSelector()) {
            throw new IllegalArgumentException("invalid SCIM attribute name '" + name.strip() + "'");
        }
        String attribute = path.attribute();
        Optional<String> uri = path.schemaUri();
        if (uri.isPresent() && coreSchemas.contains(lower(uri.get()))) {
            attribute = path.simpleName();
        }
        return key(attribute, path.subAttribute());
    }

    private static String key(String attribute, @Nullable String subAttribute) {
        return lower(attribute) + (subAttribute == null ? "" : "." + lower(subAttribute));
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    /**
     * Tells whether a string is a valid schema URI: an absolute URI without characters that
     * could break out of a filter or PATCH path.
     *
     * @param uri the candidate
     * @return {@code true} if valid
     */
    public static boolean validSchemaUri(@Nullable String uri) {
        if (uri == null || uri.isEmpty() || uri.endsWith(":") || !SCHEMA_URI.matcher(uri).matches()) {
            return false;
        }
        try {
            return URI.create(uri).isAbsolute();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Returns the built-in model: the RFC 7643 core User and Group schemas, the EnterpriseUser
     * extension and the User ({@code /Users}) and Group ({@code /Groups}) resource types.
     *
     * @return the model
     */
    public static ScimSchemaModel builtIn() {
        return BuiltIn.MODEL;
    }

    /** {@return a builder without any definitions} */
    public static Builder builder() {
        return new Builder();
    }

    /** {@return a builder initialized with the definitions and adjustments of this model} */
    public Builder toBuilder() {
        Builder b = new Builder();
        schemas.forEach((k, v) -> b.schemas.put(k, new SchemaDefinition(v.uri(), new LinkedHashMap<>(v.attributes()))));
        orderedResourceTypes.forEach(t -> b.resourceTypes.put(lower(t.name()), t));
        orderedEndpoints.forEach(e -> b.endpoints.put(lower(e.objectType()), e));
        b.multiValued.addAll(multiValued);
        b.attributeTypes.putAll(attributeTypes);
        if (nonString != null) {
            b.nonString = new ArrayList<>(nonString);
        }
        return b;
    }

    /** {@return the resource types, in definition order} */
    public List<ScimResourceType> resourceTypes() {
        return orderedResourceTypes;
    }

    /** {@return the object types: the resource type names and the object types with a configured endpoint} */
    public Set<String> objectTypes() {
        Map<String, String> names = new LinkedHashMap<>();
        orderedResourceTypes.forEach(t -> names.putIfAbsent(lower(t.name()), t.name()));
        orderedEndpoints.forEach(e -> names.putIfAbsent(lower(e.objectType()), e.objectType()));
        return new LinkedHashSet<>(names.values());
    }

    /**
     * Returns the resource type of an object type: the resource type with the configured
     * endpoint of the object type, otherwise the resource type with the name of the object type.
     *
     * @param objectType the object type; {@code null} means {@code User}
     * @return the resource type
     */
    public Optional<ScimResourceType> resourceType(@Nullable String objectType) {
        String type = objectType == null ? "User" : objectType;
        Endpoint endpoint = endpoints.get(lower(type));
        if (endpoint != null) {
            String path = stripSlash(endpoint.path());
            for (ScimResourceType t : orderedResourceTypes) {
                if (t.endpoint().equalsIgnoreCase(path)) {
                    return Optional.of(t);
                }
            }
        }
        return Optional.ofNullable(resourceTypes.get(lower(type)));
    }

    /**
     * Returns the endpoint of an object type: the configured endpoint, otherwise the endpoint of
     * the resource type, otherwise the object type itself.
     *
     * @param objectType the object type; {@code null} means {@code User}
     * @return the path relative to the base URL
     */
    public String endpoint(@Nullable String objectType) {
        String type = objectType == null ? "User" : objectType;
        Endpoint endpoint = endpoints.get(lower(type));
        if (endpoint != null) {
            return endpoint.path();
        }
        return resourceType(type).map(ScimResourceType::endpoint).orElse(type);
    }

    /**
     * Returns the schema URIs every resource of an object type contains: the core schema and
     * the required extensions of its resource type.
     *
     * @param objectType the object type
     * @return the schema URIs; empty if the object type has no known resource type
     */
    public List<String> schemas(@Nullable String objectType) {
        return resourceType(objectType).map(ScimResourceType::requiredSchemaUris).orElse(List.of());
    }

    /**
     * Tells whether a schema is defined.
     *
     * @param uri the schema URI
     * @return {@code true} if the model has a definition of the schema
     */
    public boolean isKnownSchema(String uri) {
        return schemas.containsKey(lower(uri));
    }

    /**
     * Returns the attributes of a schema.
     *
     * @param uri the schema URI
     * @return the top-level attribute definitions; empty if the schema is unknown
     */
    public List<ScimAttributeDefinition> attributes(String uri) {
        SchemaDefinition schema = schemas.get(lower(uri));
        return schema == null ? List.of() : List.copyOf(schema.attributes().values());
    }

    /**
     * Returns a top-level attribute of a schema.
     *
     * @param uri  the schema URI
     * @param name the attribute name, ignoring case
     * @return the definition
     */
    public Optional<ScimAttributeDefinition> attribute(String uri, String name) {
        SchemaDefinition schema = schemas.get(lower(uri));
        return schema == null ? Optional.empty() : Optional.ofNullable(schema.attributes().get(lower(name)));
    }

    /**
     * Tells whether a schema URI is the core schema of an object type: the schema of its
     * resource type, or of any resource type if the object type has none.
     *
     * @param objectType the object type
     * @param uri        the schema URI
     * @return {@code true} for a core schema
     */
    public boolean isCoreSchema(@Nullable String objectType, String uri) {
        Optional<ScimResourceType> type = resourceType(objectType);
        return type.isPresent()
                ? type.get().schema().equalsIgnoreCase(uri)
                : orderedResourceTypes.stream().anyMatch(t -> t.schema().equalsIgnoreCase(uri));
    }

    /**
     * Resolves a path of an object type: a name qualified with the core schema is reduced to the
     * simple name, and the attribute and sub-attribute names of known attributes get the case of
     * their definitions. The selector is kept as is.
     *
     * @param objectType the object type
     * @param path       the path
     * @return the resolved path
     */
    public AttributePath resolve(@Nullable String objectType, AttributePath path) {
        String attribute = path.attribute();
        Optional<String> uri = path.schemaUri();
        if (uri.isPresent() && isCoreSchema(objectType, uri.get())) {
            attribute = path.simpleName();
            uri = Optional.empty();
        }
        Optional<ScimAttributeDefinition> definition = definition(objectType, attribute);
        String sub = path.subAttribute();
        if (definition.isPresent()) {
            String name = definition.get().name();
            attribute = uri.isEmpty() ? name : schemas.get(lower(uri.get())).uri() + ":" + name;
            if (sub != null) {
                String given = sub;
                sub = definition.get().subAttribute(given).map(ScimAttributeDefinition::name).orElse(given);
            }
        }
        return new AttributePath(attribute, path.selector(), sub);
    }

    /**
     * Returns the definition of a top-level attribute. Unqualified names are looked up in the
     * core schema of the resource type; for object types without resource type in the core
     * schemas of all resource types.
     *
     * @param objectType the object type
     * @param attribute  the attribute name, optionally qualified with a schema URI
     * @return the definition
     */
    public Optional<ScimAttributeDefinition> definition(@Nullable String objectType, String attribute) {
        int colon = attribute.lastIndexOf(':');
        if (colon > 0) {
            return attribute(attribute.substring(0, colon), attribute.substring(colon + 1));
        }
        Optional<ScimResourceType> type = resourceType(objectType);
        if (type.isPresent()) {
            return attribute(type.get().schema(), attribute);
        }
        for (ScimResourceType t : orderedResourceTypes) {
            Optional<ScimAttributeDefinition> d = attribute(t.schema(), attribute);
            if (d.isPresent()) {
                return d;
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the definition of the value a resolved path addresses: the sub-attribute, or the
     * attribute itself.
     *
     * @param objectType the object type
     * @param path       the resolved path
     * @return the definition
     */
    public Optional<ScimAttributeDefinition> valueDefinition(@Nullable String objectType, AttributePath path) {
        Optional<ScimAttributeDefinition> top = definition(objectType, path.attribute());
        String sub = path.subAttribute();
        return sub == null ? top : top.flatMap(d -> d.subAttribute(sub));
    }

    /**
     * Tells whether the attribute of a resolved path is known: defined in a schema, or adjusted
     * by the configuration.
     *
     * @param objectType the object type
     * @param path       the resolved path
     * @return {@code true} if known
     */
    public boolean isKnown(@Nullable String objectType, AttributePath path) {
        String attributeKey = key(path.attribute(), null);
        if (attributeTypes.containsKey(attributeKey) || multiValued.contains(attributeKey)) {
            return true;
        }
        Optional<ScimAttributeDefinition> top = definition(objectType, path.attribute());
        String sub = path.subAttribute();
        return top.isPresent() && (sub == null || top.get().type() != Type.COMPLEX || top.get().subAttribute(sub).isPresent()
                || attributeTypes.containsKey(key(path.attribute(), sub)));
    }

    /**
     * Returns the data type of the value a resolved path addresses: the configured attribute
     * type, then the definition; unknown attributes are strings.
     *
     * @param objectType the object type
     * @param path       the resolved path
     * @return the type
     */
    public Type type(@Nullable String objectType, AttributePath path) {
        Type configured = attributeTypes.get(key(path.attribute(), path.subAttribute()));
        if (configured != null) {
            return configured;
        }
        return valueDefinition(objectType, path).map(ScimAttributeDefinition::type).orElse(Type.STRING);
    }

    /**
     * Tells whether an attribute holds several values: configured as multi-valued, defined as
     * multi-valued, or {@code schemas}.
     *
     * @param objectType the object type
     * @param attribute  the resolved attribute name
     * @return {@code true} if multi-valued
     */
    public boolean isMultiValued(@Nullable String objectType, String attribute) {
        if (multiValued.contains(key(attribute, null)) || attribute.equalsIgnoreCase("schemas")) {
            return true;
        }
        return definition(objectType, attribute).map(ScimAttributeDefinition::multiValued).orElse(false);
    }

    /**
     * Tells whether filter values of a resolved path are written unquoted: the configured list
     * of non-string attributes, if any; otherwise boolean, integer and decimal attributes.
     *
     * @param objectType the object type
     * @param path       the resolved path
     * @return {@code true} for booleans and numbers
     */
    public boolean isNonString(@Nullable String objectType, AttributePath path) {
        if (nonString != null) {
            return nonString.contains(key(path.attribute(), path.subAttribute()));
        }
        Type type = type(objectType, path);
        return type == Type.BOOLEAN || type == Type.INTEGER || type == Type.DECIMAL;
    }

    /**
     * Returns the connector description of a top-level attribute, with the adjustments of the
     * configuration: the configured type and multi-valued attributes. Attributes that are not
     * defined but have a configured type or are configured as multi-valued are described with
     * that type (by default {@code STRING}).
     *
     * @param objectType the object type
     * @param attribute  the resolved attribute name
     * @return the description; empty for unknown attributes
     */
    public Optional<AttributeInfo> attributeInfo(@Nullable String objectType, String attribute) {
        Optional<ScimAttributeDefinition> d = definition(objectType, attribute);
        if (d.isPresent()) {
            return Optional.of(info(attribute, d.get(), null));
        }
        String k = key(attribute, null);
        if (!attributeTypes.containsKey(k) && !multiValued.contains(k)) {
            return Optional.empty();
        }
        AttributeInfo info = AttributeInfo.of(attribute, attributeType(attributeTypes.getOrDefault(k, Type.STRING)));
        return Optional.of(multiValued.contains(k) ? info.asMultiValued() : info);
    }

    /**
     * Returns the object class of an object type, as reported by {@link #toSchema()}.
     *
     * @param objectType the object type
     * @return the object class
     */
    public Schema.ObjectClassInfo objectClass(@Nullable String objectType) {
        String name = objectType == null ? "User" : objectType;
        Map<String, AttributeInfo> infos = new LinkedHashMap<>();
        infos.put("externalid", AttributeInfo.of("externalId", AttributeType.STRING));
        Optional<ScimResourceType> type = resourceType(name);
        if (type.isPresent()) {
            for (ScimAttributeDefinition d : attributes(type.get().schema())) {
                infos.putIfAbsent(lower(d.name()), info(d.name(), d, null));
            }
            for (ScimResourceType.Extension e : type.get().extensions()) {
                String uri = schemas.containsKey(lower(e.schema())) ? schemas.get(lower(e.schema())).uri() : e.schema();
                for (ScimAttributeDefinition d : attributes(uri)) {
                    String qualified = uri + ":" + d.name();
                    infos.putIfAbsent(lower(qualified), info(qualified, d, null));
                }
            }
        }
        infos.putIfAbsent("meta", META);
        return new Schema.ObjectClassInfo(name, List.copyOf(infos.values()));
    }

    /**
     * Returns the model as connector schema, with one object class per object type. Attributes
     * have the structure of their definitions: complex attributes with their sub-attributes,
     * canonical values and {@code caseExact}; extension attributes are qualified with the
     * extension URI; {@code meta} is a read-only complex attribute. SCIM types map to
     * {@code STRING} ({@code string}, {@code reference}), {@code BOOLEAN}, {@code DECIMAL},
     * {@code LONG} ({@code integer}), {@code DATE_TIME}, {@code BINARY} and {@code COMPLEX};
     * {@code password} is a {@code SECRET}.
     *
     * @return the schema
     */
    public Schema toSchema() {
        List<Schema.ObjectClassInfo> classes = new ArrayList<>();
        for (String objectType : objectTypes()) {
            classes.add(objectClass(objectType));
        }
        return new Schema(classes);
    }

    private AttributeInfo info(String name, ScimAttributeDefinition d, @Nullable ScimAttributeDefinition parent) {
        Mutability mutability = d.mutability();
        if (parent != null && parent.mutability() == Mutability.READ_ONLY) {
            mutability = Mutability.READ_ONLY;
        } else if (parent != null && parent.mutability() == Mutability.IMMUTABLE
                && mutability == Mutability.READ_WRITE) {
            mutability = Mutability.IMMUTABLE;
        }
        String k = parent == null ? key(name, null) : null;
        Type configured = attributeTypes.get(k != null ? k : "");
        Type scimType = configured != null ? configured : d.type();
        boolean password = parent == null && d.name().equalsIgnoreCase("password") && scimType == Type.STRING;
        AttributeType type = password ? AttributeType.SECRET : attributeType(scimType);
        boolean multi = parent == null ? d.multiValued() || multiValued.contains(k) : d.multiValued();
        boolean readable = mutability != Mutability.WRITE_ONLY && d.returned() != Returned.NEVER;
        List<AttributeInfo> subs = new ArrayList<>();
        if (type == AttributeType.COMPLEX) {
            for (ScimAttributeDefinition sub : d.subAttributes()) {
                subs.add(subInfo(name, sub, d));
            }
        }
        return new AttributeInfo(parent == null ? name : d.name(), type, multi, d.required(),
                mutability != Mutability.READ_ONLY,
                mutability == Mutability.READ_WRITE || mutability == Mutability.WRITE_ONLY, readable,
                subs, d.canonicalValues(), d.caseExact());
    }

    private AttributeInfo subInfo(String parentName, ScimAttributeDefinition sub, ScimAttributeDefinition parent) {
        AttributeInfo info = info(sub.name(), sub, parent);
        Type configured = attributeTypes.get(key(parentName, sub.name()));
        if (configured == null || configured == Type.COMPLEX) {
            return info;
        }
        return new AttributeInfo(info.name(), attributeType(configured), info.multiValued(), info.required(),
                info.creatable(), info.updatable(), info.readable(), List.of(), info.canonicalValues(),
                info.caseExact());
    }

    private static AttributeType attributeType(Type type) {
        return switch (type) {
            case STRING, REFERENCE -> AttributeType.STRING;
            case BOOLEAN -> AttributeType.BOOLEAN;
            case DECIMAL -> AttributeType.DECIMAL;
            case INTEGER -> AttributeType.LONG;
            case DATE_TIME -> AttributeType.DATE_TIME;
            case BINARY -> AttributeType.BINARY;
            case COMPLEX -> AttributeType.COMPLEX;
        };
    }

    private static String stripSlash(String path) {
        String p = path.strip();
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        return p;
    }

    /** Builds a {@link ScimSchemaModel}; later definitions override earlier ones. */
    public static final class Builder {

        private final Map<String, SchemaDefinition> schemas = new LinkedHashMap<>();
        private final Map<String, ScimResourceType> resourceTypes = new LinkedHashMap<>();
        private final Map<String, Endpoint> endpoints = new LinkedHashMap<>();
        private final List<String> multiValued = new ArrayList<>();
        private final Map<String, Type> attributeTypes = new LinkedHashMap<>();
        private @Nullable List<String> nonString;

        private Builder() {
        }

        /**
         * Adds RFC 7643 definitions: {@code Schema} (section 7) and {@code ResourceType}
         * (section 6) resources, a ListResponse of them as returned by {@code /Schemas} and
         * {@code /ResourceTypes}, or a JSON array of any of these.
         *
         * @param document the definitions
         * @return this builder
         * @throws IllegalArgumentException if the document is invalid
         */
        public Builder definitions(JsonNode document) {
            if (document.isArray()) {
                for (JsonNode element : document.values()) {
                    definitions(element);
                }
                return this;
            }
            if (!document.isObject()) {
                throw new IllegalArgumentException("SCIM definitions must be a JSON object or array");
            }
            if (document.has("Resources")) {
                JsonNode resources = document.get("Resources");
                if (!resources.isArray()) {
                    throw new IllegalArgumentException("'Resources' of SCIM definitions is not an array");
                }
                for (JsonNode resource : resources.values()) {
                    resource(resource);
                }
                return this;
            }
            resource(document);
            return this;
        }

        private void resource(JsonNode resource) {
            if (!resource.isObject()) {
                throw new IllegalArgumentException("SCIM definition is not an object");
            }
            Set<String> types = new LinkedHashSet<>();
            resource.path("schemas").values().forEach(s -> types.add(s.asString("")));
            if (types.contains(SCHEMA_RESOURCE) || !types.contains(RESOURCE_TYPE_RESOURCE) && resource.has("attributes")) {
                String id = resource.path("id").asString("");
                if (!validSchemaUri(id)) {
                    throw new IllegalArgumentException("SCIM schema has no valid id: '" + id + "'");
                }
                JsonNode attributes = resource.path("attributes");
                if (!attributes.isArray()) {
                    throw new IllegalArgumentException("schema '" + id + "': 'attributes' is not an array");
                }
                List<ScimAttributeDefinition> definitions = new ArrayList<>();
                for (JsonNode a : attributes.values()) {
                    try {
                        definitions.add(ScimAttributeDefinition.parse(a));
                    } catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException("schema '" + id + "': " + e.getMessage(), e);
                    }
                }
                schema(id, definitions);
            } else if (types.contains(RESOURCE_TYPE_RESOURCE) || resource.has("endpoint")) {
                resourceType(ScimResourceType.parse(resource));
            } else {
                throw new IllegalArgumentException("SCIM definition is neither a Schema nor a ResourceType resource");
            }
        }

        /**
         * Adds attribute definitions to a schema. A definition replaces the attribute of the same
         * name; other attributes are kept.
         *
         * @param uri        the schema URI
         * @param attributes the attribute definitions
         * @return this builder
         * @throws IllegalArgumentException if the URI is invalid
         */
        public Builder schema(String uri, Collection<ScimAttributeDefinition> attributes) {
            if (!validSchemaUri(uri)) {
                throw new IllegalArgumentException("invalid SCIM schema URI '" + uri + "'");
            }
            SchemaDefinition schema = schemas.computeIfAbsent(lower(uri),
                    k -> new SchemaDefinition(uri, new LinkedHashMap<>()));
            attributes.forEach(a -> schema.attributes().put(lower(a.name()), a));
            return this;
        }

        /**
         * Adds a resource type, replacing the resource type of the same name.
         *
         * @param type the resource type
         * @return this builder
         */
        public Builder resourceType(ScimResourceType type) {
            resourceTypes.remove(lower(type.name()));
            resourceTypes.put(lower(type.name()), type);
            return this;
        }

        /**
         * Sets the endpoint of an object type.
         *
         * @param objectType the object type
         * @param path       the path relative to the base URL
         * @return this builder
         * @throws IllegalArgumentException if a value is empty
         */
        public Builder endpoint(String objectType, String path) {
            if (objectType.isBlank() || path.isBlank()) {
                throw new IllegalArgumentException("object type and endpoint must not be empty");
            }
            endpoints.put(lower(objectType.strip()), new Endpoint(objectType.strip(), path.strip()));
            return this;
        }

        /**
         * Declares an attribute as multi-valued, in addition to the definitions.
         *
         * @param name the attribute name
         * @return this builder
         */
        public Builder multiValued(String name) {
            multiValued.add(name);
            return this;
        }

        /**
         * Overrides the data type of an attribute.
         *
         * @param name the attribute name
         * @param type the type
         * @return this builder
         */
        public Builder attributeType(String name, Type type) {
            attributeTypes.put(name, type);
            return this;
        }

        /**
         * Sets the attributes whose filter values are written unquoted, instead of deriving them
         * from the attribute types.
         *
         * @param names the attribute names
         * @return this builder
         */
        public Builder nonStringAttributes(Collection<String> names) {
            nonString = new ArrayList<>(names);
            return this;
        }

        /**
         * Builds the model.
         *
         * @return the model
         * @throws IllegalArgumentException if an adjusted attribute name is invalid
         */
        public ScimSchemaModel build() {
            return new ScimSchemaModel(this);
        }
    }

    private static final class BuiltIn {
        static final ScimSchemaModel MODEL = load();

        private static ScimSchemaModel load() {
            try (InputStream in = ScimSchemaModel.class.getResourceAsStream("core-schemas.json")) {
                if (in == null) {
                    throw new IllegalStateException("core-schemas.json is missing");
                }
                return builder().definitions(Json.mapper().readTree(in)).build();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (JacksonException e) {
                throw new IllegalStateException("invalid core-schemas.json", e);
            }
        }
    }
}
