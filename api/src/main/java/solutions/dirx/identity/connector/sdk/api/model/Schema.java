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

package solutions.dirx.identity.connector.sdk.api.model;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The schema of a target system, as reported by schema discovery.
 *
 * @param objectClasses the supported object types
 */
public record Schema(List<ObjectClassInfo> objectClasses) {

    /** Copies the components. */
    public Schema(@Nullable List<ObjectClassInfo> objectClasses) {
        this.objectClasses = objectClasses == null ? List.of() : List.copyOf(objectClasses);
    }

    /**
     * Creates a schema.
     *
     * @param objectClasses the supported object types
     * @return the schema
     */
    public static Schema of(ObjectClassInfo... objectClasses) {
        return new Schema(List.of(objectClasses));
    }

    /**
     * Looks up an object type, ignoring case.
     *
     * @param name the object type name
     * @return the object type, or empty
     */
    public Optional<ObjectClassInfo> objectClass(String name) {
        return objectClasses.stream().filter(o -> o.name().equalsIgnoreCase(name)).findFirst();
    }

    /**
     * Describes one object type.
     *
     * @param name       the object type name, for example {@code "user"}
     * @param attributes the attributes of the type
     */
    public record ObjectClassInfo(String name, List<AttributeInfo> attributes) {

        /** Validates and copies the components. */
        public ObjectClassInfo(String name, @Nullable List<AttributeInfo> attributes) {
            Objects.requireNonNull(name, "name");
            this.name = name;
            this.attributes = attributes == null ? List.of() : List.copyOf(attributes);
        }

        /**
         * Creates an object type description.
         *
         * @param name       the object type name
         * @param attributes the attributes
         * @return the description
         */
        public static ObjectClassInfo of(String name, AttributeInfo... attributes) {
            return new ObjectClassInfo(name, List.of(attributes));
        }

        /**
         * Looks up an attribute, ignoring case.
         *
         * @param attributeName the attribute name
         * @return the attribute, or empty
         */
        public Optional<AttributeInfo> attribute(String attributeName) {
            return attributes.stream().filter(a -> a.name().equalsIgnoreCase(attributeName)).findFirst();
        }
    }

    /** The value type of an attribute. */
    public enum AttributeType {
        /** {@link String} values. */
        STRING,
        /** {@code byte[]} values. */
        BINARY,
        /** {@link Boolean} values. */
        BOOLEAN,
        /** {@link Integer} values. */
        INTEGER,
        /** {@link Long} values. */
        LONG,
        /** {@link SecretValue} values, for example passwords. */
        SECRET,
        /** {@link java.math.BigDecimal} values. */
        DECIMAL,
        /** {@link java.time.Instant} values (RFC 7643 {@code dateTime}). */
        DATE_TIME,
        /** {@link ComplexValue} values with the sub-attributes of {@link AttributeInfo#subAttributes()}. */
        COMPLEX
    }

