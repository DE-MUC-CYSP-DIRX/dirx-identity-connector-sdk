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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.ModificationApplier;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.ValueConversion;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * User-side group membership. {@code groups} of a User is read-only (RFC 7643, section 4.1.2),
 * so modifications of {@code groups} are sent as {@code PATCH} of the {@code members} of every
 * changed group: {@code add} of {@code [{"value": userId}]}, or {@code remove} of
 * {@code members[value eq "userId"]}. Supported are ADD and REPLACE of {@code groups} with
 * {@code ComplexValue{value=<groupId>}} or group ids, REMOVE of {@code groups}, and REMOVE of
 * {@code groups[value eq "<groupId>" or …]}. The changes are not atomic across groups; a failure
 * reports the groups that were and were not changed.
 */
final class ScimMembership {

    /** The read-only membership attribute of the core User schema. */
    static final String GROUPS = "groups";

    /**
     * The membership view of {@code groups}: writable, multi-valued, complex. The reported schema
     * keeps {@code groups} read-only.
     */
    private static final ObjectClassInfo VIEW = ObjectClassInfo.of("User", AttributeInfo.complex(GROUPS,
                    AttributeInfo.of("value", AttributeType.STRING),
                    AttributeInfo.of("display", AttributeType.STRING),
                    AttributeInfo.of("type", AttributeType.STRING))
            .asMultiValued());

    /** Sends a request with a JSON body. */
    @FunctionalInterface
    interface Sender {
        /**
         * Sends a request.
         *
         * @param method the HTTP method
         * @param path   the path relative to the base URL
         * @param body   the body
         * @throws ConnectorException if the request failed
         */
        void send(String method, String path, JsonNode body) throws ConnectorException;
    }

    /** Loads the ids of the groups the user is a member of. */
    @FunctionalInterface
    interface CurrentGroups {
        /**
         * Loads the current groups.
         *
         * @return the group ids
         * @throws ConnectorException if the user cannot be read
         */
        Set<String> load() throws ConnectorException;
    }

    /**
     * The groups to add the user to and to remove it from.
     *
     * @param add    the group ids to add the user to
     * @param remove the group ids to remove the user from
     */
    record Change(Set<String> add, Set<String> remove) {
        Change {
            add = Set.copyOf(add);
            remove = Set.copyOf(remove);
        }

        boolean isEmpty() {
            return add.isEmpty() && remove.isEmpty();
        }
    }

    private ScimMembership() {
    }

    /**
     * Tells whether a resolved path targets the membership attribute.
     *
     * @param path the resolved path
     * @return {@code true} for {@code groups}, with or without selector or sub-attribute
     */
    static boolean isMembership(AttributePath path) {
        return path.attribute().equalsIgnoreCase(GROUPS);
    }

    /**
     * Computes the membership change of modifications. The current groups are loaded only for
     * REPLACE and REMOVE.
     *
     * @param modifications the membership modifications with resolved paths, in order
     * @param current       loads the current groups of the user
     * @return the change
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for unsupported modifications,
     *                            or if the current groups cannot be loaded
     */
    static Change change(List<Modification> modifications, CurrentGroups current) throws ConnectorException {
        for (Modification m : modifications) {
            check(m);
        }
        boolean needsCurrent = modifications.stream().anyMatch(m -> m.operation() != Modification.Operation.ADD);
        Set<String> before = needsCurrent ? current.load() : Set.of();
        List<Object> elements = new ArrayList<>();
        before.forEach(id -> elements.add(ComplexValue.of("value", id)));
        ConnectorObject object = new ConnectorObject("User", Identifier.of("user"),
                elements.isEmpty() ? List.of() : List.of(new Attribute(GROUPS, elements)));
        ConnectorObject result = ModificationApplier.apply(object, modifications, VIEW);
        Set<String> after = new LinkedHashSet<>();
        for (Object v : result.attribute(GROUPS).map(Attribute::values).orElse(List.of())) {
            after.add(groupId(v));
        }
        Set<String> add = new LinkedHashSet<>(after);
        add.removeAll(before);
        Set<String> remove = new LinkedHashSet<>(before);
        remove.removeAll(after);
        return new Change(add, remove);
    }

