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
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;

/** The value matching rules shared by filters, selectors and the "already contains" check of ADD. */
final class Matching {

    private Matching() {
    }

    /**
     * Converts a given value for comparison with a stored value.
     *
     * @return the converted value, or {@code null} if it cannot match
     */
    static @Nullable Object convertGiven(Object given, Object stored, @Nullable AttributeInfo info) {
        if (stored instanceof SecretValue || given instanceof SecretValue) {
            return null;
        }
        if (info != null && info.type() == AttributeType.SECRET) {
            return null;
        }
        Object value = given;
        if (info != null && info.type() != AttributeType.COMPLEX) {
            value = ValueConversion.tryConvert(given, info);
            if (value == null) {
                return null;
            }
        }
        return ValueConversion.toTypeOf(value, stored).orElse(null);
    }

    static boolean equal(Object stored, Object given, @Nullable AttributeInfo info) {
        if (stored instanceof ComplexValue s && given instanceof ComplexValue g) {
            return elementContains(s, g, info) && elementContains(g, s, info);
        }
        Object g = convertGiven(given, stored, info);
        if (g == null) {
            return false;
        }
        if (stored instanceof byte[] a && g instanceof byte[] b) {
            return Arrays.equals(a, b);
        }
        if (stored instanceof String a && g instanceof String b) {
            return info != null && info.caseExact() ? a.equals(b) : a.equalsIgnoreCase(b);
        }
        Optional<Integer> c = compareConverted(stored, g, info);
        return c.isPresent() ? c.get() == 0 : stored.equals(g);
    }

    /**
     * Compares a stored value with a given value.
     *
     * @return the comparison result, or empty if the values are not ordered
     */
    static Optional<Integer> compare(Object stored, Object given, @Nullable AttributeInfo info) {
        Object g = convertGiven(given, stored, info);
        return g == null ? Optional.empty() : compareConverted(stored, g, info);
    }

    private static Optional<Integer> compareConverted(Object stored, Object g, @Nullable AttributeInfo info) {
        if (isNumber(stored) && isNumber(g)) {
            return Optional.of(decimal(stored).compareTo(decimal(g)));
        }
        if (stored instanceof Instant a && g instanceof Instant b) {
            return Optional.of(a.compareTo(b));
        }
        if (stored instanceof Boolean a && g instanceof Boolean b) {
            return Optional.of(a.compareTo(b));
        }
        if (stored instanceof String a && g instanceof String b) {
            if (info == null) {
                try {
                    return Optional.of(new BigDecimal(a.strip()).compareTo(new BigDecimal(b.strip())));
                } catch (NumberFormatException e) {
                    // not numeric, compare as text
                }
            }
            return Optional.of(info != null && info.caseExact() ? a.compareTo(b) : a.compareToIgnoreCase(b));
        }
        return Optional.empty();
    }

    private static boolean isNumber(Object v) {
        return v instanceof Integer || v instanceof Long || v instanceof BigDecimal;
    }

    private static BigDecimal decimal(Object v) {
        return switch (v) {
            case Integer i -> BigDecimal.valueOf(i);
            case Long l -> BigDecimal.valueOf(l);
            default -> (BigDecimal) v;
        };
    }

    /** Tells whether a value list contains a given value (subset match for complex values). */
    static boolean contains(List<Object> values, Object given, @Nullable AttributeInfo info) {
        for (Object v : values) {
            if (given instanceof ComplexValue g) {
                if (v instanceof ComplexValue e && elementContains(e, g, info)) {
                    return true;
                }
            } else if (!(v instanceof ComplexValue) && equal(v, given, info)) {
                return true;
            }
        }
        return false;
    }

    /** Every given sub-attribute value has a matching value in the element. */
    static boolean elementContains(ComplexValue element, ComplexValue given, @Nullable AttributeInfo info) {
        for (Attribute sub : given.attributes()) {
            AttributeInfo subInfo = info == null ? null : info.subAttribute(sub.name()).orElse(null);
            List<Object> stored = element.attribute(sub.name()).map(Attribute::values).orElse(List.of());
            for (Object g : sub.values()) {
                if (!contains(stored, g, subInfo)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Returns the canonical text of a stored value for substring matching, or {@code null}. */
    static @Nullable String text(Object stored) {
        if (stored instanceof SecretValue || stored instanceof ComplexValue || stored instanceof byte[]) {
            return null;
        }
        return ValueConversion.toText(stored);
    }
}
