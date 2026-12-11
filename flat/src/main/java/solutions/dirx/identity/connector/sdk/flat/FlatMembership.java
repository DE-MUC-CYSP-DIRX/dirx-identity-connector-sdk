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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;

/**
 * Membership kept at the member, as DirX Identity does by default: a flat attribute of the member
 * such as {@code memberOf} lists the identifiers of its groups, but the target stores the
 * membership at the group, for example in {@code members}. This class turns the values written to
 * the member attribute into updates of the groups; the host sends them after it has created or
 * updated the member.
 *
 * <p>{@value #MEMBERSHIPS} declares the member attributes, one entry
 * {@code memberAttribute=GroupObjectType/groupFlatName} each, for example
 * {@code memberOf=Group/members.value}. The entry applies to every object type. The host removes
 * the member attribute from the request of the member (see {@link #isMembership}) and sends one
 * update per group with ADD or DELETE of the member's identifier on {@code groupFlatName}.
 * Mappings that write the group attribute directly on the group need no entry.
 *
 * <p>Reading the member attribute is not covered: if the target reports the groups at the member
 * (SCIM {@code groups}), read them through {@link FlatProjection#ATTRIBUTE_ALIASES}, for example
 * {@code memberOf=groups.value}. REPLACE and DELETE without values need the current values; if
 * the host cannot read them, REPLACE only adds.
 *
 * <p>Instances are immutable and thread-safe.
 */
public final class FlatMembership {

    /**
     * Configuration property with member attributes {@code memberAttribute=GroupObjectType/groupFlatName},
     * for example {@code memberOf=Group/members.value}. Multi-valued; each value may also hold a
     * comma-separated list.
     */
    public static final String MEMBERSHIPS = "flat.memberships";

    private static final FlatMembership NONE = new FlatMembership(Map.of());

    /**
     * An update of one group.
     *
     * @param objectType    the object type of the group
     * @param group         the identifier of the group
     * @param modifications ADD or DELETE of the member's identifier on the group attribute
     */
    public record GroupUpdate(String objectType, Identifier group, List<FlatModification> modifications) {

        /** Validates and copies the components. */
        public GroupUpdate {
            Objects.requireNonNull(objectType, "objectType");
            Objects.requireNonNull(group, "group");
            modifications = List.copyOf(modifications);
        }
    }

    private record Target(String attribute, String objectType, String groupAttribute) {
    }

    private final Map<String, Target> targets;

    private FlatMembership(Map<String, Target> targets) {
        this.targets = Map.copyOf(targets);
    }

    /**
     * Creates the memberships of a configuration.
     *
     * @param configuration the configuration with {@value #MEMBERSHIPS}
     * @return the memberships, possibly none
     * @throws ConnectorException {@link ErrorCode#CONFIGURATION} if an entry is invalid
     */
    public static FlatMembership create(ConnectorConfiguration configuration) throws ConnectorException {
        Objects.requireNonNull(configuration, "configuration");
        Map<String, Target> targets = new LinkedHashMap<>();
        for (String value : configuration.getList(MEMBERSHIPS)) {
            for (String part : value.split(",")) {
                if (!part.isBlank()) {
                    Target t = parse(part.strip());
                    if (targets.putIfAbsent(lower(t.attribute()), t) != null) {
                        throw configuration("duplicate member attribute '" + t.attribute() + "'");
                    }
                }
            }
        }
        return targets.isEmpty() ? NONE : new FlatMembership(targets);
    }

    private static Target parse(String entry) throws ConnectorException {
        int eq = entry.indexOf('=');
        int slash = entry.indexOf('/', Math.max(eq, 0));
        String attribute = eq < 0 ? "" : entry.substring(0, eq).strip();
        String objectType = eq < 0 || slash < 0 ? "" : entry.substring(eq + 1, slash).strip();
        String groupAttribute = slash < 0 ? "" : entry.substring(slash + 1).strip();
        if (attribute.isEmpty() || objectType.isEmpty() || groupAttribute.isEmpty()) {
            throw configuration("entries must have the form memberAttribute=GroupObjectType/groupFlatName: '"
                    + entry + "'");
        }
        try {
            FlatName a = FlatName.parse(attribute);
            if (a.schema() != null || a.isTyped() || a.subAttribute() != null || a.hint() != null) {
                throw configuration("a member attribute must be a simple name: '" + attribute + "'");
            }
            FlatName.parse(groupAttribute);
        } catch (IllegalArgumentException e) {
            throw configuration(e.getMessage());
        }
        return new Target(attribute, objectType, groupAttribute);
    }

    private static ConnectorException configuration(@Nullable String message) {
        return new ConnectorException(ErrorCode.CONFIGURATION, "invalid property " + MEMBERSHIPS + ": " + message);
    }

    /** {@return memberships without member attributes} */
    public static FlatMembership none() {
        return NONE;
    }

    /** {@return {@code true} if no member attribute is configured} */
    public boolean isEmpty() {
        return targets.isEmpty();
    }

