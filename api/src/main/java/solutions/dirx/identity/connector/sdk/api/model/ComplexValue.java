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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A structured attribute value: a set of named sub-attributes, for example one element of a
 * multi-valued {@code emails} attribute ({@code {type=work, value=a@example.com, primary=true}})
 * or the value of a single-valued {@code name} attribute ({@code {givenName=Ann, familyName=Smith}}).
 * The meaning follows RFC 7643 section 2.3.8 (complex attributes); the representation is plain Java.
 *
 * <p>Sub-attribute names are unique, compared ignoring case. Sub-attributes without values are
 * dropped (they are unassigned). A complex value must not contain a {@link SecretValue} at any
 * depth; secrets stay top-level attributes.
 *
 * <p>{@link #equals(Object)} is structural: sub-attribute names are compared ignoring case, their
 * order is ignored, and values are compared in order with {@link Attribute} value equality.
 * Schema-aware matching (case-exactness, numeric types) is implemented by {@link FilterEvaluator}
 * and {@link ModificationApplier}.
 *
 * @param attributes the sub-attributes
 */
public record ComplexValue(List<Attribute> attributes) {

    /** Validates and copies the sub-attributes. */
    public ComplexValue(@Nullable List<Attribute> attributes) {
        List<Attribute> copy = new ArrayList<>();
        Map<String, Boolean> names = new HashMap<>();
        if (attributes != null) {
            for (Attribute a : attributes) {
                Objects.requireNonNull(a, "sub-attributes must not be null");
                if (names.put(key(a.name()), Boolean.TRUE) != null) {
                    throw new IllegalArgumentException("duplicate sub-attribute " + a.name());
                }
                for (Object v : a.values()) {
                    if (v instanceof SecretValue) {
                        throw new IllegalArgumentException("a complex value must not contain secret values ("
                                + a.name() + ")");
                    }
                }
                if (!a.isEmpty()) {
                    copy.add(a);
                }
            }
        }
        this.attributes = List.copyOf(copy);
    }

    /**
     * Creates a complex value from sub-attributes.
     *
     * @param attributes the sub-attributes
     * @return the value
     */
    public static ComplexValue of(Attribute... attributes) {
        return new ComplexValue(Arrays.asList(attributes));
    }

    /**
     * Creates a complex value from alternating sub-attribute names and single values, for example
     * {@code ComplexValue.of("type", "work", "value", "a@example.com")}.
     *
     * @param name  the first sub-attribute name
     * @param value the first value
     * @param more  further name/value pairs
     * @return the value
     * @throws IllegalArgumentException if {@code more} has an odd length or a name is not a string
     */
    public static ComplexValue of(String name, Object value, Object... more) {
        if (more.length % 2 != 0) {
            throw new IllegalArgumentException("name/value pairs expected");
        }
        List<Attribute> list = new ArrayList<>();
        list.add(Attribute.of(name, value));
        for (int i = 0; i < more.length; i += 2) {
            if (!(more[i] instanceof String n)) {
                throw new IllegalArgumentException("sub-attribute names must be strings");
            }
            list.add(Attribute.of(n, more[i + 1]));
        }
        return new ComplexValue(list);
    }

    /**
     * Looks up a sub-attribute, ignoring case.
     *
     * @param name the sub-attribute name
     * @return the sub-attribute, or empty
     */
    public Optional<Attribute> attribute(String name) {
        return attributes.stream().filter(a -> a.hasName(name)).findFirst();
    }

    /**
     * Returns the first value of a sub-attribute.
     *
     * @param name the sub-attribute name
     * @return the first value, or empty
     */
    public Optional<Object> first(String name) {
        return attribute(name).flatMap(Attribute::first);
    }

    /**
     * Tells whether the value has no sub-attributes (it is unassigned).
     *
     * @return {@code true} if there are no sub-attributes
     */
    public boolean isEmpty() {
        return attributes.isEmpty();
    }

    /**
     * Returns a copy in which a sub-attribute has the given values; no values remove it.
     *
     * @param name   the sub-attribute name
     * @param values the new values
     * @return the copy
     */
    public ComplexValue with(String name, List<Object> values) {
        List<Attribute> list = new ArrayList<>();
        boolean replaced = false;
        for (Attribute a : attributes) {
            if (a.hasName(name)) {
                replaced = true;
                if (!values.isEmpty()) {
                    list.add(new Attribute(a.name(), values));
                }
            } else {
                list.add(a);
            }
        }
        if (!replaced && !values.isEmpty()) {
            list.add(new Attribute(name, values));
        }
        return new ComplexValue(list);
    }

    /**
     * Returns a copy without a sub-attribute.
     *
     * @param name the sub-attribute name
     * @return the copy
     */
    public ComplexValue without(String name) {
        return with(name, List.of());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ComplexValue other) || attributes.size() != other.attributes.size()) {
            return false;
        }
        for (Attribute a : attributes) {
            Optional<Attribute> b = other.attribute(a.name());
            if (b.isEmpty() || !Attribute.valuesEqual(a.values(), b.get().values())) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int h = 0;
        for (Attribute a : attributes) {
            h += key(a.name()).hashCode() ^ Attribute.valuesHash(a.values());
        }
        return h;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < attributes.size(); i++) {
            Attribute a = attributes.get(i);
            sb.append(i == 0 ? "" : ", ").append(a.name()).append('=');
            List<String> rendered = a.values().stream().map(Attribute::render).toList();
            sb.append(rendered.size() == 1 ? rendered.getFirst() : rendered.toString());
        }
        return sb.append('}').toString();
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
