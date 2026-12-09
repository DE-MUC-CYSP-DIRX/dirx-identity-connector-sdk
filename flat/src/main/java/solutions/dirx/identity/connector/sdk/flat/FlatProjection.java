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

package solutions.dirx.identity.connector.sdk.flat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.FilterEvaluator;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.ModificationApplier;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.api.model.ValueConversion;

/**
 * Converts between flat attributes ({@link FlatName}s such as {@code name.givenName},
 * {@code emails@work} or {@code active{b}} with flat values) and the structured attribute model
 * ({@link ComplexValue}s, {@link AttributePath}s, {@link SearchFilter.ElementMatch}) in both
 * directions.
 *
 * <p>The structured schema (usually the connector's {@code SchemaOp} result) decides how a name
 * maps:
 * <table>
 * <caption>Mapping of flat names</caption>
 * <tr><th>Flat name</th><th>Structured attribute</th><th>Create</th><th>Read back</th></tr>
 * <tr><td>{@code title}</td><td>scalar {@code title}</td><td>{@code title}</td><td>{@code title}</td></tr>
 * <tr><td>{@code name.givenName}</td><td>single-valued complex {@code name}</td>
 *     <td>{@code name = {givenName}}</td><td>{@code name.givenName}</td></tr>
 * <tr><td>{@code emails@work}</td><td>multi-valued complex {@code emails}</td>
 *     <td>element {@code {type=work, value}}</td><td>{@code emails@work}</td></tr>
 * <tr><td>{@code addresses@work.locality}</td><td>multi-valued complex {@code addresses}</td>
 *     <td>element {@code {type=work, locality}}, merged with the other
 *     {@code addresses@work.*} names</td><td>{@code addresses@work.locality}</td></tr>
 * <tr><td>{@code members.value}</td><td>multi-valued complex {@code members}</td>
 *     <td>one element {@code {value}} per value</td><td>{@code members.value} (aggregated over
 *     the untyped elements)</td></tr>
 * <tr><td>{@code emails}</td><td>complex {@code emails}</td><td>JSON object strings parsed to
 *     {@link ComplexValue}s, other values become {@code {value=x}}</td><td>JSON object strings,
 *     only if requested explicitly</td></tr>
 * <tr><td>{@code urn:…:User.department}, {@code urn:…:User::department}</td>
 *     <td>{@code urn:…:User:department}</td><td colspan="2">qualified</td></tr>
 * </table>
 *
 * <p><b>Without schema</b> (or for attributes the schema does not describe), plain and
 * qualified names are multi-valued scalars, {@code a.b} is a single-valued complex {@code a},
 * {@code a@type[.sub]} a multi-valued complex {@code a}, and a bare {@code a} is a multi-valued
 * complex attribute holding JSON object strings only if declared in
 * {@value #JSON_ATTRIBUTES}. Names without any flat syntax character ({@code .@:{}[]}) that are
 * no valid {@link FlatName} (for example {@code Last Name}) pass unchanged as multi-valued
 * scalars.
 *
 * <p><b>Values</b> stay as given (usually {@code String}); the connector converts them with its
 * schema. Hints convert values: {@code {b}} to {@link Boolean}, {@code {n}} to {@link Long} or
 * {@link BigDecimal}, {@code {s}} to {@link String}; invalid values raise
 * {@link ErrorCode#INVALID_REQUEST} without the value in the message. Read values become
 * canonical text ({@link ValueConversion#toText(Object)}; secrets stay {@link SecretValue}s).
 *
 * <p><b>Typed names are single-valued</b>: {@code emails@work} stands for the value of the
 * {@code work} element. Writing more than one value raises {@link ErrorCode#INVALID_REQUEST}.
 *
 * <p><b>Configuration</b>: {@value #ATTRIBUTE_ALIASES} ({@code alias=flatName}, applied on write,
 * read, filters and attributes to get) and {@value #JSON_ATTRIBUTES}. Both are multi-valued; each
 * value may also hold a comma-separated list.
 *
 * <p>Instances are immutable and thread-safe.
 */
public final class FlatProjection {

    /**
     * Configuration property with attribute aliases {@code alias=flatName}, for example
     * {@code mail=emails@work}. An alias stands for its flat name; {@code @type}, {@code .sub}
     * and hints of the alias combine with the target ({@code mail.display} =
     * {@code emails@work.display}). Read values are returned under the alias.
     */
    public static final String ATTRIBUTE_ALIASES = "flat.attributeAliases";

    /**
     * Configuration property listing attributes whose bare values are JSON object strings,
     * treated as multi-valued complex attributes if the schema does not describe them.
     */
    public static final String JSON_ATTRIBUTES = "flat.jsonAttributes";

    private static final String TYPE = FlatName.TYPE_SUB_ATTRIBUTE;
    private static final String VALUE = FlatName.VALUE_SUB_ATTRIBUTE;
    private static final String REF = "$ref";
    private static final String FLAT_SYNTAX = ".@:{}[]";
    private static final Identifier WORKING_COPY = Identifier.of("flat-projection-working-copy");

    private enum Kind { SCALAR_SINGLE, SCALAR_MULTI, COMPLEX_SINGLE, COMPLEX_MULTI, SUB_SINGLE, SUB_MULTI, TYPED }

    private record Alias(String name, FlatName target) {
    }

    /**
     * A flat name resolved against the schema.
     *
     * @param text      the name as given
     * @param name      the parsed name after alias resolution, {@code null} for opaque names
     * @param kind      how the name maps
     * @param attribute the structured (top-level) attribute
     * @param info      the schema of the attribute, or {@code null} if unknown
     */
    private record Resolved(String text, @Nullable FlatName name, Kind kind, String attribute,
                            @Nullable AttributeInfo info) {

        String sub() {
            return Objects.requireNonNull(Objects.requireNonNull(name).valueSubAttribute());
        }

        String type() {
            return Objects.requireNonNull(Objects.requireNonNull(name).type());
        }

        boolean explicitSub() {
            return name != null && name.subAttribute() != null;
        }

        FlatName.@Nullable Hint hint() {
            return name == null ? null : name.hint();
        }
    }

    private interface LeafFactory {
        SearchFilter create(String attribute, @Nullable Object value);
    }

    private final @Nullable Schema schema;
    private final List<Alias> aliases;
    private final Set<String> jsonAttributes;

    private FlatProjection(@Nullable Schema schema, List<Alias> aliases, Set<String> jsonAttributes) {
        this.schema = schema;
        this.aliases = List.copyOf(aliases);
        this.jsonAttributes = Set.copyOf(jsonAttributes);
    }

