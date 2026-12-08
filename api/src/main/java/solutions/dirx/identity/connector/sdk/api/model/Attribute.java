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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A named, possibly multi-valued attribute.
 *
 * <p>Supported value types are {@link String}, {@code byte[]}, {@link Boolean},
 * {@link Integer}, {@link Long} and {@link SecretValue}. Attribute names are compared
 * case-insensitively by {@link #hasName(String)} and by all lookups of this SDK; the record
 * {@code equals} method however compares names exactly. {@code byte[]} values are compared by
 * content in {@link #equals(Object)}.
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
                || value instanceof Integer || value instanceof Long || value instanceof SecretValue)) {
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
            default -> String.valueOf(value);
        };
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Attribute other) || !name.equals(other.name) || values.size() != other.values.size()) {
            return false;
        }
        for (int i = 0; i < values.size(); i++) {
            if (!Objects.deepEquals(values.get(i), other.values.get(i))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int h = name.hashCode();
        for (Object v : values) {
            h = 31 * h + (v instanceof byte[] b ? Arrays.hashCode(b) : v.hashCode());
        }
        return h;
    }

    @Override
    public String toString() {
        return name + "=" + values.stream()
                .map(v -> v instanceof byte[] b ? "<" + b.length + " bytes>" : String.valueOf(v))
                .toList();
    }
}
