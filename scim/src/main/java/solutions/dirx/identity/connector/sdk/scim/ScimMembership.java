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
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * User-side group membership. {@code groups} of a User is read-only (RFC 7643, section 4.1.2),
 * so changes of {@code groups} or {@code groups.value} are sent as {@code PATCH} of the
 * {@code members} of every changed group: {@code add} of {@code [{"value": userId}]}, or
 * {@code remove} of {@code members[value eq "userId"]}. The changes are not atomic across
 * groups; a failure reports the groups that were and were not changed.
 */
final class ScimMembership {

    /** The read-only membership attribute of the core User schema. */
    static final String GROUPS = "groups";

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
     * Tells whether a resolved name is the membership attribute of a User.
     *
     * @param path the resolved name
     * @return {@code true} for {@code groups} and {@code groups.value}
     * @throws IllegalArgumentException for other sub-attributes or typed names of {@code groups},
     *                                  which cannot be written
     */
    static boolean isMembership(ScimPath path) {
        String schema = path.schema();
        boolean core = schema == null || schema.equalsIgnoreCase(ScimConnector.USER_SCHEMA);
        if (!core || !path.attribute().equalsIgnoreCase(GROUPS)) {
            return false;
        }
        String sub = path.subAttribute();
        if (path.type() != null || sub != null && !sub.equalsIgnoreCase("value")) {
            throw new IllegalArgumentException("only " + GROUPS + " and " + GROUPS + ".value of a user can be"
                    + " modified, not " + path.canonicalName());
        }
        return true;
    }

    /**
     * Extracts group ids from membership values: ids, or JSON objects with a {@code value}
     * as returned for {@code groups}.
     *
     * @param values the values
     * @return the group ids, in order
     * @throws IllegalArgumentException if a value is empty or a JSON object without {@code value}
     */
    static List<String> groupIds(List<Object> values) {
        Set<String> ids = new LinkedHashSet<>();
        for (Object v : values) {
            String s = Attribute.asString(v).strip();
            if (s.startsWith("{")) {
                JsonNode node;
                try {
                    node = Json.mapper().readTree(s);
                } catch (JacksonException e) {
                    throw new IllegalArgumentException("invalid " + GROUPS + " value", e);
                }
                s = node.path("value").asString("").strip();
            }
            if (s.isEmpty()) {
                throw new IllegalArgumentException(GROUPS + " values must be group ids");
            }
            ids.add(s);
        }
        return List.copyOf(ids);
    }

    /**
     * Computes the membership change of modifications. The current groups are loaded only for
     * {@code REPLACE} and for {@code DELETE} without values.
     *
     * @param modifications the membership modifications, in order
     * @param current       loads the current groups of the user
     * @return the change
     * @throws ConnectorException if the current groups cannot be loaded
     */
    static Change change(List<Modification> modifications, CurrentGroups current) throws ConnectorException {
        boolean needsCurrent = modifications.stream().anyMatch(m -> m.operation() == Modification.Operation.REPLACE
                || m.operation() == Modification.Operation.DELETE && m.values().isEmpty());
        if (needsCurrent) {
            Set<String> before = current.load();
            Set<String> after = new LinkedHashSet<>(before);
            for (Modification m : modifications) {
                List<String> ids = groupIds(m.values());
                switch (m.operation()) {
                    case ADD -> after.addAll(ids);
                    case DELETE -> {
                        if (ids.isEmpty()) {
                            after.clear();
                        } else {
                            ids.forEach(after::remove);
                        }
                    }
                    case REPLACE -> {
                        after.clear();
                        after.addAll(ids);
                    }
                }
            }
            Set<String> add = new LinkedHashSet<>(after);
            add.removeAll(before);
            Set<String> remove = new LinkedHashSet<>(before);
            remove.removeAll(after);
            return new Change(add, remove);
        }
        Set<String> add = new LinkedHashSet<>();
        Set<String> remove = new LinkedHashSet<>();
        for (Modification m : modifications) {
            for (String id : groupIds(m.values())) {
                if (m.operation() == Modification.Operation.ADD) {
                    add.add(id);
                    remove.remove(id);
                } else {
                    remove.add(id);
                    add.remove(id);
                }
            }
        }
        return new Change(add, remove);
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