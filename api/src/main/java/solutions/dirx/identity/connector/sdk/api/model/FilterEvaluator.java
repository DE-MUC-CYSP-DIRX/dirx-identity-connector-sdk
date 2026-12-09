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
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;

/**
 * Evaluates a {@link SearchFilter} against a {@link ConnectorObject} in memory.
 *
 * <p>Use it for targets that cannot filter on the server side, for example files or REST
 * APIs without query support. Matching rules:
 * <ul>
 *   <li>Attribute and sub-attribute names are compared case-insensitively.</li>
 *   <li>Strings are compared case-insensitively unless the schema marks the attribute
 *       {@code caseExact}.</li>
 *   <li>{@code Integer}, {@code Long} and {@code BigDecimal} compare by numeric value,
 *       {@code Instant}s by instant and {@code byte[]} by content. Without schema, ordering
 *       comparisons of two numeric strings are numeric.</li>
 *   <li>A given value is converted with {@link ValueConversion} to the schema type of the
 *       attribute, or to the Java type of the stored value if the schema does not describe the
 *       attribute. A value that cannot be converted matches nothing.</li>
 *   <li>Each comparison is evaluated per value: on a multi-valued attribute it is true if any
 *       value satisfies it, so {@code ne "x"} is true for {@code ["x", "y"]}. {@code Not} negates
 *       the whole comparison.</li>
 *   <li>A leaf on {@code attr.sub} of a multi-valued attribute is true if any element matches;
 *       two leaves of an {@code And} may match different elements. {@link SearchFilter.ElementMatch}
 *       requires one element to satisfy the whole condition. A leaf on a complex attribute without
 *       sub-attribute compares its {@code value} sub-attribute.</li>
 *   <li>Approximate match ignores case and whitespace.</li>
 *   <li>{@link SecretValue} attribute values never match.</li>
 *   <li>A {@code null} filter matches every object.</li>
 * </ul>
 */
public final class FilterEvaluator {

    private FilterEvaluator() {
    }

    /**
     * Tests whether an object matches a filter, without schema.
     *
     * @param filter the filter, or {@code null} to match everything
     * @param object the object to test
     * @return {@code true} if the object matches
     */
    public static boolean matches(@Nullable SearchFilter filter, ConnectorObject object) {
        return matches(filter, object, null);
    }

    /**
     * Tests whether an object matches a filter.
     *
     * @param filter the filter, or {@code null} to match everything
     * @param object the object to test
     * @param schema the object class, or {@code null} if unknown
     * @return {@code true} if the object matches
     */
    public static boolean matches(@Nullable SearchFilter filter, ConnectorObject object,
                                  @Nullable ObjectClassInfo schema) {
        Objects.requireNonNull(object, "object");
        if (filter == null) {
            return true;
        }
        return eval(filter, object.attributes(), schema == null ? null : schema.attributes());
    }

    /**
     * Tests whether one value of an attribute satisfies a selector or element condition. The leaves
     * of the condition name sub-attributes of a complex value, or {@code value} for a scalar.
     *
     * @param condition the condition
     * @param element   the value
     * @param info      the attribute, or {@code null} if unknown
     * @return {@code true} if the value matches
     */
    static boolean matchesElement(SearchFilter condition, Object element, @Nullable AttributeInfo info) {
        if (element instanceof ComplexValue c) {
            return eval(condition, c.attributes(), info == null ? null : info.subAttributes());
        }
        List<AttributeInfo> infos = info == null ? null
                : List.of(new AttributeInfo("value", info.type(), false, false, true, true, true,
                        null, info.canonicalValues(), info.caseExact()));
        return eval(condition, List.of(new Attribute("value", List.of(element))), infos);
    }

