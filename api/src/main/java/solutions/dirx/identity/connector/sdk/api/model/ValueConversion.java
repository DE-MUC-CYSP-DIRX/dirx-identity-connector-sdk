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
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;

/**
 * Converts attribute values to the Java type of a target attribute. Connectors call it with their
 * <em>target</em> schema before they write values or render filter literals.
 *
 * <table>
 * <caption>Conversion rules</caption>
 * <tr><th>Target type</th><th>Accepted values</th><th>Result</th></tr>
 * <tr><td>{@code STRING}</td><td>any scalar</td><td>canonical text ({@code true}, {@code 42},
 *     {@link BigDecimal#toPlainString()}, {@link Instant#toString()}, Base64 for {@code byte[]});
 *     a {@link SecretValue} stays a secret</td></tr>
 * <tr><td>{@code BOOLEAN}</td><td>{@code Boolean}; {@code String} {@code true}/{@code false}
 *     (trimmed, ignoring case)</td><td>{@code Boolean}</td></tr>
 * <tr><td>{@code INTEGER}, {@code LONG}</td><td>{@code Integer}, {@code Long}; {@code BigDecimal}
 *     and {@code String} if integral and in range</td><td>{@code Integer} or {@code Long}</td></tr>
 * <tr><td>{@code DECIMAL}</td><td>{@code Integer}, {@code Long}, {@code BigDecimal}; {@code String}
 *     in {@code BigDecimal} syntax</td><td>{@code BigDecimal}</td></tr>
 * <tr><td>{@code DATE_TIME}</td><td>{@code Instant}; {@code String} in ISO 8601 with offset</td>
 *     <td>{@code Instant}</td></tr>
 * <tr><td>{@code BINARY}</td><td>{@code byte[]}; {@code String} in Base64</td><td>{@code byte[]}</td></tr>
 * <tr><td>{@code SECRET}</td><td>{@code SecretValue}; {@code String}</td><td>{@code SecretValue}</td></tr>
 * <tr><td>{@code COMPLEX}</td><td>{@code ComplexValue} (sub-attributes converted recursively);
 *     a scalar if the target has a {@code value} sub-attribute</td><td>{@code ComplexValue}; a scalar
 *     becomes {@code {value=<converted scalar>}} (RFC 7643 section 2.4)</td></tr>
 * </table>
 *
 * <p>Sub-attributes unknown to the target keep their values. Failures are
 * {@link ErrorCode#SCHEMA_VIOLATION}; the message names the attribute but never the value.
 */
public final class ValueConversion {

    private ValueConversion() {
    }

