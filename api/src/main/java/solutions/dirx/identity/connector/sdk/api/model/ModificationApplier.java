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
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;

/**
 * Applies {@link Modification}s to an object in memory with the semantics of RFC 7644 section
 * 3.5.2. Used by connectors without native partial updates (files, read-modify-write APIs) and by
 * test doubles.
 *
 * <table>
 * <caption>Result per target and operation</caption>
 * <tr><th>Target</th><th>ADD</th><th>REPLACE</th><th>REMOVE</th></tr>
 * <tr><td>single-valued scalar {@code attr}</td><td>set</td><td>set</td><td>unassign</td></tr>
 * <tr><td>multi-valued scalar {@code attr}</td><td>add values not yet contained</td>
 *     <td>replace all values</td><td>unassign</td></tr>
 * <tr><td>multi-valued scalar {@code attr[sel]}</td><td>{@code INVALID_REQUEST}</td>
 *     <td>replace each matching value; no match: {@code NO_SUCH_ATTRIBUTE}</td>
 *     <td>remove matching values; no match: no change</td></tr>
 * <tr><td>single-valued complex {@code attr}</td><td colspan="2">given sub-attributes replace or add,
 *     others unchanged</td><td>unassign</td></tr>
 * <tr><td>single-valued complex {@code attr.sub}</td><td colspan="2">set {@code sub}; creates
 *     {@code attr} if unassigned</td><td>unassign {@code sub}</td></tr>
 * <tr><td>multi-valued complex {@code attr}</td><td>add elements not yet contained</td>
 *     <td>replace all elements</td><td>unassign</td></tr>
 * <tr><td>multi-valued complex {@code attr[sel]}</td><td>merge the given sub-attributes into every
 *     matching element; no match: {@code NO_SUCH_ATTRIBUTE}</td><td>replace every matching
 *     element; no match: {@code NO_SUCH_ATTRIBUTE}</td><td>remove matching elements; no match: no
 *     change</td></tr>
 * <tr><td>multi-valued complex {@code attr[sel].sub}</td><td colspan="2">set {@code sub} in every
 *     matching element; no match: {@code NO_SUCH_ATTRIBUTE}</td><td>unassign {@code sub} in every
 *     matching element; no match: no change</td></tr>
 * <tr><td>multi-valued complex {@code attr.sub}</td><td colspan="3">{@code INVALID_REQUEST}</td></tr>
 * </table>
 *
 * <p>Further rules: a single-valued target with more than one value fails with
 * {@code INVALID_REQUEST}. If ADD or REPLACE sets {@code primary} to {@code true} in an element of
 * a multi-valued complex attribute whose schema has a boolean {@code primary} sub-attribute, the
 * other elements get {@code primary=false}. Complex values without sub-attributes and
 * multi-valued attributes without values are unassigned. Read-only attributes (neither creatable
 * nor updatable) cannot be modified, immutable attributes (creatable only) accept only ADD while
 * unassigned, and required attributes cannot be unassigned ({@code SCHEMA_VIOLATION}). Values
 * are converted with {@link ValueConversion} to the schema type; values are compared with the
 * rules of {@link FilterEvaluator}.
 *
 * <p>For attributes the schema does not describe (or all, without schema), an {@code attr.sub}
 * path makes {@code attr} a single-valued complex attribute; otherwise the attribute is
 * multi-valued, and complex if a value is a {@link ComplexValue}. Values are not converted.
 *
 * <p>Modifications are applied in order, each to the result of the previous one. The input is
 * not changed; if one modification fails, no result is returned.
 */
public final class ModificationApplier {

    private ModificationApplier() {
    }

    /**
     * Applies modifications to a copy of an object.
     *
     * @param current       the object
     * @param modifications the modifications, applied in order
     * @param schema        the object class, or {@code null} if unknown
     * @return the modified object
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST}, {@link ErrorCode#NO_SUCH_ATTRIBUTE}
     *                            or {@link ErrorCode#SCHEMA_VIOLATION} as described above
     */
    public static ConnectorObject apply(ConnectorObject current, List<Modification> modifications,
                                        @Nullable ObjectClassInfo schema) throws ConnectorException {
        List<Attribute> attrs = new ArrayList<>(current.attributes());
        for (Modification m : modifications) {
            applyOne(attrs, m, schema);
        }
        return new ConnectorObject(current.objectType(), current.identifier(), attrs);
    }

    private record Target(String name, boolean multi, boolean complex, @Nullable AttributeInfo info) {
    }