    /**
     * Describes one attribute of an object type, or one sub-attribute of a complex attribute. The
     * characteristics have the meaning of RFC 7643 section 7. Mutability maps as follows:
     * {@code readOnly} is neither creatable nor updatable, {@code immutable} is creatable but not
     * updatable, {@code readWrite} is both, {@code writeOnly} is not readable.
     *
     * @param name            the attribute name; fully qualified for schema extensions
     * @param type            the value type
     * @param multiValued     whether more than one value is allowed
     * @param required        whether a value is required
     * @param creatable       whether the attribute can be set on create
     * @param updatable       whether the attribute can be modified
     * @param readable        whether the attribute is returned by searches
     * @param subAttributes   the sub-attributes of a {@link AttributeType#COMPLEX} attribute
     * @param canonicalValues the canonical values, for example {@code work} and {@code home} for
     *                        {@code emails.type}
     * @param caseExact       whether string values are compared case-sensitively
     */
    public record AttributeInfo(String name, AttributeType type, boolean multiValued, boolean required,
                                boolean creatable, boolean updatable, boolean readable,
                                List<AttributeInfo> subAttributes, List<String> canonicalValues,
                                boolean caseExact) {

        /** Validates and copies the components. */
        public AttributeInfo(String name, @Nullable AttributeType type, boolean multiValued, boolean required,
                             boolean creatable, boolean updatable, boolean readable,
                             @Nullable List<AttributeInfo> subAttributes, @Nullable List<String> canonicalValues,
                             boolean caseExact) {
            Objects.requireNonNull(name, "name");
            this.name = name;
            this.type = type == null ? AttributeType.STRING : type;
            this.multiValued = multiValued;
            this.required = required;
            this.creatable = creatable;
            this.updatable = updatable;
            this.readable = readable;
            this.subAttributes = subAttributes == null ? List.of() : List.copyOf(subAttributes);
            if (!this.subAttributes.isEmpty() && this.type != AttributeType.COMPLEX) {
                throw new IllegalArgumentException("only complex attributes have sub-attributes: " + name);
            }
            this.canonicalValues = canonicalValues == null ? List.of() : List.copyOf(canonicalValues);
            this.caseExact = caseExact;
        }

        /**
         * Creates a description without sub-attributes and canonical values.
         *
         * @param name        the attribute name
         * @param type        the value type
         * @param multiValued whether more than one value is allowed
         * @param required    whether a value is required
         * @param creatable   whether the attribute can be set on create
         * @param updatable   whether the attribute can be modified
         * @param readable    whether the attribute is returned by searches
         */
        public AttributeInfo(String name, @Nullable AttributeType type, boolean multiValued, boolean required,
                             boolean creatable, boolean updatable, boolean readable) {
            this(name, type, multiValued, required, creatable, updatable, readable, null, null, false);
        }

        /**
         * Creates a single-valued, optional, fully accessible attribute description.
         *
         * @param name the attribute name
         * @param type the value type
         * @return the description
         */
        public static AttributeInfo of(String name, AttributeType type) {
            return new AttributeInfo(name, type, false, false, true, true, type != AttributeType.SECRET);
        }

        /**
         * Creates a single-valued complex attribute description.
         *
         * @param name          the attribute name
         * @param subAttributes the sub-attributes
         * @return the description
         */
        public static AttributeInfo complex(String name, AttributeInfo... subAttributes) {
            return of(name, AttributeType.COMPLEX).withSubAttributes(subAttributes);
        }

        /**
         * Returns a copy that is multi-valued.
         *
         * @return the copy
         */
        public AttributeInfo asMultiValued() {
            return new AttributeInfo(name, type, true, required, creatable, updatable, readable,
                    subAttributes, canonicalValues, caseExact);
        }

        /**
         * Returns a copy that is required.
         *
         * @return the copy
         */
        public AttributeInfo asRequired() {
            return new AttributeInfo(name, type, multiValued, true, creatable, updatable, readable,
                    subAttributes, canonicalValues, caseExact);
        }

        /**
         * Returns a copy that is read-only (neither creatable nor updatable).
         *
         * @return the copy
         */
        public AttributeInfo asReadOnly() {
            return new AttributeInfo(name, type, multiValued, required, false, false, true,
                    subAttributes, canonicalValues, caseExact);
        }

        /**
         * Returns a copy that is immutable (creatable but not updatable).
         *
         * @return the copy
         */
        public AttributeInfo asImmutable() {
            return new AttributeInfo(name, type, multiValued, required, true, false, readable,
                    subAttributes, canonicalValues, caseExact);
        }

        /**
         * Returns a copy that compares string values case-sensitively.
         *
         * @return the copy
         */
        public AttributeInfo asCaseExact() {
            return new AttributeInfo(name, type, multiValued, required, creatable, updatable, readable,
                    subAttributes, canonicalValues, true);
        }

        /**
         * Returns a copy with the given sub-attributes; the type becomes {@link AttributeType#COMPLEX}.
         *
         * @param subAttributes the sub-attributes
         * @return the copy
         */
        public AttributeInfo withSubAttributes(AttributeInfo... subAttributes) {
            return withSubAttributes(List.of(subAttributes));
        }

        /**
         * Returns a copy with the given sub-attributes; the type becomes {@link AttributeType#COMPLEX}.
         *
         * @param subAttributes the sub-attributes
         * @return the copy
         */
        public AttributeInfo withSubAttributes(List<AttributeInfo> subAttributes) {
            return new AttributeInfo(name, AttributeType.COMPLEX, multiValued, required, creatable, updatable,
                    readable, subAttributes, canonicalValues, caseExact);
        }

        /**
         * Returns a copy with the given canonical values.
         *
         * @param values the canonical values
         * @return the copy
         */
        public AttributeInfo withCanonicalValues(String... values) {
            return new AttributeInfo(name, type, multiValued, required, creatable, updatable, readable,
                    subAttributes, List.of(values), caseExact);
        }

        /**
         * Returns a copy with another name.
         *
         * @param newName the name
         * @return the copy
         */
        public AttributeInfo withName(String newName) {
            return new AttributeInfo(newName, type, multiValued, required, creatable, updatable, readable,
                    subAttributes, canonicalValues, caseExact);
        }

        /**
         * Looks up a sub-attribute, ignoring case.
         *
         * @param subAttributeName the sub-attribute name
         * @return the sub-attribute, or empty
         */
        public Optional<AttributeInfo> subAttribute(String subAttributeName) {
            return subAttributes.stream().filter(a -> a.name().equalsIgnoreCase(subAttributeName)).findFirst();
        }

        /**
         * Tells whether the attribute is complex.
         *
         * @return {@code true} for {@link AttributeType#COMPLEX}
         */
        public boolean isComplex() {
            return type == AttributeType.COMPLEX;
        }
    }
}