    private static boolean eval(SearchFilter filter, List<Attribute> attrs, @Nullable List<AttributeInfo> infos) {
        return switch (filter) {
            case SearchFilter.And and -> and.filters().stream().allMatch(f -> eval(f, attrs, infos));
            case SearchFilter.Or or -> or.filters().stream().anyMatch(f -> eval(f, attrs, infos));
            case SearchFilter.Not not -> !eval(not.filter(), attrs, infos);
            case SearchFilter.ElementMatch em -> {
                Optional<Attribute> attr = find(attrs, em.attribute());
                AttributeInfo info = info(infos, em.attribute());
                yield attr.isPresent() && attr.get().values().stream()
                        .anyMatch(v -> matchesElement(em.condition(), v, info));
            }
            case SearchFilter.Present p -> present(attrs, p.attribute());
            case SearchFilter.Equals eq -> any(attrs, infos, eq.attribute(), (v, i) -> Matching.equal(v, eq.value(), i));
            case SearchFilter.NotEquals ne -> any(attrs, infos, ne.attribute(),
                    (v, i) -> Matching.convertGiven(ne.value(), v, i) != null && !Matching.equal(v, ne.value(), i));
            case SearchFilter.GreaterThan gt -> any(attrs, infos, gt.attribute(),
                    (v, i) -> Matching.compare(v, gt.value(), i).map(c -> c > 0).orElse(false));
            case SearchFilter.GreaterOrEqual ge -> any(attrs, infos, ge.attribute(),
                    (v, i) -> Matching.compare(v, ge.value(), i).map(c -> c >= 0).orElse(false));
            case SearchFilter.LessThan lt -> any(attrs, infos, lt.attribute(),
                    (v, i) -> Matching.compare(v, lt.value(), i).map(c -> c < 0).orElse(false));
            case SearchFilter.LessOrEqual le -> any(attrs, infos, le.attribute(),
                    (v, i) -> Matching.compare(v, le.value(), i).map(c -> c <= 0).orElse(false));
            case SearchFilter.Approx ap -> any(attrs, infos, ap.attribute(), (v, i) -> {
                String t = Matching.text(v);
                return t != null && normalize(t).equals(normalize(ap.value()));
            });
            case SearchFilter.Substring sub -> any(attrs, infos, sub.attribute(), (v, i) -> {
                String t = Matching.text(v);
                return t != null && substringMatches(t, sub, i != null && i.caseExact());
            });
        };
    }

    private interface ValueTest {
        boolean test(Object value, @Nullable AttributeInfo info);
    }

    private static boolean any(List<Attribute> attrs, @Nullable List<AttributeInfo> infos, String name, ValueTest test) {
        Optional<Attribute> exact = find(attrs, name);
        if (exact.isPresent()) {
            AttributeInfo info = info(infos, name);
            List<Object> values = new ArrayList<>();
            for (Object v : exact.get().values()) {
                if (v instanceof ComplexValue c) {
                    c.first("value").ifPresent(values::add);
                } else {
                    values.add(v);
                }
            }
            AttributeInfo valueInfo = info != null && info.isComplex() ? info.subAttribute("value").orElse(null) : info;
            return values.stream().anyMatch(v -> test.test(v, valueInfo));
        }
        @Nullable String[] parts = AttributePath.split(name);
        if (parts[1] == null) {
            return false;
        }
        Optional<Attribute> attr = find(attrs, parts[0]);
        if (attr.isEmpty()) {
            return false;
        }
        AttributeInfo info = info(infos, parts[0]);
        AttributeInfo subInfo = info == null ? null : info.subAttribute(parts[1]).orElse(null);
        Predicate<Object> p = v -> test.test(v, subInfo);
        for (Object v : attr.get().values()) {
            if (v instanceof ComplexValue c) {
                Optional<Attribute> sub = c.attribute(parts[1]);
                if (sub.isPresent() && sub.get().values().stream().anyMatch(p)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean present(List<Attribute> attrs, String name) {
        Optional<Attribute> exact = find(attrs, name);
        if (exact.isPresent()) {
            return exact.get().values().stream().anyMatch(v -> !(v instanceof SecretValue));
        }
        @Nullable String[] parts = AttributePath.split(name);
        return parts[1] != null && find(attrs, parts[0]).stream()
                .flatMap(a -> a.values().stream())
                .anyMatch(v -> v instanceof ComplexValue c && c.attribute(parts[1]).isPresent());
    }

    private static Optional<Attribute> find(List<Attribute> attrs, String name) {
        return attrs.stream().filter(a -> a.hasName(name)).findFirst();
    }

    private static @Nullable AttributeInfo info(@Nullable List<AttributeInfo> infos, String name) {
        if (infos == null) {
            return null;
        }
        return infos.stream().filter(i -> i.name().equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    private static String normalize(String value) {
        return value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static boolean substringMatches(String value, SearchFilter.Substring sub, boolean caseExact) {
        String v = caseExact ? value : value.toLowerCase(Locale.ROOT);
        int pos = 0;
        if (sub.initial() != null) {
            String initial = caseExact ? sub.initial() : sub.initial().toLowerCase(Locale.ROOT);
            if (!v.startsWith(initial)) {
                return false;
            }
            pos = initial.length();
        }
        for (String any : sub.any()) {
            String needle = caseExact ? any : any.toLowerCase(Locale.ROOT);
            int idx = v.indexOf(needle, pos);
            if (idx < 0) {
                return false;
            }
            pos = idx + needle.length();
        }
        if (sub.fin() != null) {
            String fin = caseExact ? sub.fin() : sub.fin().toLowerCase(Locale.ROOT);
            return v.length() - fin.length() >= pos && v.endsWith(fin);
        }
        return true;
    }
}