    /**
     * Creates a projection.
     *
     * @param schema        the structured schema, or {@code null} if unknown
     * @param configuration the configuration with {@value #ATTRIBUTE_ALIASES} and
     *                      {@value #JSON_ATTRIBUTES}
     * @return the projection
     * @throws ConnectorException {@link ErrorCode#CONFIGURATION} if a property is invalid
     */
    public static FlatProjection create(@Nullable Schema schema, ConnectorConfiguration configuration)
            throws ConnectorException {
        Objects.requireNonNull(configuration, "configuration");
        List<Alias> aliases = new ArrayList<>();
        Set<String> aliasNames = new HashSet<>();
        for (String entry : entries(configuration, ATTRIBUTE_ALIASES)) {
            int eq = entry.indexOf('=');
            String alias = eq < 0 ? "" : entry.substring(0, eq).strip();
            String target = eq < 0 ? "" : entry.substring(eq + 1).strip();
            if (alias.isEmpty() || target.isEmpty()) {
                throw configuration(ATTRIBUTE_ALIASES, "entries must have the form alias=flatName: '" + entry + "'");
            }
            FlatName a;
            FlatName t;
            try {
                a = FlatName.parse(alias);
                t = FlatName.parse(target);
            } catch (IllegalArgumentException e) {
                throw configuration(ATTRIBUTE_ALIASES, e.getMessage());
            }
            if (a.schema() != null || a.isTyped() || a.subAttribute() != null || a.hint() != null) {
                throw configuration(ATTRIBUTE_ALIASES, "an alias must be a simple name: '" + alias + "'");
            }
            if (!aliasNames.add(lower(a.attribute()))) {
                throw configuration(ATTRIBUTE_ALIASES, "duplicate alias '" + alias + "'");
            }
            aliases.add(new Alias(a.attribute(), t));
        }
        Set<String> json = new HashSet<>();
        for (String name : entries(configuration, JSON_ATTRIBUTES)) {
            FlatName n;
            try {
                n = FlatName.parse(name);
            } catch (IllegalArgumentException e) {
                throw configuration(JSON_ATTRIBUTES, e.getMessage());
            }
            if (n.isTyped() || n.subAttribute() != null || n.hint() != null) {
                throw configuration(JSON_ATTRIBUTES, "not an attribute name: '" + name + "'");
            }
            json.add(lower(n.structuredAttribute()));
        }
        return new FlatProjection(schema, aliases, json);
    }

    private static List<String> entries(ConnectorConfiguration configuration, String property) {
        List<String> result = new ArrayList<>();
        for (String value : configuration.getList(property)) {
            for (String part : value.split(",")) {
                if (!part.isBlank()) {
                    result.add(part.strip());
                }
            }
        }
        return result;
    }

    private static ConnectorException configuration(String property, @Nullable String message) {
        return new ConnectorException(ErrorCode.CONFIGURATION, "invalid property " + property + ": " + message);
    }

    // ---------------------------------------------------------------- create

    /**
     * Converts the flat attributes of a create request into structured attributes. Attributes
     * that map to the same structured attribute are combined in the order of their first
     * appearance; typed names of the same element ({@code addresses@work.locality},
     * {@code addresses@work.region}) build one element. Attributes without values are skipped.
     *
     * @param objectType the object type
     * @param attributes the flat attributes; names are flat names
     * @return the structured attributes
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for invalid names, typed names
     *                            with more than one value, invalid JSON or invalid hinted values
     */
    public List<Attribute> toStructured(@Nullable String objectType, List<Attribute> attributes)
            throws ConnectorException {
        ObjectClassInfo oc = objectClass(objectType);
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, List<Object>> values = new HashMap<>();
        List<Attribute> given = new ArrayList<>();
        List<Resolved> resolved = new ArrayList<>();
        for (Attribute a : attributes) {
            if (a.isEmpty()) {
                continue;
            }
            Resolved r = resolve(oc, a.name());
            names.putIfAbsent(lower(r.attribute()), r.attribute());
            given.add(a);
            resolved.add(r);
        }
        // bare complex names first, so that typed and sub-attribute names merge into their elements
        for (boolean bare : new boolean[] {true, false}) {
            for (int i = 0; i < resolved.size(); i++) {
                Resolved r = resolved.get(i);
                boolean complex = r.kind() == Kind.COMPLEX_SINGLE || r.kind() == Kind.COMPLEX_MULTI;
                if (complex != bare) {
                    continue;
                }
                List<Object> target = values.computeIfAbsent(lower(r.attribute()), k -> new ArrayList<>());
                List<Object> hinted = hinted(r, given.get(i).values());
                switch (r.kind()) {
                    case SCALAR_SINGLE, SCALAR_MULTI -> target.addAll(hinted);
                    case COMPLEX_SINGLE, COMPLEX_MULTI -> target.addAll(complexValues(r, hinted));
                    case SUB_MULTI -> hinted.forEach(v -> target.add(ComplexValue.of(r.sub(), v)));
                    case SUB_SINGLE -> mergeSingle(target, r.sub(), hinted);
                    case TYPED -> mergeTyped(r, target, hinted);
                }
            }
        }
        List<Attribute> result = new ArrayList<>();
        names.forEach((key, name) -> {
            List<Object> v = values.get(key);
            if (!v.isEmpty()) {
                result.add(new Attribute(name, v));
            }
        });
        return result;
    }

    private static void mergeSingle(List<Object> target, String sub, List<Object> given) {
        for (int i = 0; i < target.size(); i++) {
            if (target.get(i) instanceof ComplexValue c) {
                List<Object> merged = new ArrayList<>(c.attribute(sub).map(Attribute::values).orElse(List.of()));
                merged.addAll(given);
                target.set(i, c.with(sub, merged));
                return;
            }
        }
        target.add(new ComplexValue(List.of(new Attribute(sub, given))));
    }

    private static void mergeTyped(Resolved r, List<Object> target, List<Object> given) throws ConnectorException {
        if (given.size() > 1) {
            throw singleValuedTyped(r);
        }
        String type = r.type();
        String sub = r.sub();
        for (int i = 0; i < target.size(); i++) {
            if (target.get(i) instanceof ComplexValue c && type.equalsIgnoreCase(typeOf(c))) {
                Optional<Attribute> existing = c.attribute(sub);
                if (existing.isPresent() && !existing.get().values().equals(given)) {
                    throw invalid("conflicting values for " + r.text());
                }
                target.set(i, c.with(sub, given));
                return;
            }
        }
        target.add(ComplexValue.of(TYPE, type, sub, given.getFirst()));
    }

    private static ConnectorException singleValuedTyped(Resolved r) {
        return invalid("typed name " + r.text() + " takes one value");
    }

    private static List<Object> complexValues(Resolved r, List<Object> values) throws ConnectorException {
        List<Object> result = new ArrayList<>(values.size());
        for (Object v : values) {
            result.add(complexValue(r, v));
        }
        return result;
    }

