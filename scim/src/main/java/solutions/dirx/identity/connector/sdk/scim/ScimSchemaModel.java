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
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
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
 *     types, the attributes written unquoted in filters and attribute aliases</li>
 * <li>value hints of attribute names ({@code {b}}, {@code {n}}, {@code {s}}, see
 *     {@link ScimPath})</li>
 * </ol>
 *
 * <p>Attribute names are resolved per object type ({@link #resolve}): the object type selects a
 * resource type, by its endpoint if one is configured, otherwise by name. Unqualified names refer
 * to the core schema of the resource type; names qualified with the core schema URI are reduced
 * to unqualified names.
 *
 * <p>An attribute alias ({@link Builder#alias}) is a simple name that stands for another name,
 * e.g. {@code department} for {@code urn:…:enterprise:2.0:User:department}. Aliases apply to all
 * names the model resolves, also with a type, sub-attribute or hint ({@code department{s}}), and
 * to the names under which values are read ({@link #readName}).
 */
public final class ScimSchemaModel {

    /** The schema URI of SCIM {@code Schema} resources. */
    public static final String SCHEMA_RESOURCE = "urn:ietf:params:scim:schemas:core:2.0:Schema";
    /** The schema URI of SCIM {@code ResourceType} resources. */
    public static final String RESOURCE_TYPE_RESOURCE = "urn:ietf:params:scim:schemas:core:2.0:ResourceType";

    private static final List<String> META = List.of("meta.resourceType", "meta.created", "meta.lastModified",
            "meta.location", "meta.version");

    private final Map<String, SchemaDefinition> schemas;
    private final Map<String, ScimResourceType> resourceTypes;
    private final Map<String, Endpoint> endpoints;
    private final Set<String> multiValued;
    private final Map<String, Type> attributeTypes;
    private final @Nullable Set<String> nonString;
    private final List<ScimResourceType> orderedResourceTypes;
    private final List<Endpoint> orderedEndpoints;
    private final Map<String, Alias> aliases;

    private record Alias(String name, String definition, ScimPath target) {
    }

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
        Predicate<String> known = uri -> b.schemas.containsKey(lower(uri));
        Map<String, Alias> al = new LinkedHashMap<>();
        b.aliases.forEach((name, target) -> {
            try {
                al.put(lower(name), new Alias(name, target, ScimPath.parse(target, known)));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("attribute alias '" + name + "': " + e.getMessage(), e);
            }
        });
        this.aliases = java.util.Collections.unmodifiableMap(al);
        Set<String> mv = new LinkedHashSet<>();
        for (String name : b.multiValued) {
            mv.add(normalize(name, known, core, al));
        }
        this.multiValued = Set.copyOf(mv);
        Map<String, Type> types = new LinkedHashMap<>();
        b.attributeTypes.forEach((name, type) -> types.put(normalize(name, known, core, al), type));
        this.attributeTypes = Map.copyOf(types);
        if (b.nonString == null) {
            this.nonString = null;
        } else {
            Set<String> ns = new LinkedHashSet<>();
            for (String name : b.nonString) {
                ns.add(normalize(name, known, core, al));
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

    private static String normalize(String name, Predicate<String> known, Set<String> coreSchemas,
                                    Map<String, Alias> aliases) {
        ScimPath path = alias(ScimPath.parse(name.strip(), known), aliases);
        if (path.schema() != null && coreSchemas.contains(lower(path.schema()))) {
            path = path.withSchema(null);
        }
        return key(path);
    }

    /** Replaces an alias by its target, keeping the type, sub-attribute and hint of the name. */
    private static ScimPath alias(ScimPath path, Map<String, Alias> aliases) {
        Alias alias = path.schema() == null ? aliases.get(lower(path.attribute())) : null;
        if (alias == null) {
            return path;
        }
        ScimPath t = alias.target();
        if (path.type() != null && t.type() != null || path.subAttribute() != null && t.subAttribute() != null) {
            throw new IllegalArgumentException("invalid SCIM attribute name '" + path.canonicalName()
                    + "': alias '" + alias.name() + "' stands for '" + t.canonicalName() + "'");
        }
        return ScimPath.of(t.schema(), t.attribute(), path.type() != null ? path.type() : t.type(),
                path.subAttribute() != null ? path.subAttribute() : t.subAttribute())
                .withHint(path.hint() != null ? path.hint() : t.hint());
    }

    private static String key(ScimPath path) {
        return lower(path.canonicalName());
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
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
        aliases.values().forEach(a -> b.aliases.put(a.name(), a.definition()));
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
     * Parses an attribute name of an object type (see {@link ScimPath}). Names qualified with the
     * core schema of the resource type are reduced to unqualified names.
     *
     * @param objectType the object type
     * @param name       the attribute name
     * @return the path
     * @throws IllegalArgumentException if the name is invalid
     */
    public ScimPath resolve(@Nullable String objectType, String name) {
        return reduce(objectType, alias(ScimPath.parse(name, this::isKnownSchema), aliases));
    }

    private ScimPath reduce(@Nullable String objectType, ScimPath path) {
        String schema = path.schema();
        if (schema != null) {
            Optional<ScimResourceType> type = resourceType(objectType);
            boolean core = type.isPresent()
                    ? type.get().schema().equalsIgnoreCase(schema)
                    : orderedResourceTypes.stream().anyMatch(t -> t.schema().equalsIgnoreCase(schema));
            if (core) {
                return path.withSchema(null);
            }
        }
        return path;
    }

    /**
     * Returns the name under which a value read from a resource is returned: the name built
     * from the alias whose target matches, otherwise the name itself. For example, with the
     * alias {@code workMail=emails@work}, {@code emails@work.primary} is returned as
     * {@code workMail.primary}.
     *
     * @param objectType the object type
     * @param name       the canonical name of the value (see {@link ScimPath#canonicalName()})
     * @return the name
     */
    public String readName(@Nullable String objectType, String name) {
        if (aliases.isEmpty()) {
            return name;
        }
        ScimPath read;
        try {
            read = reduce(objectType, ScimPath.parse(name, this::isKnownSchema));
        } catch (IllegalArgumentException e) {
            return name;
        }
        for (Alias alias : aliases.values()) {
            ScimPath t = reduce(objectType, alias.target());
            if (equal(t.schema(), read.schema()) && t.attribute().equalsIgnoreCase(read.attribute())
                    && (t.type() == null || equal(t.type(), read.type()))
                    && (t.subAttribute() == null || equal(t.subAttribute(), read.subAttribute()))) {
                return alias.name() + (t.type() == null && read.type() != null ? "@" + read.type() : "")
                        + (t.subAttribute() == null && read.subAttribute() != null ? "." + read.subAttribute() : "");
            }
        }
        return name;
    }

    private static boolean equal(@Nullable String a, @Nullable String b) {
        return a == null ? b == null : a.equalsIgnoreCase(b);
    }

    /**
     * Returns the definition of the top-level attribute of a path. Unqualified attributes are
     * looked up in the core schema of the resource type; for object types without resource type
     * in the core schemas of all resource types.
     *
     * @param objectType the object type
     * @param path       the path
     * @return the definition
     */
    public Optional<ScimAttributeDefinition> definition(@Nullable String objectType, ScimPath path) {
        if (path.schema() != null) {
            return attribute(path.schema(), path.attribute());
        }
        Optional<ScimResourceType> type = resourceType(objectType);
        if (type.isPresent()) {
            return attribute(type.get().schema(), path.attribute());
        }
        for (ScimResourceType t : orderedResourceTypes) {
            Optional<ScimAttributeDefinition> d = attribute(t.schema(), path.attribute());
            if (d.isPresent()) {
                return d;
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the definition of the value a path addresses: the sub-attribute, the {@code value}
     * sub-attribute of a typed path, or the attribute itself.
     *
     * @param objectType the object type
     * @param path       the path
     * @return the definition
     */
    public Optional<ScimAttributeDefinition> valueDefinition(@Nullable String objectType, ScimPath path) {
        Optional<ScimAttributeDefinition> top = definition(objectType, path);
        String sub = path.valueSubAttribute();
        return sub == null ? top : top.flatMap(d -> d.subAttribute(sub));
    }

    /**
     * Tells whether the attribute of a path is known: defined in a schema, or adjusted by the
     * configuration.
     *
     * @param objectType the object type
     * @param path       the path
     * @return {@code true} if known
     */
    public boolean isKnown(@Nullable String objectType, ScimPath path) {
        return valueDefinition(objectType, path).isPresent() || attributeTypes.containsKey(key(path))
                || multiValued.contains(key(path));
    }

    /**
     * Returns the data type of the value a path addresses. A value hint of the name takes
     * precedence ({@code {b}} boolean, {@code {n}} decimal, {@code {s}} string), then the
     * configured attribute type, then the definition; unknown attributes are strings.
     *
     * @param objectType the object type
     * @param path       the path
     * @return the type
     */
    public Type type(@Nullable String objectType, ScimPath path) {
        ScimPath.Hint hint = path.hint();
        if (hint != null) {
            return switch (hint) {
                case BOOLEAN -> Type.BOOLEAN;
                case NUMBER -> Type.DECIMAL;
                case STRING -> Type.STRING;
            };
        }
        Type configured = attributeTypes.get(key(path));
        if (configured != null) {
            return configured;
        }
        return valueDefinition(objectType, path).map(ScimAttributeDefinition::type).orElse(Type.STRING);
    }

    /**
     * Tells whether the attribute a path addresses holds several values. Typed paths address a
     * single element and are single-valued.
     *
     * @param objectType the object type
     * @param path       the path
     * @return {@code true} if multi-valued
     */
    public boolean isMultiValued(@Nullable String objectType, ScimPath path) {
        if (multiValued.contains(key(path)) || path.schema() == null && path.subAttribute() == null
                && path.attribute().equalsIgnoreCase("schemas")) {
            return true;
        }
        if (path.isTyped()) {
            return false;
        }
        return valueDefinition(objectType, path).map(ScimAttributeDefinition::multiValued).orElse(false);
    }

    /**
     * Tells whether filter values of a path are written unquoted. A value hint takes
     * precedence; then the configured list of non-string attributes, if any; otherwise boolean,
     * integer and decimal attributes are non-string.
     *
     * @param objectType the object type
     * @param path       the path
     * @return {@code true} for booleans and numbers
     */
    public boolean isNonString(@Nullable String objectType, ScimPath path) {
        if (path.hint() != null) {
            return path.hint() != ScimPath.Hint.STRING;
        }
        if (nonString != null) {
            return nonString.contains(key(path));
        }
        Type type = type(objectType, path);
        return type == Type.BOOLEAN || type == Type.INTEGER || type == Type.DECIMAL;
    }

    /**
     * Returns the model as connector schema, with one object class per object type and the
     * attributes under their mapping names (see {@link ScimPath}): simple attributes by name,
     * complex attributes by their sub-attributes ({@code name.givenName}), multi-valued complex
     * attributes as a whole ({@code emails}), by sub-attribute ({@code emails.value}) and by the
     * canonical values of their {@code type} ({@code emails@work}, {@code addresses@work.locality}).
     * Extension attributes are qualified with the extension URI.
     *
     * @return the schema
     */
    public Schema toSchema() {
        List<Schema.ObjectClassInfo> classes = new ArrayList<>();
        for (String objectType : objectTypes()) {
            Map<String, AttributeInfo> infos = new LinkedHashMap<>();
            infos.put("externalid", AttributeInfo.of("externalId", AttributeType.STRING));
            Optional<ScimResourceType> type = resourceType(objectType);
            if (type.isPresent()) {
                attributes(type.get().schema())
                        .forEach(d -> describe(objectType, null, d, infos));
                for (ScimResourceType.Extension e : type.get().extensions()) {
                    attributes(e.schema()).forEach(d -> describe(objectType, e.schema(), d, infos));
                }
            }
            META.forEach(m -> infos.putIfAbsent(lower(m), AttributeInfo.of(m, AttributeType.STRING).asReadOnly()));
            classes.add(new Schema.ObjectClassInfo(objectType, List.copyOf(infos.values())));
        }
        return new Schema(classes);
    }

    private void describe(String objectType, @Nullable String schema, ScimAttributeDefinition d,
                          Map<String, AttributeInfo> infos) {
        if (d.type() != Type.COMPLEX) {
            add(objectType, ScimPath.of(schema, d.name(), null, null), d, null, infos);
            return;
        }
        if (d.multiValued()) {
            add(objectType, ScimPath.of(schema, d.name(), null, null), d, null, infos);
        }
        for (ScimAttributeDefinition sub : d.subAttributes()) {
            add(objectType, ScimPath.of(schema, d.name(), null, sub.name()), sub, d, infos);
        }
        if (!d.multiValued()) {
            return;
        }
        List<String> types = d.subAttribute("type").map(ScimAttributeDefinition::canonicalValues).orElse(List.of());
        for (String t : types) {
            ScimPath typed;
            try {
                typed = ScimPath.of(schema, d.name(), t, null);
            } catch (IllegalArgumentException e) {
                continue;
            }
            for (ScimAttributeDefinition sub : d.subAttributes()) {
                String subName = sub.name();
                if (subName.equalsIgnoreCase("type")) {
                    continue;
                }
                ScimPath path = subName.equalsIgnoreCase("value") ? typed : ScimPath.of(schema, d.name(), t, subName);
                add(objectType, path, sub, d, infos);
            }
        }
    }

    private void add(String objectType, ScimPath path, ScimAttributeDefinition d,
                     @Nullable ScimAttributeDefinition parent, Map<String, AttributeInfo> infos) {
        Mutability mutability = d.mutability();
        if (parent != null && parent.mutability() == Mutability.READ_ONLY) {
            mutability = Mutability.READ_ONLY;
        } else if (parent != null && parent.mutability() == Mutability.IMMUTABLE
                && mutability == Mutability.READ_WRITE) {
            mutability = Mutability.IMMUTABLE;
        }
        boolean password = parent == null && d.name().equalsIgnoreCase("password");
        AttributeType type = password ? AttributeType.SECRET : switch (type(objectType, path)) {
            case BOOLEAN -> AttributeType.BOOLEAN;
            case INTEGER -> AttributeType.LONG;
            case BINARY -> AttributeType.BINARY;
            default -> AttributeType.STRING;
        };
        boolean multi = path.isTyped() ? false
                : parent != null ? parent.multiValued() || d.multiValued() : isMultiValued(objectType, path);
        boolean required = d.required() && (parent == null || parent.required());
        boolean readable = mutability != Mutability.WRITE_ONLY && d.returned() != Returned.NEVER;
        infos.putIfAbsent(key(path), new AttributeInfo(path.canonicalName(), type, multi, required,
                mutability != Mutability.READ_ONLY,
                mutability == Mutability.READ_WRITE || mutability == Mutability.WRITE_ONLY, readable));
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
        private final Map<String, String> aliases = new LinkedHashMap<>();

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
                if (!ScimPath.validSchemaUri(id)) {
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
            if (!ScimPath.validSchemaUri(uri)) {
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
         * Declares an attribute alias: a simple name that stands for another attribute name,
         * e.g. {@code department} for
         * {@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department}.
         *
         * @param alias  the alias, a simple attribute name
         * @param target the attribute name the alias stands for (see {@link ScimPath})
         * @return this builder
         * @throws IllegalArgumentException if the alias is no simple attribute name
         */
        public Builder alias(String alias, String target) {
            String name = alias.strip();
            ScimPath path = ScimPath.parse(name);
            if (path.schema() != null || path.type() != null || path.subAttribute() != null || path.hint() != null) {
                throw new IllegalArgumentException("attribute alias '" + name + "' is no simple attribute name");
            }
            aliases.remove(name);
            aliases.keySet().removeIf(k -> k.equalsIgnoreCase(name));
            aliases.put(name, target.strip());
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
