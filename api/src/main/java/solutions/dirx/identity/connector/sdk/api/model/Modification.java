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
import org.jspecify.annotations.Nullable;

/**
 * A change of one attribute, with the semantics of the RFC 7644 section 3.5.2 PATCH operations.
 * The target is an {@link AttributePath}; {@link ModificationApplier} documents the result of
 * each operation per target.
 *
 * <ul>
 *   <li>{@link Operation#ADD} and {@link Operation#REPLACE} need at least one value.</li>
 *   <li>{@link Operation#REMOVE} takes no values; removing specific values uses a selector, see
 *       {@link #removeValues(String, Object...)}.</li>
 * </ul>
 *
 * <p>The modifications of one update are applied in order, each to the result of the previous
 * one, and atomically.
 *
 * @param operation the kind of change, not {@code null}
 * @param path      the target, not {@code null}
 * @param values    the values; {@code null} is normalized to an empty list
 */
public record Modification(Operation operation, AttributePath path, List<Object> values) {

    /** The kind of change (RFC 7644 section 3.5.2). */
    public enum Operation {
        /** Adds values (RFC 7644 section 3.5.2.1). */
        ADD,
        /** Replaces values (RFC 7644 section 3.5.2.3). */
        REPLACE,
        /** Removes the target (RFC 7644 section 3.5.2.2). */
        REMOVE
    }

    /** Validates and copies the components. */
    public Modification(Operation operation, AttributePath path, @Nullable List<Object> values) {
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(path, "path");
        this.operation = operation;
        this.path = path;
        if (values == null || values.isEmpty()) {
            this.values = List.of();
        } else {
            List<Object> copy = new ArrayList<>(values.size());
            for (Object v : values) {
                Attribute.checkValueType(v);
                copy.add(v instanceof byte[] b ? b.clone() : v);
            }
            this.values = List.copyOf(copy);
        }
        if (operation == Operation.REMOVE && !this.values.isEmpty()) {
            throw new IllegalArgumentException("REMOVE takes no values; use a selector to remove specific values");
        }
        if (operation != Operation.REMOVE && this.values.isEmpty()) {
            throw new IllegalArgumentException(operation + " needs at least one value");
        }
    }

    @Override
    public List<Object> values() {
        return Attribute.cloneBytes(values);
    }

    /**
     * Creates an {@link Operation#ADD} modification.
     *
     * @param path   the target in RFC 7644 notation, see {@link AttributePath#parse(String)}
     * @param values the values to add, at least one
     * @return the modification
     */
    public static Modification add(String path, Object... values) {
        return new Modification(Operation.ADD, AttributePath.parse(path), list(values));
    }

    /**
     * Creates an {@link Operation#ADD} modification.
     *
     * @param path   the target
     * @param values the values to add, at least one
     * @return the modification
     */
    public static Modification add(AttributePath path, Object... values) {
        return new Modification(Operation.ADD, path, list(values));
    }

    /**
     * Creates a {@link Operation#REPLACE} modification.
     *
     * @param path   the target in RFC 7644 notation
     * @param values the new values, at least one
     * @return the modification
     */
    public static Modification replace(String path, Object... values) {
        return new Modification(Operation.REPLACE, AttributePath.parse(path), list(values));
    }

    /**
     * Creates a {@link Operation#REPLACE} modification.
     *
     * @param path   the target
     * @param values the new values, at least one
     * @return the modification
     */
    public static Modification replace(AttributePath path, Object... values) {
        return new Modification(Operation.REPLACE, path, list(values));
    }

    /**
     * Creates a {@link Operation#REMOVE} modification.
     *
     * @param path the target in RFC 7644 notation
     * @return the modification
     */
    public static Modification remove(String path) {
        return new Modification(Operation.REMOVE, AttributePath.parse(path), List.of());
    }

    /**
     * Creates a {@link Operation#REMOVE} modification.
     *
     * @param path the target
     * @return the modification
     */
    public static Modification remove(AttributePath path) {
        return new Modification(Operation.REMOVE, path, List.of());
    }

    /**
     * Creates a {@link Operation#REMOVE} modification of specific values of a multi-valued
     * attribute. Scalars give the selector {@code value eq v1 or value eq v2}; complex values give
     * {@code (s1 eq a and s2 eq b) or ...} over their scalar sub-attributes.
     *
     * @param attribute the multi-valued attribute
     * @param values    the values to remove, at least one
     * @return the modification
     * @throws IllegalArgumentException for {@code byte[]}, secret or nested complex values
     */
    public static Modification removeValues(String attribute, Object... values) {
        if (values.length == 0) {
            throw new IllegalArgumentException("at least one value is required");
        }
        List<SearchFilter> alternatives = new ArrayList<>();
        for (Object v : values) {
            Objects.requireNonNull(v, "values must not be null");
            if (v instanceof ComplexValue c) {
                List<SearchFilter> terms = new ArrayList<>();
                for (Attribute sub : c.attributes()) {
                    for (Object sv : sub.values()) {
                        terms.add(equalsTerm(sub.name(), sv));
                    }
                }
                if (terms.isEmpty()) {
                    throw new IllegalArgumentException("empty complex values cannot be selected");
                }
                alternatives.add(terms.size() == 1 ? terms.getFirst() : new SearchFilter.And(terms));
            } else {
                alternatives.add(equalsTerm("value", v));
            }
        }
        SearchFilter selector = alternatives.size() == 1 ? alternatives.getFirst() : new SearchFilter.Or(alternatives);
        return remove(new AttributePath(attribute, selector, null));
    }

    private static @Nullable List<Object> list(Object @Nullable [] values) {
        return values == null ? null : Arrays.asList(values);
    }

    private static SearchFilter equalsTerm(String name, Object value) {
        if (value instanceof byte[] || value instanceof ComplexValue || value instanceof SecretValue) {
            throw new IllegalArgumentException("values of type " + value.getClass().getSimpleName()
                    + " cannot be selected (" + name + ")");
        }
        return new SearchFilter.Equals(name, value);
    }

    /**
     * Tells whether this modification targets the given attribute, ignoring case.
     *
     * @param name the attribute name
     * @return {@code true} if the attribute names are equal ignoring case
     */
    public boolean hasName(String name) {
        return path.hasAttribute(name);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Modification other && operation == other.operation && path.equals(other.path)
                && Attribute.valuesEqual(values, other.values);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hash(operation, path) + Attribute.valuesHash(values);
    }

    @Override
    public String toString() {
        return operation + " " + path + (values.isEmpty() ? "" : "=" + values.stream().map(Attribute::render).toList());
    }
}
