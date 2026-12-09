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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * The definition of a SCIM attribute (RFC 7643, section 7).
 *
 * @param name            the attribute name
 * @param type            the data type
 * @param multiValued     whether the attribute holds several values
 * @param required        whether the attribute is required
 * @param caseExact       whether string values are compared case-sensitively
 * @param mutability      the mutability
 * @param returned        when the attribute is returned
 * @param canonicalValues the canonical values, e.g. {@code work} and {@code home} of {@code emails.type}
 * @param subAttributes   the sub-attributes of a complex attribute
 */
public record ScimAttributeDefinition(String name, Type type, boolean multiValued, boolean required,
                                      boolean caseExact, Mutability mutability, Returned returned,
                                      List<String> canonicalValues, List<ScimAttributeDefinition> subAttributes) {

    private static final Pattern NAME = Pattern.compile("\\$ref|[A-Za-z][A-Za-z0-9_-]*");

    /** The SCIM data types. */
    public enum Type {
        /** A string. */
        STRING("string"),
        /** A boolean. */
        BOOLEAN("boolean"),
        /** A real number. */
        DECIMAL("decimal"),
        /** An integer. */
        INTEGER("integer"),
        /** An xsd:dateTime string. */
        DATE_TIME("dateTime"),
        /** Base64 encoded binary data. */
        BINARY("binary"),
        /** A URI reference. */
        REFERENCE("reference"),
        /** A complex value with sub-attributes. */
        COMPLEX("complex");

        private final String scimName;

        Type(String scimName) {
            this.scimName = scimName;
        }

        /** {@return the name used in SCIM schema documents} */
        public String scimName() {
            return scimName;
        }

        /**
         * Returns the type with a SCIM name, ignoring case.
         *
         * @param name the SCIM name, e.g. {@code dateTime}
         * @return the type
         * @throws IllegalArgumentException if the name is unknown
         */
        public static Type of(String name) {
            for (Type t : values()) {
                if (t.scimName.equalsIgnoreCase(name)) {
                    return t;
                }
            }
            throw new IllegalArgumentException("unknown SCIM attribute type '" + name + "'");
        }
    }

    /** The mutability of an attribute. */
    public enum Mutability {
        /** The attribute cannot be modified. */
        READ_ONLY("readOnly"),
        /** The attribute can be modified. */
        READ_WRITE("readWrite"),
        /** The attribute can only be set on creation. */
        IMMUTABLE("immutable"),
        /** The attribute can be written but is never returned. */
        WRITE_ONLY("writeOnly");

        private final String scimName;

        Mutability(String scimName) {
            this.scimName = scimName;
        }

        /** {@return the name used in SCIM schema documents} */
        public String scimName() {
            return scimName;
        }

        static Mutability of(String name) {
            for (Mutability m : values()) {
                if (m.scimName.equalsIgnoreCase(name)) {
                    return m;
                }
            }
            throw new IllegalArgumentException("unknown SCIM mutability '" + name + "'");
        }
    }

    /** When an attribute is returned. */
    public enum Returned {
        /** Always returned. */
        ALWAYS,
        /** Never returned. */
        NEVER,
        /** Returned unless excluded. */
        DEFAULT,
        /** Returned only when requested. */
        REQUEST;

        static Returned of(String name) {
            for (Returned r : values()) {
                if (r.name().equalsIgnoreCase(name)) {
                    return r;
                }
            }
            throw new IllegalArgumentException("unknown SCIM returned value '" + name + "'");
        }
    }

    /**
     * Creates a definition.
     *
     * @param name            the attribute name
     * @param type            the data type
     * @param multiValued     whether the attribute holds several values
     * @param required        whether the attribute is required
     * @param caseExact       whether string values are compared case-sensitively
     * @param mutability      the mutability
     * @param returned        when the attribute is returned
     * @param canonicalValues the canonical values
     * @param subAttributes   the sub-attributes of a complex attribute
     * @throws IllegalArgumentException if the name is not a valid attribute name
     */
    public ScimAttributeDefinition {
        Objects.requireNonNull(name, "name");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid SCIM attribute name '" + name + "'");
        }
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(mutability, "mutability");
        Objects.requireNonNull(returned, "returned");
        canonicalValues = canonicalValues == null ? List.of() : List.copyOf(canonicalValues);
        subAttributes = subAttributes == null ? List.of() : List.copyOf(subAttributes);
    }

    /**
     * Creates a single-valued, optional, read-write definition.
     *
     * @param name the attribute name
     * @param type the data type
     * @return the definition
     */
    public static ScimAttributeDefinition of(String name, Type type) {
        return new ScimAttributeDefinition(name, type, false, false, false, Mutability.READ_WRITE, Returned.DEFAULT,
                List.of(), List.of());
    }

    /**
     * Returns a sub-attribute, ignoring case.
     *
     * @param subName the sub-attribute name
     * @return the sub-attribute
     */
    public Optional<ScimAttributeDefinition> subAttribute(String subName) {
        return subAttributes.stream().filter(s -> s.name.equalsIgnoreCase(subName)).findFirst();
    }

    /**
     * Returns a copy with another type.
     *
     * @param newType the type
     * @return the definition
     */
    public ScimAttributeDefinition withType(Type newType) {
        return new ScimAttributeDefinition(name, newType, multiValued, required, caseExact, mutability, returned,
                canonicalValues, subAttributes);
    }

    /**
     * Returns a copy with another multi-valued flag.
     *
     * @param newMultiValued whether the attribute holds several values
     * @return the definition
     */
    public ScimAttributeDefinition withMultiValued(boolean newMultiValued) {
        return new ScimAttributeDefinition(name, type, newMultiValued, required, caseExact, mutability, returned,
                canonicalValues, subAttributes);
    }

    /**
     * Parses an attribute of a SCIM {@code Schema} resource. Missing fields get the defaults of
     * RFC 7643, section 2.2.
     *
     * @param node the attribute
     * @return the definition
     * @throws IllegalArgumentException if the attribute is invalid
     */
    static ScimAttributeDefinition parse(JsonNode node) {
        if (!node.isObject()) {
            throw new IllegalArgumentException("SCIM attribute definition is not an object");
        }
        String name = text(node, "name");
        if (name == null) {
            throw new IllegalArgumentException("SCIM attribute definition without name");
        }
        try {
            String type = text(node, "type");
            List<ScimAttributeDefinition> subs = new ArrayList<>();
            for (JsonNode sub : node.path("subAttributes").values()) {
                subs.add(parse(sub));
            }
            List<String> canonical = new ArrayList<>();
            for (JsonNode v : node.path("canonicalValues").values()) {
                if (v.isString()) {
                    canonical.add(v.asString());
                }
            }
            String mutability = text(node, "mutability");
            String returned = text(node, "returned");
            Type t = type == null ? (subs.isEmpty() ? Type.STRING : Type.COMPLEX) : Type.of(type);
            return new ScimAttributeDefinition(name, t, node.path("multiValued").asBoolean(false),
                    node.path("required").asBoolean(false), node.path("caseExact").asBoolean(false),
                    mutability == null ? Mutability.READ_WRITE : Mutability.of(mutability),
                    returned == null ? Returned.DEFAULT : Returned.of(returned), canonical, subs);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("attribute '" + name + "': " + e.getMessage(), e);
        }
    }

    private static @Nullable String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        if (!v.isString() || v.asString().isBlank()) {
            throw new IllegalArgumentException("'" + field + "' is not a string");
        }
        return v.asString().strip();
    }

    @Override
    public String toString() {
        return name + "(" + type.scimName + (multiValued ? ", multiValued" : "") + ", "
                + mutability.scimName + ", returned=" + returned.name().toLowerCase(Locale.ROOT) + ")";
    }
}
