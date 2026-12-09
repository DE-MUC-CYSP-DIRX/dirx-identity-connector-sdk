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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A named, possibly multi-valued attribute.
 *
 * <p>Supported scalar value types are {@link String}, {@code byte[]}, {@link Boolean},
 * {@link Integer}, {@link Long}, {@link BigDecimal}, {@link Instant} and {@link SecretValue};
 * structured values are {@link ComplexValue}s. Attribute names are compared
 * case-insensitively by {@link #hasName(String)} and by all lookups of this SDK; the record
 * {@code equals} method however compares names exactly. {@code byte[]} values are compared by
 * content and complex values structurally in {@link #equals(Object)}.
 *
 * <p>The name is a simple name or, for schema extensions, a fully qualified name such as
 * {@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department}.
 *
 * @param name   the attribute name, not blank
 * @param values the values; {@code null} is normalized to an empty list
 */
public record Attribute(String name, List<Object> values) {

    /** Validates and copies the components. */
    public Attribute(String name, @Nullable List<Object> values) {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("attribute name must not be blank");
        }
        this.name = name;
        if (values == null || values.isEmpty()) {
            this.values = List.of();
        } else {
            List<Object> copy = new ArrayList<>(values.size());
            for (Object v : values) {
                checkValueType(v);
                copy.add(v instanceof byte[] b ? b.clone() : v);
            }
            this.values = List.copyOf(copy);
        }
    }

    /**
     * Creates an attribute.
     *
     * @param name   the attribute name
     * @param values the values
     * @return the attribute
     */
    public static Attribute of(String name, @Nullable Object @Nullable ... values) {
        return new Attribute(name, values == null ? List.of() : Arrays.asList(values));
    }

    /**
     * Checks that a value has a supported type.
     *
     * @param value the value
     * @throws IllegalArgumentException if the type is not supported
     */
    public static void checkValueType(Object value) {
        Objects.requireNonNull(value, "attribute values must not be null");
        if (!(value instanceof String || value instanceof byte[] || value instanceof Boolean
                || value instanceof Integer || value instanceof Long || value instanceof BigDecimal
                || value instanceof Instant || value instanceof SecretValue || value instanceof ComplexValue)) {
            throw new IllegalArgumentException("unsupported attribute value type: " + value.getClass().getName());
        }
    }

    /**
     * Tells whether this attribute has the given name, ignoring case.
     *
     * @param otherName the name to compare with
     * @return {@code true} if the names are equal ignoring case
     */
    public boolean hasName(String otherName) {
        return name.equalsIgnoreCase(otherName);
    }

    /**
     * Tells whether the attribute has no values.
     *
     * @return {@code true} if there are no values
     */
    public boolean isEmpty() {
        return values.isEmpty();
    }

    @Override
    public List<Object> values() {
        return cloneBytes(values);
    }

    static List<Object> cloneBytes(List<Object> values) {
        for (int i = 0; i < values.size(); i++) {
            if (values.get(i) instanceof byte[]) {
                List<Object> copy = new ArrayList<>(values.size());
                for (Object v : values) {
                    copy.add(v instanceof byte[] b ? b.clone() : v);
                }
                return List.copyOf(copy);
            }
        }
        return values;
    }

    /**
     * Returns the first value.
     *
     * @return the first value, or empty
     */
    public Optional<Object> first() {
        if (values.isEmpty()) {
            return Optional.empty();
        }
        Object v = values.getFirst();
        return Optional.of(v instanceof byte[] b ? b.clone() : v);
    }

    /**
     * Returns the first value converted with {@link #asString(Object)}.
     *
     * @return the first value as string, or empty
     */
    public Optional<String> firstString() {
        return first().map(Attribute::asString);
    }

    /**
     * Returns all values converted with {@link #asString(Object)}.
     *
     * @return the values as strings
     */
    public List<String> strings() {
        return values.stream().map(Attribute::asString).toList();
    }

    /**
     * Converts a value to a string. {@code byte[]} values are decoded as UTF-8 and secrets are
     * revealed.
     *
     * @param value the value
     * @return the string representation
     */
    public static String asString(@Nullable Object value) {
        return switch (value) {
            case String s -> s;
            case byte[] b -> new String(b, java.nio.charset.StandardCharsets.UTF_8);
            case SecretValue s -> s.reveal();
            case BigDecimal d -> d.toPlainString();
            default -> String.valueOf(value);
        };
    }

    static boolean valuesEqual(List<Object> a, List<Object> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!Objects.deepEquals(a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }

    static int valuesHash(List<Object> values) {
        int h = 1;
        for (Object v : values) {
            h = 31 * h + (v instanceof byte[] b ? Arrays.hashCode(b) : v.hashCode());
        }
        return h;
    }

    static String render(Object v) {
        return v instanceof byte[] b ? "<" + b.length + " bytes>" : String.valueOf(v);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof Attribute other && name.equals(other.name) && valuesEqual(values, other.values);
    }

    @Override
    public int hashCode() {
        return 31 * name.hashCode() + valuesHash(values);
    }

    @Override
    public String toString() {
        return name + "=" + values.stream().map(Attribute::render).toList();
    }
}