    private static ComplexValue complexValue(Resolved r, Object value) throws ConnectorException {
        if (value instanceof ComplexValue c) {
            return c;
        }
        if (value instanceof String s && FlatJson.isObject(s)) {
            try {
                return FlatJson.read(s);
            } catch (IllegalArgumentException e) {
                throw invalid("attribute " + r.text() + " holds an invalid JSON object");
            }
        }
        return ComplexValue.of(VALUE, value);
    }

    // ---------------------------------------------------------------- update

    /**
     * Returns the structured attributes whose current values
     * {@link #toStructuredModifications} needs: those of DELETE with values on single-valued
     * attributes ({@code title}, {@code name.givenName}) and of ADD or REPLACE with a value on
     * typed names ({@code emails@work}). The host reads them before the update.
     *
     * @param objectType    the object type
     * @param modifications the flat modifications
     * @return the structured attribute names (case-insensitive), possibly empty
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for invalid names
     */
    public Set<String> requiredAttributes(@Nullable String objectType, List<FlatModification> modifications)
            throws ConnectorException {
        ObjectClassInfo oc = objectClass(objectType);
        Set<String> result = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (FlatModification m : modifications) {
            Resolved r = resolve(oc, m.name());
            if (needsCurrent(r, m)) {
                result.add(r.attribute());
            }
        }
        return result;
    }

    private static boolean needsCurrent(Resolved r, FlatModification m) {
        if (m.values().isEmpty()) {
            return false;
        }
        return switch (r.kind()) {
            case SCALAR_SINGLE, SUB_SINGLE, COMPLEX_SINGLE -> m.operation() == FlatModification.Operation.DELETE;
            case TYPED -> m.operation() != FlatModification.Operation.DELETE;
            default -> false;
        };
    }

    /**
     * Translates flat modifications (DSML semantics) into structured modifications (RFC 7644
     * semantics).
     *
     * <table>
     * <caption>Translation; {@code x} is a value, {@code —} no value, <b>cur</b> needs the current value</caption>
     * <tr><th>Flat name</th><th>ADD x</th><th>REPLACE x</th><th>REPLACE —, DELETE —</th><th>DELETE x</th></tr>
     * <tr><td>single-valued scalar {@code title}</td><td>ADD</td><td>REPLACE</td><td>REMOVE</td>
     *     <td><b>cur</b>: REMOVE if the current value matches x</td></tr>
     * <tr><td>multi-valued scalar {@code roles}</td><td>ADD</td><td>REPLACE</td><td>REMOVE</td>
     *     <td>REMOVE {@code roles[value eq "x" or …]}</td></tr>
     * <tr><td>{@code name.givenName}</td><td>ADD path</td><td>REPLACE path</td><td>REMOVE path</td>
     *     <td><b>cur</b>: REMOVE path if the current value matches x</td></tr>
     * <tr><td>{@code emails@work}, {@code addresses@work.locality}</td><td colspan="2"><b>cur</b>:
     *     REPLACE {@code emails[type eq "work"].value} if a {@code work} element exists, otherwise
     *     ADD {@code {type=work, value=x}}, merged with the following typed names of the same
     *     element</td><td>REMOVE {@code emails[type eq "work"]}, or
     *     {@code addresses[type eq "work"].locality} with explicit sub-attribute</td>
     *     <td>REMOVE {@code emails[type eq "work" and value eq "x"]} (with {@code .locality} for an
     *     explicit sub-attribute)</td></tr>
     * <tr><td>{@code members.value} (multi-valued complex)</td><td>ADD {@code {value=x}}…</td>
     *     <td>REPLACE {@code {value=x}}…</td><td>REMOVE</td><td>REMOVE {@code members[value eq "x" or …]}</td></tr>
     * <tr><td>{@code emails} (complex, JSON object strings)</td><td>ADD parsed</td><td>REPLACE parsed</td>
     *     <td>REMOVE</td><td>multi-valued: REMOVE {@code emails[(<eq of each scalar sub-attribute>) or …]};
     *     single-valued: <b>cur</b></td></tr>
     * </table>
     *
     * <p>The translation simulates the update: it keeps a working copy of {@code current} and
     * applies each produced modification with {@link ModificationApplier} before it translates
     * the next flat modification. Two upserts of an absent {@code emails@work} therefore give
     * one ADD and one REPLACE, and a DELETE after a REPLACE tests the new value. <b>cur</b>
     * comparisons use {@link FilterEvaluator}, so {@code "true"} matches {@link Boolean#TRUE}.
     *
     * @param objectType    the object type
     * @param modifications the flat modifications, in order
     * @param current       the current object with (at least) the attributes of
     *                      {@link #requiredAttributes}; {@code null} if none are required
     * @return the structured modifications, in order
     * @throws ConnectorException       {@link ErrorCode#INVALID_REQUEST} for invalid names or
     *                                  values; errors of the simulation
     *                                  ({@link ModificationApplier#apply})
     * @throws IllegalArgumentException if current values are required and {@code current} is {@code null}
     */
    public List<Modification> toStructuredModifications(@Nullable String objectType,
                                                        List<FlatModification> modifications,
                                                        @Nullable ConnectorObject current) throws ConnectorException {
        ObjectClassInfo oc = objectClass(objectType);
        List<Resolved> resolved = new ArrayList<>(modifications.size());
        Set<String> required = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (FlatModification m : modifications) {
            Resolved r = resolve(oc, m.name());
            resolved.add(r);
            if (needsCurrent(r, m)) {
                required.add(r.attribute());
            }
        }
        if (current == null && !required.isEmpty()) {
            throw new IllegalArgumentException("the update needs the current values of " + required);
        }
        ConnectorObject working = current != null ? current : new ConnectorObject(objectType, WORKING_COPY, List.of());
        boolean[] consumed = new boolean[modifications.size()];
        List<Modification> result = new ArrayList<>();
        for (int i = 0; i < modifications.size(); i++) {
            if (consumed[i]) {
                continue;
            }
            List<Modification> produced;
            try {
                produced = translate(i, resolved, modifications, consumed, working, oc);
            } catch (IllegalArgumentException e) {
                throw invalid("invalid modification of " + modifications.get(i).name() + ": " + e.getMessage());
            }
            if (!produced.isEmpty()) {
                working = ModificationApplier.apply(working, produced, oc);
                result.addAll(produced);
            }
        }
        return result;
    }

