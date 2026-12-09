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
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Parser and renderer for the RFC 7644 path and filter notation subset of the SDK. */
final class FilterSyntax {

    private static final Pattern NAME = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$-]*");
    private static final Pattern URN = Pattern.compile("(?i)urn:[A-Za-z0-9._:/%+-]*");
    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");

    private final String text;
    private int pos;

    private FilterSyntax(String text) {
        this.text = text;
    }

    static SearchFilter parse(String filter, boolean allowElementMatch) {
        FilterSyntax p = new FilterSyntax(filter);
        SearchFilter result = p.parseOr(allowElementMatch);
        p.skipSpaces();
        if (p.pos != filter.length()) {
            throw p.error("unexpected input");
        }
        return result;
    }

    /** Validates an attribute name with optional URN prefix (no sub-attribute). */
    static boolean isAttributeName(String name) {
        int colon = name.lastIndexOf(':');
        if (colon < 0) {
            return NAME.matcher(name).matches();
        }
        return URN.matcher(name.substring(0, colon)).matches() && NAME.matcher(name.substring(colon + 1)).matches();
    }

    static boolean isSimpleName(String name) {
        return NAME.matcher(name).matches();
    }

    /**
     * Splits {@code [urn:]attr[.sub]} into attribute and sub-attribute.
     *
     * @return the two parts; the second is {@code null} without sub-attribute
     */
    static @Nullable String[] splitAttribute(String name) {
        int colon = name.lastIndexOf(':');
        int dot = name.indexOf('.', colon + 1);
        if (dot < 0) {
            return new String[] {name, null};
        }
        return new String[] {name.substring(0, dot), name.substring(dot + 1)};
    }

    static String format(SearchFilter filter) {
        return switch (filter) {
            case SearchFilter.And f -> join(f.filters(), " and ");
            case SearchFilter.Or f -> join(f.filters(), " or ");
            case SearchFilter.Not f -> "not (" + format(f.filter()) + ")";
            case SearchFilter.Equals f -> f.attribute() + " eq " + literal(f.value());
            case SearchFilter.NotEquals f -> f.attribute() + " ne " + literal(f.value());
            case SearchFilter.GreaterThan f -> f.attribute() + " gt " + literal(f.value());
            case SearchFilter.GreaterOrEqual f -> f.attribute() + " ge " + literal(f.value());
            case SearchFilter.LessThan f -> f.attribute() + " lt " + literal(f.value());
            case SearchFilter.LessOrEqual f -> f.attribute() + " le " + literal(f.value());
            case SearchFilter.Present f -> f.attribute() + " pr";
            case SearchFilter.ElementMatch f -> f.attribute() + "[" + format(f.condition()) + "]";
            case SearchFilter.Substring f -> substring(f);
            case SearchFilter.Approx f -> throw new IllegalArgumentException(
                    "approximate filters have no RFC 7644 notation");
        };
    }

    private static String substring(SearchFilter.Substring f) {
        List<String> parts = new ArrayList<>();
        if (f.initial() != null && !f.initial().isEmpty()) {
            parts.add(f.attribute() + " sw " + quote(f.initial()));
        }
        for (String any : f.any()) {
            parts.add(f.attribute() + " co " + quote(any));
        }
        if (f.fin() != null && !f.fin().isEmpty()) {
            parts.add(f.attribute() + " ew " + quote(f.fin()));
        }
        return parts.size() == 1 ? parts.getFirst() : "(" + String.join(" and ", parts) + ")";
    }

    private static String join(List<SearchFilter> filters, String separator) {
        List<String> parts = new ArrayList<>();
        for (SearchFilter f : filters) {
            String s = format(f);
            parts.add(f instanceof SearchFilter.And || f instanceof SearchFilter.Or ? "(" + s + ")" : s);
        }
        return String.join(separator, parts);
    }

    static String literal(Object value) {
        return switch (value) {
            case String s -> quote(s);
            case Instant i -> quote(i.toString());
            case BigDecimal d -> d.toPlainString();
            default -> value.toString();
        };
    }

    static String quote(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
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

    private SearchFilter parseOr(boolean allowElementMatch) {
        List<SearchFilter> operands = new ArrayList<>();
        operands.add(parseAnd(allowElementMatch));
        while (keyword("or")) {
            operands.add(parseAnd(allowElementMatch));
        }
        return operands.size() == 1 ? operands.getFirst() : new SearchFilter.Or(operands);
    }

    private SearchFilter parseAnd(boolean allowElementMatch) {
        List<SearchFilter> operands = new ArrayList<>();
        operands.add(parseUnary(allowElementMatch));
        while (keyword("and")) {
            operands.add(parseUnary(allowElementMatch));
        }
        return operands.size() == 1 ? operands.getFirst() : new SearchFilter.And(operands);
    }

    private SearchFilter parseUnary(boolean allowElementMatch) {
        skipSpaces();
        int start = pos;
        if (keyword("not")) {
            skipSpaces();
            if (peek() == '(') {
                return new SearchFilter.Not(parseParenthesized(allowElementMatch));
            }
            pos = start;
        }
        if (peek() == '(') {
            return parseParenthesized(allowElementMatch);
        }
        String attribute = readAttributePath();
        if (peek() == '[') {
            if (!allowElementMatch) {
                throw error("nested value filters are not allowed");
            }
            pos++;
            int end = closingBracket();
            SearchFilter condition = parse(text.substring(pos, end), false);
            pos = end + 1;
            String[] parts = splitAttribute(attribute);
            if (parts[1] != null) {
                throw error("a value filter applies to an attribute, not a sub-attribute");
            }
            return new SearchFilter.ElementMatch(attribute, condition);
        }
        String op = readWord().toLowerCase(Locale.ROOT);
        if (op.equals("pr")) {
            return new SearchFilter.Present(attribute);
        }
        Object value = readLiteral();
        return switch (op) {
            case "eq" -> new SearchFilter.Equals(attribute, value);
            case "ne" -> new SearchFilter.NotEquals(attribute, value);
            case "gt" -> new SearchFilter.GreaterThan(attribute, value);
            case "ge" -> new SearchFilter.GreaterOrEqual(attribute, value);
            case "lt" -> new SearchFilter.LessThan(attribute, value);
            case "le" -> new SearchFilter.LessOrEqual(attribute, value);
            case "co" -> new SearchFilter.Substring(attribute, null, List.of(text(value)), null);
            case "sw" -> new SearchFilter.Substring(attribute, text(value), List.of(), null);
            case "ew" -> new SearchFilter.Substring(attribute, null, List.of(), text(value));
            default -> throw error("unsupported operator '" + op + "'");
        };
    }

    private static String text(Object value) {
        return value instanceof BigDecimal d ? d.toPlainString() : value.toString();
    }

    private SearchFilter parseParenthesized(boolean allowElementMatch) {
        pos++;
        SearchFilter inner = parseOr(allowElementMatch);
        skipSpaces();
        if (peek() != ')') {
            throw error("')' expected");
        }
        pos++;
        return inner;
    }

    private int closingBracket() {
        boolean quoted = false;
        for (int i = pos; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    quoted = false;
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == '[') {
                throw error("nested value filters are not allowed");
            } else if (c == ']') {
                return i;
            }
        }
        throw error("']' expected");
    }

    private String readAttributePath() {
        skipSpaces();
        int start = pos;
        while (pos < text.length() && " \t\r\n[]()\"".indexOf(text.charAt(pos)) < 0) {
            pos++;
        }
        String name = text.substring(start, pos);
        String[] parts = splitAttribute(name);
        if (name.isEmpty() || !isAttributeName(parts[0]) || (parts[1] != null && !isSimpleName(parts[1]))) {
            throw error("invalid attribute path '" + name + "'");
        }
        return name;
    }

    private String readWord() {
        skipSpaces();
        int start = pos;
        while (pos < text.length() && Character.isLetter(text.charAt(pos))) {
            pos++;
        }
        if (start == pos) {
            throw error("operator expected");
        }
        return text.substring(start, pos);
    }

    private Object readLiteral() {
        skipSpaces();
        if (peek() == '"') {
            return readString();
        }
        int start = pos;
        while (pos < text.length() && " \t\r\n()[]".indexOf(text.charAt(pos)) < 0) {
            pos++;
        }
        String token = text.substring(start, pos);
        switch (token.toLowerCase(Locale.ROOT)) {
            case "true" -> {
                return Boolean.TRUE;
            }
            case "false" -> {
                return Boolean.FALSE;
            }
            case "null" -> throw error("null literals are not supported");
            default -> {
                if (!NUMBER.matcher(token).matches()) {
                    throw error("invalid literal '" + token + "'");
                }
                BigDecimal d = new BigDecimal(token);
                if (token.indexOf('.') < 0 && token.indexOf('e') < 0 && token.indexOf('E') < 0) {
                    try {
                        return d.intValueExact();
                    } catch (ArithmeticException e) {
                        try {
                            return d.longValueExact();
                        } catch (ArithmeticException e2) {
                            return d;
                        }
                    }
                }
                return d;
            }
        }
    }

    private String readString() {
        pos++;
        StringBuilder sb = new StringBuilder();
        while (pos < text.length()) {
            char c = text.charAt(pos++);
            if (c == '"') {
                return sb.toString();
            }
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (pos >= text.length()) {
                break;
            }
            char e = text.charAt(pos++);
            switch (e) {
                case '"', '\\', '/' -> sb.append(e);
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> {
                    if (pos + 4 > text.length()) {
                        throw error("invalid escape");
                    }
                    try {
                        sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                    } catch (NumberFormatException ex) {
                        throw error("invalid escape");
                    }
                    pos += 4;
                }
                default -> throw error("invalid escape");
            }
        }
        throw error("unterminated string");
    }

    private boolean keyword(String word) {
        skipSpaces();
        int end = pos + word.length();
        if (end <= text.length() && text.regionMatches(true, pos, word, 0, word.length())
                && (end == text.length() || !Character.isLetterOrDigit(text.charAt(end)))) {
            pos = end;
            return true;
        }
        return false;
    }

    private void skipSpaces() {
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
            pos++;
        }
    }

    private char peek() {
        return pos < text.length() ? text.charAt(pos) : '\0';
    }

    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException("invalid filter at position " + pos + ": " + message);
    }

}