    /**
     * Tells whether a flat attribute is a member attribute (case-insensitive). The host must not
     * send it with the member.
     *
     * @param flatName the flat attribute name
     * @return {@code true} for a configured member attribute
     */
    public boolean isMembership(String flatName) {
        return targets.containsKey(lower(flatName));
    }

    /**
     * Returns the group updates for a created member: ADD of the member for each value of a
     * member attribute.
     *
     * @param member     the identifier of the created member
     * @param attributes the flat attributes of the create request; others are ignored
     * @return the updates, one per group, in the order of the values
     */
    public List<GroupUpdate> forCreate(Identifier member, List<Attribute> attributes) {
        Objects.requireNonNull(member, "member");
        List<FlatModification> adds = new ArrayList<>();
        for (Attribute a : attributes) {
            if (isMembership(a.name()) && !a.values().isEmpty()) {
                adds.add(new FlatModification(FlatModification.Operation.ADD, a.name(), a.values()));
            }
        }
        return forUpdate(member, adds, List.of());
    }

    /**
     * Returns the member attributes whose current values {@link #forUpdate} needs: those of
     * REPLACE and of DELETE without values.
     *
     * @param modifications the flat modifications of the member; others are ignored
     * @return the flat names (case-insensitive), possibly empty
     */
    public Set<String> requiredAttributes(List<FlatModification> modifications) {
        Set<String> result = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (FlatModification m : modifications) {
            if (isMembership(m.name()) && (m.operation() == FlatModification.Operation.REPLACE
                    || m.operation() == FlatModification.Operation.DELETE && m.values().isEmpty())) {
                result.add(m.name());
            }
        }
        return result;
    }

    /**
     * Returns the group updates for modifications of the member attributes.
     *
     * <ul>
     *   <li>ADD x: ADD of the member to group x.</li>
     *   <li>DELETE x: DELETE of the member from group x.</li>
     *   <li>REPLACE x…: DELETE from the current groups that are not listed, ADD to the listed
     *       groups that are not current.</li>
     *   <li>DELETE or REPLACE without values: DELETE from all current groups.</li>
     * </ul>
     *
     * <p>The modifications are applied in order; a later change of the same group wins.
     *
     * @param member        the identifier of the member, after a rename the new one
     * @param modifications the flat modifications of the member; others are ignored
     * @param current       the current flat attributes of the member with those of
     *                      {@link #requiredAttributes}; missing attributes count as empty
     * @return the updates, one per group, in the order of the first change of the group
     */
    public List<GroupUpdate> forUpdate(Identifier member, List<FlatModification> modifications,
                                       List<Attribute> current) {
        Objects.requireNonNull(member, "member");
        Map<String, Map<String, Boolean>> changes = new LinkedHashMap<>();
        Map<String, Set<String>> states = new LinkedHashMap<>();
        for (FlatModification m : modifications) {
            Target t = targets.get(lower(m.name()));
            if (t == null) {
                continue;
            }
            Map<String, Boolean> change = changes.computeIfAbsent(lower(t.attribute()), k -> new LinkedHashMap<>());
            Set<String> state = states.computeIfAbsent(lower(t.attribute()), k -> currentGroups(t, current));
            List<String> values = m.values().stream().map(String::valueOf).toList();
            switch (m.operation()) {
                case ADD -> values.forEach(g -> {
                    change.put(g, true);
                    state.add(g);
                });
                case DELETE -> {
                    if (values.isEmpty()) {
                        replace(state, change, List.of());
                    } else {
                        values.forEach(g -> {
                            change.put(g, false);
                            state.remove(g);
                        });
                    }
                }
                case REPLACE -> replace(state, change, values);
            }
        }
        String value = member.value();
        List<GroupUpdate> result = new ArrayList<>();
        for (Map.Entry<String, Map<String, Boolean>> e : changes.entrySet()) {
            Target t = targets.get(e.getKey());
            for (Map.Entry<String, Boolean> c : e.getValue().entrySet()) {
                FlatModification m = c.getValue()
                        ? FlatModification.add(t.groupAttribute(), value)
                        : FlatModification.delete(t.groupAttribute(), value);
                result.add(new GroupUpdate(t.objectType(), Identifier.of(c.getKey()), List.of(m)));
            }
        }
        return result;
    }

    private static void replace(Set<String> state, Map<String, Boolean> change, List<String> values) {
        for (String g : List.copyOf(state)) {
            if (!values.contains(g)) {
                change.put(g, false);
                state.remove(g);
            }
        }
        for (String g : values) {
            if (state.add(g)) {
                change.put(g, true);
            }
        }
    }

    private static Set<String> currentGroups(Target t, List<Attribute> current) {
        Set<String> result = new LinkedHashSet<>();
        for (Attribute a : current) {
            if (a.name().equalsIgnoreCase(t.attribute())) {
                a.values().forEach(v -> result.add(String.valueOf(v)));
            }
        }
        return result;
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
