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

import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The target of a {@link Modification}: an attribute, optionally narrowed by a selector on its
 * values and a sub-attribute, with the meaning of the RFC 7644 {@code PATH} ({@code attrPath /
 * valuePath [subAttr]}).
 *
 * <ul>
 *   <li>{@code attribute} is a simple name or a fully qualified extension name such as
 *       {@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department}. The URN
 *       prefix ends at the last {@code ':'}.</li>
 *   <li>{@code selector} is allowed on multi-valued attributes only. On a multi-valued complex
 *       attribute its leaves name sub-attributes; on a multi-valued scalar attribute they name
 *       {@code value}, the value itself.</li>
 *   <li>{@code subAttribute} is allowed on complex attributes only.</li>
 * </ul>
 *
 * <p>{@link #parse(String)} and {@link #toString()} use the RFC 7644 notation: {@code attr},
 * {@code attr.sub}, {@code attr[filter]} and {@code attr[filter].sub}, each with an optional URN
 * prefix. Names follow the RFC 7643 {@code ATTRNAME} rule ({@code ALPHA *(nameChar)}; {@code _}
 * and {@code $} are accepted as well).
 *
 * @param attribute    the attribute name, optionally fully qualified
 * @param selector     the filter selecting values of a multi-valued attribute, or {@code null}
 * @param subAttribute the sub-attribute, or {@code null}
 */
public record AttributePath(String attribute, @Nullable SearchFilter selector, @Nullable String subAttribute) {

    /** Validates the components. */
    public AttributePath {
        Objects.requireNonNull(attribute, "attribute");
        if (!FilterSyntax.isAttributeName(attribute)) {
            throw new IllegalArgumentException("invalid attribute name '" + attribute + "'");
        }
        if (subAttribute != null && !FilterSyntax.isSimpleName(subAttribute)) {
            throw new IllegalArgumentException("invalid sub-attribute name '" + subAttribute + "'");
        }
        if (selector != null) {
            checkSelector(selector);
        }
    }

    /**
     * Creates a path to a whole attribute.
     *
     * @param attribute the attribute name
     * @return the path
     */
    public static AttributePath of(String attribute) {
        return new AttributePath(attribute, null, null);
    }

    /**
     * Creates a path to a sub-attribute of a single-valued complex attribute.
     *
     * @param attribute    the attribute name
     * @param subAttribute the sub-attribute name
     * @return the path
     */
    public static AttributePath of(String attribute, String subAttribute) {
        return new AttributePath(attribute, null, subAttribute);
    }

    /**
     * Parses a path in RFC 7644 notation.
     *
     * @param path the path, for example {@code emails[type eq "work"].value}
     * @return the path
     * @throws IllegalArgumentException if the text is not a valid path
     */
    public static AttributePath parse(String path) {
        Objects.requireNonNull(path, "path");
        String p = path.strip();
        int bracket = p.indexOf('[');
        if (bracket < 0) {
            @Nullable String[] parts = FilterSyntax.splitAttribute(p);
            return new AttributePath(parts[0], null, parts[1]);
        }
        String attribute = p.substring(0, bracket);
        int end = closingBracket(p, bracket + 1);
        SearchFilter selector = FilterSyntax.parse(p.substring(bracket + 1, end), false);
        String rest = p.substring(end + 1);
        String sub = null;
        if (!rest.isEmpty()) {
            if (rest.charAt(0) != '.') {
                throw new IllegalArgumentException("invalid attribute path '" + path + "'");
            }
            sub = rest.substring(1);
        }
        return new AttributePath(attribute, selector, sub);
    }

    private static int closingBracket(String p, int from) {
        boolean quoted = false;
        for (int i = from; i < p.length(); i++) {
            char c = p.charAt(i);
            if (quoted) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    quoted = false;
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ']') {
                return i;
            }
        }
        throw new IllegalArgumentException("invalid attribute path, ']' expected: '" + p + "'");
    }

    private static void checkSelector(SearchFilter filter) {
        switch (filter) {
            case SearchFilter.And f -> f.filters().forEach(AttributePath::checkSelector);
            case SearchFilter.Or f -> f.filters().forEach(AttributePath::checkSelector);
            case SearchFilter.Not f -> checkSelector(f.filter());
            case SearchFilter.ElementMatch f -> throw new IllegalArgumentException(
                    "a selector must not contain value filters");
            case SearchFilter.Approx f -> throw new IllegalArgumentException(
                    "a selector must not contain approximate filters");
            default -> {
                String leaf = leafAttribute(filter);
                if (!FilterSyntax.isSimpleName(leaf)) {
                    throw new IllegalArgumentException("selector leaves must name sub-attributes: '" + leaf + "'");
                }
            }
        }
    }

    private static String leafAttribute(SearchFilter filter) {
        return switch (filter) {
            case SearchFilter.Equals f -> f.attribute();
            case SearchFilter.NotEquals f -> f.attribute();
            case SearchFilter.GreaterThan f -> f.attribute();
            case SearchFilter.GreaterOrEqual f -> f.attribute();
            case SearchFilter.LessThan f -> f.attribute();
            case SearchFilter.LessOrEqual f -> f.attribute();
            case SearchFilter.Present f -> f.attribute();
            case SearchFilter.Substring f -> f.attribute();
            case SearchFilter.Approx f -> f.attribute();
            case SearchFilter.ElementMatch f -> f.attribute();
            case SearchFilter.And f -> "";
            case SearchFilter.Or f -> "";
            case SearchFilter.Not f -> "";
        };
    }

    /**
     * Returns a copy with a selector.
     *
     * @param newSelector the selector
     * @return the copy
     */
    public AttributePath withSelector(@Nullable SearchFilter newSelector) {
        return new AttributePath(attribute, newSelector, subAttribute);
    }

    /**
     * Returns a copy with a sub-attribute.
     *
     * @param newSubAttribute the sub-attribute
     * @return the copy
     */
    public AttributePath withSubAttribute(@Nullable String newSubAttribute) {
        return new AttributePath(attribute, selector, newSubAttribute);
    }

    /**
     * Tells whether the path has a selector.
     *
     * @return {@code true} with selector
     */
    public boolean hasSelector() {
        return selector != null;
    }

    /**
     * Tells whether the path has a sub-attribute.
     *
     * @return {@code true} with sub-attribute
     */
    public boolean hasSubAttribute() {
        return subAttribute != null;
    }

    /**
     * Tells whether the path targets the given attribute, ignoring case.
     *
     * @param name the attribute name
     * @return {@code true} if the attribute names are equal ignoring case
     */
    public boolean hasAttribute(String name) {
        return attribute.equalsIgnoreCase(name);
    }

    /**
     * Returns the URN prefix of a fully qualified attribute name.
     *
     * @return the schema URN, or empty for simple names
     */
    public Optional<String> schemaUri() {
        int colon = attribute.lastIndexOf(':');
        return colon < 0 ? Optional.empty() : Optional.of(attribute.substring(0, colon));
    }

    /**
     * Returns the attribute name without URN prefix.
     *
     * @return the simple name
     */
    public String simpleName() {
        return attribute.substring(attribute.lastIndexOf(':') + 1);
    }

    /**
     * Splits a name of the form {@code attr} or {@code attr.sub} (with optional URN prefix), as
     * used in filters and {@code attributesToGet}, without validating the parts.
     *
     * @param name the name
     * @return the attribute (index 0) and the sub-attribute (index 1, {@code null} if absent)
     */
    public static @Nullable String[] split(String name) {
        return FilterSyntax.splitAttribute(name);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(attribute);
        if (selector != null) {
            sb.append('[').append(FilterSyntax.format(selector)).append(']');
        }
        if (subAttribute != null) {
            sb.append('.').append(subAttribute);
        }
        return sb.toString();
    }
}