    private static void applyOne(List<Attribute> attrs, Modification m, @Nullable ObjectClassInfo schema)
            throws ConnectorException {
        AttributePath path = m.path();
        int index = indexOf(attrs, path.attribute());
        List<Object> cur = index < 0 ? List.of() : attrs.get(index).values();
        String name = index < 0 ? path.attribute() : attrs.get(index).name();
        AttributeInfo known = schema == null ? null : schema.attribute(path.attribute()).orElse(null);
        Target t = target(name, known, path, cur, m.values());
        checkMutability(t, m, cur);
        List<Object> given = convert(t, path, m.values());
        List<Object> result = switch (path.selector() == null ? (path.subAttribute() == null ? 0 : 1) : 2) {
            case 0 -> whole(t, m.operation(), cur, given);
            case 1 -> subAttribute(t, m.operation(), path.subAttribute(), cur, given);
            default -> selected(t, m.operation(), path, cur, given);
        };
        if (known != null && known.required() && result.isEmpty()) {
            throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION, "attribute " + name + " is required");
        }
        if (index >= 0) {
            if (result.isEmpty()) {
                attrs.remove(index);
            } else {
                attrs.set(index, new Attribute(name, result));
            }
        } else if (!result.isEmpty()) {
            attrs.add(new Attribute(name, result));
        }
    }

    private static Target target(String name, @Nullable AttributeInfo known, AttributePath path, List<Object> cur,
                                 List<Object> values) {
        if (known != null) {
            return new Target(name, known.multiValued(), known.isComplex(), known);
        }
        if (path.hasSubAttribute() && !path.hasSelector()) {
            return new Target(name, false, true, null);
        }
        boolean complex = path.hasSubAttribute()
                || values.stream().anyMatch(ComplexValue.class::isInstance)
                || cur.stream().anyMatch(ComplexValue.class::isInstance);
        return new Target(name, true, complex, null);
    }

    private static void checkMutability(Target t, Modification m, List<Object> cur) throws ConnectorException {
        AttributeInfo info = t.info();
        if (info == null) {
            return;
        }
        if (!info.creatable() && !info.updatable()) {
            throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION, "attribute " + t.name() + " is read-only");
        }
        if (!info.updatable() && !(m.operation() == Modification.Operation.ADD && cur.isEmpty())) {
            throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION, "attribute " + t.name()
                    + " is immutable and can only be added while it has no value");
        }
        String sub = m.path().subAttribute();
        if (sub != null) {
            Optional<AttributeInfo> subInfo = info.subAttribute(sub);
            if (subInfo.isPresent() && !subInfo.get().creatable() && !subInfo.get().updatable()) {
                throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION, "sub-attribute " + t.name() + "." + sub
                        + " is read-only");
            }
        }
    }

    private static List<Object> convert(Target t, AttributePath path, List<Object> values) throws ConnectorException {
        AttributeInfo info = t.info();
        if (info == null || values.isEmpty()) {
            return values;
        }
        if (path.subAttribute() != null) {
            Optional<AttributeInfo> sub = info.subAttribute(path.subAttribute());
            return sub.isPresent()
                    ? ValueConversion.convertAll(t.name() + "." + path.subAttribute(), values, sub.get()) : values;
        }

        return ValueConversion.convertAll(t.name(), values, info);
    }

    private static List<Object> whole(Target t, Modification.Operation op, List<Object> cur, List<Object> given)
            throws ConnectorException {
        if (op == Modification.Operation.REMOVE) {
            return List.of();
        }
        if (!t.multi()) {
            Object v = single(t.name(), given);
            if (!t.complex()) {
                return List.of(v);
            }
            ComplexValue merged = merge(firstComplex(cur), complex(t.name(), v));
            return merged.isEmpty() ? List.of() : List.of(merged);
        }
        List<Object> result = new ArrayList<>();
        List<Integer> touched = new ArrayList<>();
        if (op == Modification.Operation.ADD) {
            result.addAll(cur);
        }
        List<Object> added = new ArrayList<>();
        for (Object v : given) {
            if (v instanceof ComplexValue c && c.isEmpty()) {
                continue;
            }
            // the subset match applies to current values only; given values are compared structurally
            boolean duplicate = v instanceof ComplexValue ? added.contains(v) : Matching.contains(added, v, t.info());
            if (duplicate || (op == Modification.Operation.ADD && Matching.contains(cur, v, t.info()))) {
                continue;
            }
            added.add(v);
            touched.add(result.size());
            result.add(v);
        }
        return resetPrimary(t, result, touched);
    }

    private static List<Object> subAttribute(Target t, Modification.Operation op, String sub, List<Object> cur,
                                             List<Object> given) throws ConnectorException {
        if (!t.complex() || (t.info() == null && cur.stream().anyMatch(v -> !(v instanceof ComplexValue)))) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "attribute " + t.name() + " has no sub-attributes");
        }
        if (t.multi()) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "attribute " + t.name()
                    + " is multi-valued; a sub-attribute path requires a selector");
        }
        if (t.info() == null && cur.size() > 1) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "attribute " + t.name()
                    + " has several values; a sub-attribute path requires a selector");
        }
        ComplexValue element = setSub(t, firstComplex(cur), op, sub, given);
        return element.isEmpty() ? List.of() : List.of(element);
    }

    private static List<Object> selected(Target t, Modification.Operation op, AttributePath path, List<Object> cur,
                                         List<Object> given) throws ConnectorException {
        if (!t.multi()) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "attribute " + t.name()
                    + " is single-valued; selectors apply to multi-valued attributes only");
        }
        SearchFilter selector = path.selector();
        List<Integer> matches = new ArrayList<>();
        for (int i = 0; i < cur.size(); i++) {
            if (FilterEvaluator.matchesElement(selector, cur.get(i), t.info())) {
                matches.add(i);
            }
        }
        String sub = path.subAttribute();
        if (!t.complex()) {
            if (sub != null) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST, "attribute " + t.name()
                        + " has no sub-attributes");
            }
            if (op == Modification.Operation.ADD) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST, "ADD with a selector is not defined for "
                        + "the multi-valued scalar attribute " + t.name());
            }
        }
        if (op == Modification.Operation.REMOVE) {
            List<Object> result = new ArrayList<>();
            for (int i = 0; i < cur.size(); i++) {
                if (!matches.contains(i)) {
                    result.add(cur.get(i));
                } else if (sub != null) {
                    ComplexValue reduced = ((ComplexValue) cur.get(i)).without(sub);
                    if (!reduced.isEmpty()) {
                        result.add(reduced);
                    }
                }
            }
            return result;
        }
        if (matches.isEmpty()) {
            throw new ConnectorException(ErrorCode.NO_SUCH_ATTRIBUTE, "no value of attribute " + t.name()
                    + " matches the selector");
        }
        List<Object> result = new ArrayList<>(cur);
        if (!t.complex()) {
            Object v = single(t.name(), given);
            for (int i : matches) {
                result.set(i, v);
            }
            return result;
        }
        for (int i : matches) {
            ComplexValue element = cur.get(i) instanceof ComplexValue c ? c : new ComplexValue(List.of());
            ComplexValue updated;
            if (sub != null) {
                updated = setSub(t, element, op, sub, given);
            } else {
                ComplexValue v = complex(t.name(), single(t.name(), given));
                updated = op == Modification.Operation.ADD ? merge(element, v) : v;
            }
            result.set(i, updated);
        }
        List<Object> reset = new ArrayList<>(resetPrimary(t, result, matches));
        reset.removeIf(v -> v instanceof ComplexValue c && c.isEmpty());
        return reset;
    }

    private static ComplexValue setSub(Target t, ComplexValue element, Modification.Operation op, String sub,
                                       List<Object> given) throws ConnectorException {
        if (op == Modification.Operation.REMOVE) {
            return element.without(sub);
        }
        AttributeInfo subInfo = t.info() == null ? null : t.info().subAttribute(sub).orElse(null);
        if (subInfo != null && subInfo.multiValued()) {
            List<Object> values = new ArrayList<>();
            if (op == Modification.Operation.ADD) {
                values.addAll(element.attribute(sub).map(Attribute::values).orElse(List.of()));
            }
            for (Object v : given) {
                if (!Matching.contains(values, v, subInfo)) {
                    values.add(v);
                }
            }
            return element.with(sub, values);
        }
        return element.with(sub, List.of(single(t.name() + "." + sub, given)));
    }

    private static List<Object> resetPrimary(Target t, List<Object> result, List<Integer> touched) {
        AttributeInfo info = t.info();
        if (info == null || !t.complex() || !t.multi()) {
            return result;
        }
        Optional<AttributeInfo> primary = info.subAttribute("primary");
        if (primary.isEmpty() || primary.get().type() != AttributeType.BOOLEAN) {
            return result;
        }
        String primaryName = primary.get().name();
        boolean set = touched.stream().anyMatch(i -> isPrimary(result.get(i), primaryName));
        if (!set) {
            return result;
        }
        List<Object> copy = new ArrayList<>(result);
        for (int i = 0; i < copy.size(); i++) {
            if (!touched.contains(i) && isPrimary(copy.get(i), primaryName)) {
                copy.set(i, ((ComplexValue) copy.get(i)).with(primaryName, List.of(Boolean.FALSE)));
            }
        }
        return copy;
    }

    private static boolean isPrimary(Object element, String primaryName) {
        return element instanceof ComplexValue c && c.first(primaryName).map(Boolean.TRUE::equals).orElse(false);
    }

    private static ComplexValue merge(ComplexValue base, ComplexValue given) {
        ComplexValue result = base;
        for (Attribute a : given.attributes()) {
            result = result.with(a.name(), a.values());
        }
        return result;
    }

    private static ComplexValue firstComplex(List<Object> cur) {
        return !cur.isEmpty() && cur.getFirst() instanceof ComplexValue c ? c : new ComplexValue(List.of());
    }

    private static ComplexValue complex(String name, Object value) throws ConnectorException {
        if (value instanceof ComplexValue c) {
            return c;
        }
        throw new ConnectorException(ErrorCode.INVALID_REQUEST, "attribute " + name + " requires complex values");
    }

    private static Object single(String name, List<Object> values) throws ConnectorException {
        if (values.size() != 1) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "target " + name + " takes exactly one value");
        }
        return values.getFirst();
    }

    private static int indexOf(List<Attribute> attrs, String name) {
        for (int i = 0; i < attrs.size(); i++) {
            if (attrs.get(i).hasName(name)) {
                return i;
            }
        }
        return -1;
    }
}