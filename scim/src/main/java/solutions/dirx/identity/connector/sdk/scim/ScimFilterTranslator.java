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

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.FilterTranslator;

/**
 * Translates SDK search filters into SCIM filter expressions (RFC 7644, section 3.4.2.2).
 *
 * <p>Attribute names follow the grammar of {@link ScimPath}: typed names become value paths
 * ({@code emails@work} is rendered as {@code emails[type eq "work" and value eq "x"]}),
 * extension names are qualified with the schema URI, and names that could inject filter syntax
 * are rejected.
 *
 * <p>Values are written as quoted JSON strings, except for attributes for which the
 * {@code nonString} predicate returns {@code true} (for example {@code active}) or whose name
 * has the hint {@code {b}} or {@code {n}}; their values are validated as JSON booleans,
 * {@code null}, or numbers and written unquoted. Substring
 * filters with several parts are translated into a conjunction of {@code sw}, {@code co} and
 * {@code ew} expressions, which may match a superset of the original filter because the order
 * of the parts is not enforced. Approximate filters are not supported.
 */
public class ScimFilterTranslator implements FilterTranslator<String> {

    private static final Pattern NON_STRING_VALUE = Pattern.compile(
            "(?i)true|false|null|-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");

    private final Function<String, ScimPath> resolver;
    private final Predicate<ScimPath> nonString;

    /** Creates a translator that writes the values of {@code active} unquoted. */
    public ScimFilterTranslator() {
        this(name -> name.equalsIgnoreCase("active"));
    }

    /**
     * Creates a translator.
     *
     * @param nonString tells whether an attribute holds booleans or numbers, whose values are
     *                  written unquoted; called with the canonical name ({@link ScimPath#canonicalName()})
     */
    public ScimFilterTranslator(Predicate<String> nonString) {
        Objects.requireNonNull(nonString, "nonString");
        this.resolver = ScimPath::parse;
        this.nonString = p -> nonString.test(p.canonicalName());
    }

    /**
     * Creates a translator that resolves attribute names, e.g. with
     * {@link ScimSchemaModel#resolve} and {@link ScimSchemaModel#isNonString}.
     *
     * @param resolver  resolves an attribute name; throws {@link IllegalArgumentException} for
     *                  invalid names
     * @param nonString tells whether an attribute holds booleans or numbers, whose values are
     *                  written unquoted
     */
    public ScimFilterTranslator(Function<String, ScimPath> resolver, Predicate<ScimPath> nonString) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.nonString = Objects.requireNonNull(nonString, "nonString");
    }

    @Override
    public String and(List<String> operands) {
        return "(" + String.join(" and ", operands) + ")";
    }

    @Override
    public String or(List<String> operands) {
        return "(" + String.join(" or ", operands) + ")";
    }

    @Override
    public String not(String operand) {
        return "not(" + operand + ")";
    }

    @Override
    public String equalTo(String attribute, String value) {
        return compare(attribute, "eq", value);
    }

    @Override
    public String present(String attribute) {
        return path(attribute).filter("pr", null);
    }

    @Override
    public String substring(String attribute, @Nullable String initial, List<String> any, @Nullable String fin) {
        path(attribute);
        List<String> parts = new java.util.ArrayList<>();
        if (initial != null && !initial.isEmpty()) {
            parts.add(compare(attribute, "sw", initial));
        }
        for (String a : any) {
            if (!a.isEmpty()) {
                parts.add(compare(attribute, "co", a));
            }
        }
        if (fin != null && !fin.isEmpty()) {
            parts.add(compare(attribute, "ew", fin));
        }
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("substring filter needs at least one non-empty part");
        }
        return parts.size() == 1 ? parts.getFirst() : and(parts);
    }

    @Override
    public String greaterOrEqual(String attribute, String value) {
        return compare(attribute, "ge", value);
    }

    @Override
    public String lessOrEqual(String attribute, String value) {
        return compare(attribute, "le", value);
    }

    private String compare(String attribute, String operator, String value) {
        ScimPath path = path(attribute);
        boolean unquoted = path.hint() != null ? path.hint() != ScimPath.Hint.STRING : nonString.test(path);
        String v;
        if (unquoted) {
            if (!NON_STRING_VALUE.matcher(value).matches()) {
                throw new IllegalArgumentException(
                        "invalid non-string SCIM filter value for '" + attribute + "': " + value);
            }
            v = Character.isLetter(value.charAt(0)) ? value.toLowerCase(java.util.Locale.ROOT) : value;
        } else {
            v = quote(value);
        }
        return path.filter(operator, v);
    }

    private ScimPath path(String attribute) {
        try {
            return Objects.requireNonNull(resolver.apply(attribute));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new IllegalArgumentException("invalid SCIM attribute path: '" + attribute + "'", e);
        }
    }

    /**
     * Quotes a value as JSON string.
     *
     * @param value the value
     * @return the quoted value
     */
    public static String quote(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2).append('"');
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