    private static void check(Modification m) throws ConnectorException {
        AttributePath path = m.path();
        boolean supported = !path.hasSubAttribute() && switch (m.operation()) {
            case ADD, REPLACE -> !path.hasSelector();
            case REMOVE -> path.selector() == null || isGroupSelector(path.selector());
        };
        if (!supported) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "unsupported membership modification "
                    + m.operation() + " " + path + ": supported are ADD and REPLACE of " + GROUPS + ", REMOVE of "
                    + GROUPS + " and REMOVE of " + GROUPS + "[value eq \"<groupId>\" or …]");
        }
        for (Object v : m.values()) {
            groupId(v);
        }
    }

    private static boolean isGroupSelector(SearchFilter filter) {
        return switch (filter) {
            case SearchFilter.Equals e -> e.attribute().equalsIgnoreCase("value");
            case SearchFilter.Or or -> or.filters().stream().allMatch(ScimMembership::isGroupSelector);
            default -> false;
        };
    }

    private static String groupId(Object value) throws ConnectorException {
        Object id = value instanceof ComplexValue complex ? complex.first("value").orElse("") : value;
        String s = ValueConversion.toText(id).strip();
        if (s.isEmpty()) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, GROUPS + " values must be group ids");
        }
        return s;
    }

    /**
     * Reads the group ids of a user resource.
     *
     * @param user the user resource
     * @return the ids of {@code groups}
     */
    static Set<String> currentGroups(JsonNode user) {
        Set<String> ids = new LinkedHashSet<>();
        for (JsonNode group : user.path(GROUPS).values()) {
            String id = group.isObject() ? group.path("value").asString("") : group.asString("");
            if (!id.isEmpty()) {
                ids.add(id);
            }
        }
        return ids;
    }

    /**
     * Sends one {@code PATCH} per changed group: first the additions, then the removals.
     *
     * @param sender        sends the requests
     * @param groupEndpoint the endpoint of groups, e.g. {@code Groups}
     * @param userId        the id of the user
     * @param change        the change
     * @param encodeId      encodes a group id for the path
     * @throws ConnectorException if a request fails; the message names the user, the failed
     *                            group and the groups that were and were not changed
     */
    static void apply(Sender sender, String groupEndpoint, String userId, Change change,
            UnaryOperator<String> encodeId) throws ConnectorException {
        List<String> changed = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        change.add().stream().sorted().forEach(pending::add);
        change.remove().stream().sorted().forEach(pending::add);
        for (String groupId : List.copyOf(pending)) {
            boolean add = change.add().contains(groupId);
            ObjectNode patch = Json.object();
            patch.putArray("schemas").add(ScimPatch.PATCH_OP_SCHEMA);
            ObjectNode op = patch.putArray("Operations").addObject();
            if (add) {
                op.put("op", "add").put("path", "members");
                op.putArray("value").addObject().put("value", userId);
            } else {
                op.put("op", "remove").put("path", "members[value eq " + ScimFilterTranslator.quote(userId) + "]");
            }
            try {
                sender.send("PATCH", trimSlash(groupEndpoint) + "/" + encodeId.apply(groupId), patch);
            } catch (ConnectorException e) {
                pending.remove(groupId);
                throw new ConnectorException(e.getErrorCode(), "membership update of user " + userId + " failed for group "
                        + groupId + ": " + e.getMessage() + "; changed groups: " + changed + ", unchanged groups: "
                        + pending, e);
            }
            pending.remove(groupId);
            changed.add(groupId);
        }
    }

    private static String trimSlash(String path) {
        return path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }
}