    private List<Modification> translate(int index, List<Resolved> resolved, List<FlatModification> modifications,
                                         boolean[] consumed, ConnectorObject working, @Nullable ObjectClassInfo oc)
            throws ConnectorException {
        Resolved r = resolved.get(index);
        FlatModification m = modifications.get(index);
        FlatModification.Operation op = m.operation();
        List<Object> values = hinted(r, m.values());
        String attr = r.attribute();
        return switch (r.kind()) {
            case SCALAR_SINGLE, SCALAR_MULTI, COMPLEX_SINGLE, COMPLEX_MULTI -> {
                boolean complex = r.kind() == Kind.COMPLEX_SINGLE || r.kind() == Kind.COMPLEX_MULTI;
                List<Object> v = complex ? complexValues(r, values) : values;
                AttributePath path = AttributePath.of(attr);
                if (v.isEmpty()) {
                    yield List.of(remove(path));
                }
                if (op != FlatModification.Operation.DELETE) {
                    yield List.of(new Modification(operation(op), path, v));
                }
                yield switch (r.kind()) {
                    case SCALAR_SINGLE -> matches(working, oc, anyOf(v, x -> new SearchFilter.Equals(attr, x)))
                            ? List.of(remove(path)) : List.of();
                    case COMPLEX_SINGLE -> matches(working, oc, anyOf(v, x ->
                            new SearchFilter.ElementMatch(attr, terms((ComplexValue) x))))
                            ? List.of(remove(path)) : List.of();
                    default -> List.of(Modification.removeValues(attr, v.toArray()));
                };
            }
            case SUB_SINGLE -> {
                String sub = r.sub();
                AttributePath path = AttributePath.of(attr, sub);
                if (values.isEmpty()) {
                    yield List.of(remove(path));
                }
                if (op != FlatModification.Operation.DELETE) {
                    yield List.of(new Modification(operation(op), path, values));
                }
                yield matches(working, oc, anyOf(values, x -> new SearchFilter.Equals(attr + "." + sub, x)))
                        ? List.of(remove(path)) : List.of();
            }
            case SUB_MULTI -> {
                String sub = r.sub();
                if (values.isEmpty()) {
                    yield List.of(remove(AttributePath.of(attr)));
                }
                if (op == FlatModification.Operation.DELETE) {
                    yield List.of(remove(new AttributePath(attr, anyOf(values, x -> new SearchFilter.Equals(sub, x)),
                            null)));
                }
                List<Object> elements = new ArrayList<>(values.size());
                values.forEach(x -> elements.add(ComplexValue.of(sub, x)));
                yield List.of(new Modification(operation(op), AttributePath.of(attr), elements));
            }
            case TYPED -> typed(index, resolved, modifications, consumed, working, oc, values);
        };
    }

    private List<Modification> typed(int index, List<Resolved> resolved, List<FlatModification> modifications,
                                     boolean[] consumed, ConnectorObject working, @Nullable ObjectClassInfo oc,
                                     List<Object> values) throws ConnectorException {
        Resolved r = resolved.get(index);
        FlatModification.Operation op = modifications.get(index).operation();
        if (values.size() > 1) {
            throw singleValuedTyped(r);
        }
        String attr = r.attribute();
        String type = r.type();
        String sub = r.sub();
        String explicitSub = r.explicitSub() ? sub : null;
        SearchFilter typeIs = new SearchFilter.Equals(TYPE, type);
        if (values.isEmpty()) {
            return List.of(remove(new AttributePath(attr, typeIs, explicitSub)));
        }
        Object x = values.getFirst();
        if (op == FlatModification.Operation.DELETE) {
            SearchFilter selector = new SearchFilter.And(List.of(typeIs, new SearchFilter.Equals(sub, x)));
            return List.of(remove(new AttributePath(attr, selector, explicitSub)));
        }
        if (matches(working, oc, new SearchFilter.ElementMatch(attr, typeIs))) {
            return List.of(new Modification(Modification.Operation.REPLACE, new AttributePath(attr, typeIs, sub),
                    List.of(x)));
        }
        ComplexValue element = ComplexValue.of(TYPE, type, sub, x);
        for (int j = index + 1; j < modifications.size(); j++) {
            if (consumed[j]) {
                continue;
            }
            Resolved other = resolved.get(j);
            if (!other.attribute().equalsIgnoreCase(attr)) {
                continue;
            }
            FlatModification m = modifications.get(j);
            if (other.kind() != Kind.TYPED || !other.type().equalsIgnoreCase(type)
                    || m.operation() == FlatModification.Operation.DELETE || m.values().size() != 1
                    || element.attribute(other.sub()).isPresent()) {
                break;
            }
            element = element.with(other.sub(), hinted(other, m.values()));
            consumed[j] = true;
        }
        return List.of(new Modification(Modification.Operation.ADD, AttributePath.of(attr), List.of(element)));
    }

    private static Modification.Operation operation(FlatModification.Operation op) {
        return op == FlatModification.Operation.ADD ? Modification.Operation.ADD : Modification.Operation.REPLACE;
    }

    private static Modification remove(AttributePath path) {
        return new Modification(Modification.Operation.REMOVE, path, List.of());
    }

    private interface TermFactory {
        SearchFilter create(Object value);
    }

    private static SearchFilter anyOf(List<Object> values, TermFactory factory) {
        List<SearchFilter> terms = new ArrayList<>(values.size());
        values.forEach(v -> terms.add(factory.create(v)));
        return terms.size() == 1 ? terms.getFirst() : new SearchFilter.Or(terms);
    }

    private static SearchFilter terms(ComplexValue value) {
        List<SearchFilter> terms = new ArrayList<>();
        for (Attribute sub : value.attributes()) {
            for (Object v : sub.values()) {
                if (!(v instanceof ComplexValue)) {
                    terms.add(new SearchFilter.Equals(sub.name(), v));
                }
            }
        }
        if (terms.isEmpty()) {
            throw new IllegalArgumentException("empty complex values cannot be selected");
        }
        return terms.size() == 1 ? terms.getFirst() : new SearchFilter.And(terms);
    }

    private static boolean matches(ConnectorObject working, @Nullable ObjectClassInfo oc, SearchFilter filter) {
        return FilterEvaluator.matches(filter, working, oc);
    }

    // ---------------------------------------------------------------- search

    /**
     * Translates a filter whose leaves hold flat names into a structured filter. Typed names
     * become element filters ({@code emails@work eq "x"} →
     * {@code emails[type eq "work" and value eq "x"]}), {@code attr.sub} stays a sub-attribute
     * path, aliases are resolved and hinted values converted. An
     * {@link SearchFilter.ElementMatch} on a typed name gets the type condition added. Opaque
     * names (see the class description) stay unchanged.
     *
     * @param objectType the object type
     * @param filter     the flat filter
     * @return the structured filter
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for invalid names or hinted values
     */
    public SearchFilter toStructured(@Nullable String objectType, SearchFilter filter) throws ConnectorException {
        return filter(objectClass(objectType), Objects.requireNonNull(filter, "filter"));
    }