    /**
     * Converts a value to the type of the target attribute.
     *
     * @param attributeName the attribute name used in error messages
     * @param value         the value
     * @param target        the target attribute
     * @return the converted value
     * @throws ConnectorException {@link ErrorCode#SCHEMA_VIOLATION} if the value cannot be converted
     */
    public static Object convert(String attributeName, Object value, AttributeInfo target) throws ConnectorException {
        Object result = tryConvert(value, target);
        if (result == null) {
            throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION, "attribute " + attributeName
                    + " requires " + describe(target));
        }
        return result;
    }

    /**
     * Converts all values to the type of the target attribute.
     *
     * @param attributeName the attribute name used in error messages
     * @param values        the values
     * @param target        the target attribute
     * @return the converted values
     * @throws ConnectorException {@link ErrorCode#SCHEMA_VIOLATION} if a value cannot be converted
     */
    public static List<Object> convertAll(String attributeName, List<Object> values, AttributeInfo target)
            throws ConnectorException {
        List<Object> result = new ArrayList<>(values.size());
        for (Object v : values) {
            result.add(convert(attributeName, v, target));
        }
        return result;
    }

    /**
     * Converts a value to the canonical text of the {@code STRING} rule.
     *
     * @param value a scalar value
     * @return the text; secrets are revealed
     * @throws IllegalArgumentException for complex values
     */
    public static String toText(Object value) {
        return switch (value) {
            case String s -> s;
            case byte[] b -> Base64.getEncoder().encodeToString(b);
            case BigDecimal d -> d.toPlainString();
            case SecretValue s -> s.reveal();
            case ComplexValue c -> throw new IllegalArgumentException("complex values have no text form");
            default -> value.toString();
        };
    }

    /**
     * Converts a value to the Java type of another (stored) value, for comparisons with attributes
     * that no schema describes.
     *
     * @param value   the given value
     * @param example the stored value whose type is the target
     * @return the converted value, or empty if it cannot be converted
     */
    static Optional<Object> toTypeOf(Object value, Object example) {
        AttributeType type = switch (example) {
            case Boolean b -> AttributeType.BOOLEAN;
            case Integer i -> AttributeType.DECIMAL;
            case Long l -> AttributeType.DECIMAL;
            case BigDecimal d -> AttributeType.DECIMAL;
            case Instant i -> AttributeType.DATE_TIME;
            case byte[] b -> AttributeType.BINARY;
            case ComplexValue c -> AttributeType.COMPLEX;
            default -> AttributeType.STRING;
        };
        if (type == AttributeType.COMPLEX) {
            return value instanceof ComplexValue ? Optional.of(value) : Optional.empty();
        }
        return Optional.ofNullable(tryConvert(value, AttributeInfo.of("value", type)));
    }

    static @Nullable Object tryConvert(Object value, AttributeInfo target) {
        try {
            return switch (target.type()) {
                case STRING -> value instanceof SecretValue || value instanceof String ? value
                        : value instanceof ComplexValue ? null : toText(value);
                case BOOLEAN -> toBoolean(value);
                case INTEGER -> {
                    BigDecimal d = toDecimal(value);
                    yield d == null ? null : Integer.valueOf(d.intValueExact());
                }
                case LONG -> {
                    BigDecimal d = toDecimal(value);
                    yield d == null ? null : Long.valueOf(d.longValueExact());
                }
                case DECIMAL -> toDecimal(value);
                case DATE_TIME -> switch (value) {
                    case Instant i -> i;
                    case String s -> OffsetDateTime.parse(s.strip()).toInstant();
                    default -> null;
                };
                case BINARY -> switch (value) {
                    case byte[] b -> b;
                    case String s -> Base64.getDecoder().decode(s.strip());
                    default -> null;
                };
                case SECRET -> switch (value) {
                    case SecretValue s -> s;
                    case String s -> SecretValue.of(s);
                    default -> null;
                };
                case COMPLEX -> toComplex(value, target);
            };
        } catch (ArithmeticException | DateTimeParseException | IllegalArgumentException e) {
            return null;
        }
    }

    private static @Nullable Boolean toBoolean(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String s) {
            String t = s.strip();
            if (t.equalsIgnoreCase("true")) {
                return Boolean.TRUE;
            }
            if (t.equalsIgnoreCase("false")) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static @Nullable BigDecimal toDecimal(Object value) {
        return switch (value) {
            case Integer i -> BigDecimal.valueOf(i);
            case Long l -> BigDecimal.valueOf(l);
            case BigDecimal d -> d;
            case String s -> new BigDecimal(s.strip());
            default -> null;
        };
    }

    private static @Nullable ComplexValue toComplex(Object value, AttributeInfo target) {
        if (value instanceof ComplexValue c) {
            List<Attribute> converted = new ArrayList<>();
            for (Attribute a : c.attributes()) {
                Optional<AttributeInfo> sub = target.subAttribute(a.name());
                if (sub.isEmpty()) {
                    converted.add(a);
                    continue;
                }
                List<Object> values = new ArrayList<>();
                for (Object v : a.values()) {
                    Object cv = tryConvert(v, sub.get());
                    if (cv == null) {
                        return null;
                    }
                    values.add(cv);
                }
                converted.add(new Attribute(a.name(), values));
            }
            return new ComplexValue(converted);
        }
        Optional<AttributeInfo> valueSub = target.subAttribute("value");
        if (valueSub.isEmpty()) {
            return null;
        }
        Object cv = tryConvert(value, valueSub.get());
        return cv == null ? null : ComplexValue.of(new Attribute(valueSub.get().name(), List.of(cv)));
    }

    private static String describe(AttributeInfo target) {
        return switch (target.type()) {
            case STRING -> "a string value";
            case BOOLEAN -> "true or false";
            case INTEGER -> "an integer value";
            case LONG -> "a long integer value";
            case DECIMAL -> "a decimal number";
            case DATE_TIME -> "a date and time with offset (ISO 8601)";
            case BINARY -> "binary or Base64 encoded data";
            case SECRET -> "a secret or string value";
            case COMPLEX -> target.subAttribute("value").isPresent()
                    ? "a complex value or a value convertible to its 'value' sub-attribute"
                    : "a complex value";
        };
    }
}