    private SearchFilter filter(@Nullable ObjectClassInfo oc, SearchFilter f) throws ConnectorException {
        return switch (f) {
            case SearchFilter.And and -> new SearchFilter.And(filters(oc, and.filters()));
            case SearchFilter.Or or -> new SearchFilter.Or(filters(oc, or.filters()));
            case SearchFilter.Not not -> new SearchFilter.Not(filter(oc, not.filter()));
            case SearchFilter.ElementMatch em -> elementMatch(oc, em);
            case SearchFilter.Equals eq -> leaf(oc, eq.attribute(), eq.value(),
                    (a, v) -> new SearchFilter.Equals(a, Objects.requireNonNull(v)));
            case SearchFilter.NotEquals ne -> leaf(oc, ne.attribute(), ne.value(),
                    (a, v) -> new SearchFilter.NotEquals(a, Objects.requireNonNull(v)));
            case SearchFilter.GreaterThan gt -> leaf(oc, gt.attribute(), gt.value(),
                    (a, v) -> new SearchFilter.GreaterThan(a, Objects.requireNonNull(v)));
            case SearchFilter.GreaterOrEqual ge -> leaf(oc, ge.attribute(), ge.value(),
                    (a, v) -> new SearchFilter.GreaterOrEqual(a, Objects.requireNonNull(v)));
            case SearchFilter.LessThan lt -> leaf(oc, lt.attribute(), lt.value(),
                    (a, v) -> new SearchFilter.LessThan(a, Objects.requireNonNull(v)));
            case SearchFilter.LessOrEqual le -> leaf(oc, le.attribute(), le.value(),
                    (a, v) -> new SearchFilter.LessOrEqual(a, Objects.requireNonNull(v)));
            case SearchFilter.Present p -> leaf(oc, p.attribute(), null, (a, v) -> new SearchFilter.Present(a));
            case SearchFilter.Substring s -> leaf(oc, s.attribute(), null,
                    (a, v) -> new SearchFilter.Substring(a, s.initial(), s.any(), s.fin()));
            case SearchFilter.Approx ap -> leaf(oc, ap.attribute(), null,
                    (a, v) -> new SearchFilter.Approx(a, ap.value()));
        };
    }

    private List<SearchFilter> filters(@Nullable ObjectClassInfo oc, List<SearchFilter> filters)
            throws ConnectorException {
        List<SearchFilter> result = new ArrayList<>(filters.size());
        for (SearchFilter f : filters) {
            result.add(filter(oc, f));
        }
        return result;
    }

    private SearchFilter elementMatch(@Nullable ObjectClassInfo oc, SearchFilter.ElementMatch em)
            throws ConnectorException {
        Resolved r = resolve(oc, em.attribute());
        return switch (r.kind()) {
            case TYPED -> new SearchFilter.ElementMatch(r.attribute(),
                    new SearchFilter.And(List.of(new SearchFilter.Equals(TYPE, r.type()), em.condition())));
            case SUB_SINGLE, SUB_MULTI -> throw invalid("element filters need an attribute, not " + em.attribute());
            default -> new SearchFilter.ElementMatch(r.attribute(), em.condition());
        };
    }

    private SearchFilter leaf(@Nullable ObjectClassInfo oc, String name, @Nullable Object value, LeafFactory factory)
            throws ConnectorException {
        Resolved r = resolve(oc, name);
        Object v = value == null ? null : hint(r, value);
        return switch (r.kind()) {
            case TYPED -> new SearchFilter.ElementMatch(r.attribute(), new SearchFilter.And(List.of(
                    new SearchFilter.Equals(TYPE, r.type()), factory.create(r.sub(), v))));
            case SUB_SINGLE, SUB_MULTI -> factory.create(r.attribute() + "." + r.sub(), v);
            default -> factory.create(r.attribute(), v);
        };
    }

    /**
     * Translates requested flat names into structured attributes to get: {@code emails@work} →
     * {@code emails}, {@code name.givenName} → {@code name.givenName}, aliases resolved, hints
     * removed. Pass the same flat names to {@link #toFlat(String, List, Collection)} afterwards.
     *
     * @param objectType the object type
     * @param flatNames  the requested flat names
     * @return the structured names (case-insensitive)
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for invalid names
     */
    public Set<String> toStructuredAttributesToGet(@Nullable String objectType, Collection<String> flatNames)
            throws ConnectorException {
        ObjectClassInfo oc = objectClass(objectType);
        Set<String> result = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String name : flatNames) {
            Resolved r = resolve(oc, name);
            result.add(switch (r.kind()) {
                case SUB_SINGLE, SUB_MULTI -> r.attribute() + "." + r.sub();
                default -> r.attribute();
            });
        }
        return result;
    }

    // ---------------------------------------------------------------- read

    /**
     * Converts structured attributes into flat attributes.
     *
     * <p>With {@code flatNames}, the result holds the values of each requested name under that
     * name (as given, deduplicated): scalars as canonical text, a bare complex attribute as JSON
     * object strings, {@code attr.sub} with the values of all elements not selected by a
     * requested typed name of the same attribute, {@code attr@type[.sub]} with the values of the
     * elements of that type. Without names (empty), default names are used: typed elements as
     * {@code attr@type[.sub]} (the {@code value} sub-attribute without suffix, {@code type}
     * skipped), untyped elements and elements of reference attributes (with {@code $ref}) as
     * {@code attr.sub} with the values aggregated, scalars by name; names matching an alias are
     * returned under the alias. Names without values are omitted.
     *
     * @param objectType the object type
     * @param attributes the structured attributes
     * @param flatNames  the requested flat names (for example CSV columns); empty for default names
     * @return the flat attributes
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for invalid names
     */
    public List<Attribute> toFlat(@Nullable String objectType, List<Attribute> attributes,
                                  Collection<String> flatNames) throws ConnectorException {
        ObjectClassInfo oc = objectClass(objectType);
        if (flatNames.isEmpty()) {
            return defaultNames(oc, attributes);
        }
        Map<String, Resolved> requested = new LinkedHashMap<>();
        Map<String, Set<String>> covered = new HashMap<>();
        for (String name : flatNames) {
            if (requested.containsKey(lower(name))) {
                continue;
            }
            Resolved r = resolve(oc, name);
            requested.put(lower(name), r);
            if (r.kind() == Kind.TYPED) {
                covered.computeIfAbsent(lower(r.attribute()), k -> new HashSet<>()).add(lower(r.type()));
            }
        }
        List<Attribute> result = new ArrayList<>();
        for (Resolved r : requested.values()) {
            Optional<Attribute> source = find(attributes, r.attribute());
            if (source.isEmpty()) {
                continue;
            }
            List<Object> values = new ArrayList<>();
            for (Object v : source.get().values()) {
                switch (r.kind()) {
                    case SCALAR_SINGLE, SCALAR_MULTI, COMPLEX_SINGLE, COMPLEX_MULTI -> values.add(text(v));
                    case SUB_SINGLE, SUB_MULTI -> {
                        if (v instanceof ComplexValue c) {
                            String type = typeOf(c);
                            Set<String> excluded = covered.getOrDefault(lower(r.attribute()), Set.of());
                            if (type == null || !excluded.contains(lower(type))) {
                                addTexts(c, r.sub(), values);
                            }
                        }
                    }
                    case TYPED -> {
                        if (v instanceof ComplexValue c && r.type().equalsIgnoreCase(typeOf(c))) {
                            addTexts(c, r.sub(), values);
                        }
                    }
                }
            }
            if (!values.isEmpty()) {
                result.add(new Attribute(r.text(), values));
            }
        }
        return result;
    }

    private static void addTexts(ComplexValue c, String sub, List<Object> values) {
        c.attribute(sub).ifPresent(a -> a.values().forEach(v -> values.add(text(v))));
    }

    private List<Attribute> defaultNames(@Nullable ObjectClassInfo oc, List<Attribute> attributes) {
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, List<Object>> values = new HashMap<>();
        for (Attribute a : attributes) {
            AttributeInfo info = lookup(oc, a.name());
            boolean untyped = info != null && (!info.multiValued() || info.subAttribute(REF).isPresent());
            FlatName base = parseOrNull(a.name());
            for (Object v : a.values()) {
                if (!(v instanceof ComplexValue c)) {
                    put(names, values, flatName(base, a.name(), null, null), text(v));
                    continue;
                }
                String type = untyped ? null : typeOf(c);
                if (type != null && !FlatName.validType(type)) {
                    type = null;
                }
                for (Attribute sub : c.attributes()) {
                    String name;
                    if (type == null) {
                        name = flatName(base, a.name(), null, sub.name());
                    } else if (sub.hasName(TYPE)) {
                        continue;
                    } else {
                        name = flatName(base, a.name(), type, sub.hasName(VALUE) ? null : sub.name());
                    }
                    for (Object sv : sub.values()) {
                        put(names, values, name, text(sv));
                    }
                }
            }
        }
        List<Attribute> result = new ArrayList<>();
        names.forEach((key, name) -> result.add(new Attribute(name, values.get(key))));
        return result;
    }

    private static void put(Map<String, String> names, Map<String, List<Object>> values, String name, Object value) {
        String key = lower(name);
        names.putIfAbsent(key, name);
        values.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
    }

    private String flatName(@Nullable FlatName base, String attribute, @Nullable String type, @Nullable String sub) {
        if (base != null) {
            try {
                return readName(FlatName.of(base.schema(), base.attribute(), type, sub));
            } catch (IllegalArgumentException e) {
                // a sub-attribute name outside the flat grammar
            }
        }
        return attribute + (type == null ? "" : "@" + type) + (sub == null ? "" : "." + sub);
    }

    private String readName(FlatName name) {
        Alias best = null;
        int bestScore = -1;
        for (Alias alias : aliases) {
            FlatName t = alias.target();
            if (!t.structuredAttribute().equalsIgnoreCase(name.structuredAttribute())
                    || (t.type() != null && !t.type().equalsIgnoreCase(name.type()))
                    || (t.subAttribute() != null && !t.subAttribute().equalsIgnoreCase(name.subAttribute()))) {
                continue;
            }
            int score = (t.type() == null ? 0 : 2) + (t.subAttribute() == null ? 0 : 1);
            if (score > bestScore) {
                best = alias;
                bestScore = score;
            }
        }
        if (best == null) {
            return name.canonicalName();
        }
        FlatName t = best.target();
        return best.name() + (t.type() == null && name.type() != null ? "@" + name.type() : "")
                + (t.subAttribute() == null && name.subAttribute() != null ? "." + name.subAttribute() : "");
    }

    private static Object text(Object value) {
        return switch (value) {
            case SecretValue s -> s;
            case ComplexValue c -> FlatJson.write(c);
            default -> ValueConversion.toText(value);
        };
    }

    // ---------------------------------------------------------------- schema

    /**
     * Derives the flat schema for hosts: per structured attribute {@code attr}; for complex
     * attributes also {@code attr.sub} for each sub-attribute (multi-valued if {@code attr} is)
     * and, for multi-valued complex attributes with canonical {@code type} values (and without
     * {@code $ref}), {@code attr@type} and {@code attr@type.sub} (single-valued); plus an entry
     * per alias whose target is listed. A complex attribute is typed as its {@code value}
     * sub-attribute ({@code STRING} without one). Derived names are not required; their
     * mutability combines that of the attribute and the sub-attribute.
     *
     * @param structured the structured schema
     * @return the flat schema
     */
    public Schema toFlat(Schema structured) {
        List<ObjectClassInfo> classes = new ArrayList<>();
        for (ObjectClassInfo oc : structured.objectClasses()) {
            Map<String, AttributeInfo> out = new LinkedHashMap<>();
            for (AttributeInfo a : oc.attributes()) {
                if (!a.isComplex()) {
                    out.putIfAbsent(lower(a.name()), a);
                    continue;
                }
                Optional<AttributeInfo> value = a.subAttribute(VALUE).filter(s -> !s.isComplex());
                out.putIfAbsent(lower(a.name()), new AttributeInfo(a.name(),
                        value.map(AttributeInfo::type).orElse(AttributeType.STRING), a.multiValued(), a.required(),
                        a.creatable(), a.updatable(), a.readable(), null,
                        value.map(AttributeInfo::canonicalValues).orElse(List.of()),
                        value.map(AttributeInfo::caseExact).orElse(false)));
                for (AttributeInfo s : a.subAttributes()) {
                    String name = a.name() + "." + s.name();
                    out.putIfAbsent(lower(name), derived(a, s, name, a.multiValued() || s.multiValued()));
                }
                Optional<AttributeInfo> type = a.subAttribute(TYPE);
                if (!a.multiValued() || type.isEmpty() || a.subAttribute(REF).isPresent()) {
                    continue;
                }
                for (String t : type.get().canonicalValues()) {
                    if (!FlatName.validType(t)) {
                        continue;
                    }
                    String name = a.name() + "@" + t;
                    out.putIfAbsent(lower(name), derived(a,
                            value.orElse(AttributeInfo.of(VALUE, AttributeType.STRING)), name, false));
                    for (AttributeInfo s : a.subAttributes()) {
                        if (!s.name().equalsIgnoreCase(TYPE) && !s.name().equalsIgnoreCase(VALUE)) {
                            out.putIfAbsent(lower(name + "." + s.name()), derived(a, s, name + "." + s.name(), false));
                        }
                    }
                }
            }
            for (Alias alias : aliases) {
                AttributeInfo target = out.get(lower(alias.target().canonicalName()));
                if (target != null) {
                    out.putIfAbsent(lower(alias.name()), target.withName(alias.name()));
                }
            }
            classes.add(new ObjectClassInfo(oc.name(), new ArrayList<>(out.values())));
        }
        return new Schema(classes);
    }

    private static AttributeInfo derived(AttributeInfo parent, AttributeInfo sub, String name, boolean multiValued) {
        return new AttributeInfo(name, sub.isComplex() ? AttributeType.STRING : sub.type(), multiValued, false,
                parent.creatable() && sub.creatable(), parent.updatable() && sub.updatable(),
                parent.readable() && sub.readable(), null, sub.canonicalValues(), sub.caseExact());
    }

    /**
     * Derives a structured schema from flat names, for targets whose only schema is a list of
     * flat names (such as CSV columns):
     * <ul>
     *   <li>a plain name is a multi-valued attribute of type {@code STRING} ({@code BOOLEAN} with
     *       hint {@code {b}}, {@code DECIMAL} with {@code {n}});</li>
     *   <li>a name in {@code jsonNames} and a typed name {@code a@type[.sub]} make {@code a}
     *       multi-valued complex with the RFC 7643 section 2.4 sub-attributes {@code value},
     *       {@code display}, {@code type} (canonical values: the types of the typed names) and
     *       {@code primary} (boolean), plus the sub-attributes of the names;</li>
     *   <li>{@code a.b} adds {@code b} to a multi-valued complex {@code a} as above, otherwise
     *       makes {@code a} single-valued complex.</li>
     * </ul>
     * Schema URI separators are normalized. Names that are no valid flat names and contain no
     * flat syntax character pass as plain names.
     *
     * @param objectType the name of the object class
     * @param flatNames  the flat names
     * @param jsonNames  the names holding JSON object strings
     * @return a schema with one object class
     * @throws IllegalArgumentException for invalid names, or a plain name {@code a} that is not in
     *                                  {@code jsonNames} together with
     *                                  {@code a.b} or {@code a@type}
     */
    public static Schema deriveSchema(String objectType, Collection<String> flatNames, Collection<String> jsonNames) {
        Set<String> json = new HashSet<>();
        for (String name : jsonNames) {
            FlatName n = FlatName.parse(name);
            if (n.isTyped() || n.subAttribute() != null) {
                throw new IllegalArgumentException("not an attribute name: '" + name + "'");
            }
            json.add(lower(n.structuredAttribute()));
        }
        List<FlatName> parsed = new ArrayList<>();
        Set<String> multiComplex = new HashSet<>(json);
        for (String name : flatNames) {
            FlatName n = parseOrNull(name);
            if (n == null && !opaque(name)) {
                FlatName.parse(name);
            }
            parsed.add(n);
            if (n != null && n.isTyped()) {
                multiComplex.add(lower(n.structuredAttribute()));
            }
        }
        Map<String, DerivedAttribute> attributes = new LinkedHashMap<>();
        int i = 0;
        for (String text : flatNames) {
            FlatName n = parsed.get(i++);
            if (n == null) {
                derivedAttribute(attributes, text, text, DerivedKind.PLAIN);
                continue;
            }
            String attr = n.structuredAttribute();
            boolean multi = multiComplex.contains(lower(attr));
            if (!n.isTyped() && n.subAttribute() == null) {
                if (multi && !json.contains(lower(attr))) {
                    throw new IllegalArgumentException("flat name '" + text + "' conflicts with the typed names of "
                            + attr + "; declare it as JSON name");
                }
                DerivedAttribute d = derivedAttribute(attributes, text, attr, multi ? DerivedKind.MULTI : DerivedKind.PLAIN);
                if (!multi && d.hint == null) {
                    d.hint = n.hint();
                }
                continue;
            }
            DerivedAttribute d = derivedAttribute(attributes, text, attr, multi ? DerivedKind.MULTI : DerivedKind.SINGLE);
            if (n.isTyped()) {
                d.types.add(n.type());
            }
            String sub = Objects.requireNonNull(n.valueSubAttribute());
            d.subs.putIfAbsent(lower(sub), AttributeInfo.of(sub, type(n.hint())));
        }
        List<AttributeInfo> infos = new ArrayList<>();
        for (DerivedAttribute d : attributes.values()) {
            infos.add(switch (d.kind) {
                case PLAIN -> new AttributeInfo(d.name, type(d.hint), true, false, true, true, true);
                case SINGLE -> AttributeInfo.complex(d.name, d.subs.values().toArray(AttributeInfo[]::new));
                case MULTI -> multiValuedComplex(d);
            });
        }
        return Schema.of(ObjectClassInfo.of(objectType, infos.toArray(AttributeInfo[]::new)));
    }

    private enum DerivedKind { PLAIN, SINGLE, MULTI }

    private static final class DerivedAttribute {
        private final String name;
        private final DerivedKind kind;
        private final String firstName;
        private FlatName.@Nullable Hint hint;
        private final Map<String, AttributeInfo> subs = new LinkedHashMap<>();
        private final Set<String> types = new LinkedHashSet<>();

        private DerivedAttribute(String name, DerivedKind kind, String firstName) {
            this.name = name;
            this.kind = kind;
            this.firstName = firstName;
        }
    }

    private static DerivedAttribute derivedAttribute(Map<String, DerivedAttribute> attributes, String text,
                                                     String name, DerivedKind kind) {
        DerivedAttribute d = attributes.computeIfAbsent(lower(name), k -> new DerivedAttribute(name, kind, text));
        if (d.kind != kind) {
            throw new IllegalArgumentException("flat name '" + text + "' conflicts with '" + d.firstName + "'");
        }
        return d;
    }

    private static AttributeInfo multiValuedComplex(DerivedAttribute d) {
        Map<String, AttributeInfo> subs = new LinkedHashMap<>();
        subs.put(VALUE, AttributeInfo.of(VALUE, AttributeType.STRING));
        subs.put("display", AttributeInfo.of("display", AttributeType.STRING));
        subs.put(TYPE, AttributeInfo.of(TYPE, AttributeType.STRING));
        subs.put("primary", AttributeInfo.of("primary", AttributeType.BOOLEAN));
        d.subs.forEach((key, info) -> {
            if (!subs.containsKey(key) || info.type() != AttributeType.STRING) {
                subs.put(key, info);
            }
        });
        subs.computeIfPresent(TYPE, (k, info) -> d.types.isEmpty() ? info
                : info.withCanonicalValues(d.types.toArray(String[]::new)));
        return AttributeInfo.complex(d.name, subs.values().toArray(AttributeInfo[]::new)).asMultiValued();
    }

    private static AttributeType type(FlatName.@Nullable Hint hint) {
        if (hint == null) {
            return AttributeType.STRING;
        }
        return switch (hint) {
            case BOOLEAN -> AttributeType.BOOLEAN;
            case NUMBER -> AttributeType.DECIMAL;
            case STRING -> AttributeType.STRING;
        };
    }

    // ---------------------------------------------------------------- resolution

    private @Nullable ObjectClassInfo objectClass(@Nullable String objectType) {
        if (schema == null) {
            return null;
        }
        if (objectType != null) {
            return schema.objectClass(objectType).orElse(null);
        }
        return schema.objectClasses().size() == 1 ? schema.objectClasses().getFirst() : null;
    }

    private static @Nullable AttributeInfo lookup(@Nullable ObjectClassInfo oc, String name) {
        return oc == null ? null : oc.attribute(name).orElse(null);
    }

    private static Predicate<String> knownSchemas(@Nullable ObjectClassInfo oc) {
        if (oc == null) {
            return s -> false;
        }
        Set<String> uris = new HashSet<>();
        for (AttributeInfo a : oc.attributes()) {
            int colon = a.name().lastIndexOf(':');
            if (colon > 0) {
                uris.add(lower(a.name().substring(0, colon)));
            }
        }
        return s -> uris.contains(lower(s));
    }

    private static boolean opaque(String name) {
        for (int i = 0; i < name.length(); i++) {
            if (FLAT_SYNTAX.indexOf(name.charAt(i)) >= 0) {
                return false;
            }
        }
        return !name.isBlank();
    }

    private static @Nullable FlatName parseOrNull(String name) {
        try {
            return FlatName.parse(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Resolved resolve(@Nullable ObjectClassInfo oc, String text) throws ConnectorException {
        FlatName n;
        try {
            n = FlatName.parse(text, knownSchemas(oc));
        } catch (IllegalArgumentException e) {
            if (!opaque(text)) {
                throw invalid(e.getMessage());
            }
            AttributeInfo info = lookup(oc, text);
            Kind kind = info == null ? Kind.SCALAR_MULTI : bareKind(info);
            return new Resolved(text, null, kind, info == null ? text : info.name(), info);
        }
        n = applyAlias(text, n);
        AttributeInfo info = lookup(oc, n.structuredAttribute());
        String attribute = info == null ? n.structuredAttribute() : info.name();
        boolean json = jsonAttributes.contains(lower(attribute));
        Kind kind;
        if (n.isTyped()) {
            if (info != null && !(info.isComplex() && info.multiValued())) {
                throw invalid("typed name " + text + " needs a multi-valued complex attribute");
            }
            kind = Kind.TYPED;
        } else if (n.subAttribute() != null) {
            if (info != null && !info.isComplex()) {
                throw invalid("attribute of " + text + " is not complex");
            }
            kind = (info == null ? json : info.multiValued()) ? Kind.SUB_MULTI : Kind.SUB_SINGLE;
        } else if (info == null) {
            kind = json ? Kind.COMPLEX_MULTI : Kind.SCALAR_MULTI;
        } else {
            kind = bareKind(info);
        }
        return new Resolved(text, n, kind, attribute, info);
    }

    private static Kind bareKind(AttributeInfo info) {
        if (info.isComplex()) {
            return info.multiValued() ? Kind.COMPLEX_MULTI : Kind.COMPLEX_SINGLE;
        }
        return info.multiValued() ? Kind.SCALAR_MULTI : Kind.SCALAR_SINGLE;
    }

    private FlatName applyAlias(String text, FlatName name) throws ConnectorException {
        if (name.schema() != null) {
            return name;
        }
        for (Alias alias : aliases) {
            if (!alias.name().equalsIgnoreCase(name.attribute())) {
                continue;
            }
            FlatName t = alias.target();
            if ((name.isTyped() && t.isTyped()) || (name.subAttribute() != null && t.subAttribute() != null)) {
                throw invalid("flat name " + text + " cannot be combined with alias target " + t);
            }
            String type = name.isTyped() ? name.type() : t.type();
            String sub = name.subAttribute() != null ? name.subAttribute() : t.subAttribute();
            try {
                return FlatName.of(t.schema(), t.attribute(), type, sub)
                        .withHint(name.hint() != null ? name.hint() : t.hint());
            } catch (IllegalArgumentException e) {
                throw invalid(e.getMessage());
            }
        }
        return name;
    }

    private static Optional<Attribute> find(List<Attribute> attributes, String name) {
        return attributes.stream().filter(a -> a.hasName(name)).findFirst();
    }

    private static @Nullable String typeOf(ComplexValue c) {
        return c.first(TYPE).filter(String.class::isInstance).map(String.class::cast).orElse(null);
    }

    // ---------------------------------------------------------------- hints

    private static List<Object> hinted(Resolved r, List<Object> values) throws ConnectorException {
        if (r.hint() == null) {
            return values;
        }
        List<Object> result = new ArrayList<>(values.size());
        for (Object v : values) {
            result.add(hint(r, v));
        }
        return result;
    }

    private static Object hint(Resolved r, Object value) throws ConnectorException {
        FlatName.Hint hint = r.hint();
        if (hint == null || value instanceof ComplexValue) {
            return value;
        }
        return switch (hint) {
            case BOOLEAN -> {
                if (value instanceof Boolean) {
                    yield value;
                }
                String s = value instanceof String str ? str.strip() : "";
                if (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false")) {
                    yield Boolean.valueOf(s);
                }
                throw invalid("attribute " + r.text() + " requires boolean values");
            }
            case NUMBER -> number(r, value);
            case STRING -> value instanceof SecretValue ? value : ValueConversion.toText(value);
        };
    }

    private static Object number(Resolved r, Object value) throws ConnectorException {
        BigDecimal d;
        try {
            d = switch (value) {
                case Integer i -> BigDecimal.valueOf(i);
                case Long l -> BigDecimal.valueOf(l);
                case BigDecimal b -> b;
                case String s -> new BigDecimal(s.strip());
                default -> throw new NumberFormatException();
            };
        } catch (NumberFormatException e) {
            throw invalid("attribute " + r.text() + " requires numeric values");
        }
        try {
            return d.longValueExact();
        } catch (ArithmeticException e) {
            return d;
        }
    }

    private static ConnectorException invalid(@Nullable String message) {
        return new ConnectorException(ErrorCode.INVALID_REQUEST, message);
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
