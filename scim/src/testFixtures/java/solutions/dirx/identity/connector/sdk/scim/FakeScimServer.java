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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A minimal in-memory SCIM service provider for tests (Users and Groups). Filters are
 * {@code eq} comparisons of simple, sub-attribute and extension paths, or value paths such as
 * {@code emails[type eq "work" and value eq "x"]}. Like a real provider, it maintains the
 * read-only {@code groups} of users from the {@code members} of groups and rejects writes of
 * {@code groups} on users with {@code 400 mutability}.
 */
public final class FakeScimServer implements AutoCloseable {

    private static final Pattern EQ = Pattern.compile("^([\\w.:-]+) eq \"(.*)\"$");
    private static final Pattern VALUE_PATH = Pattern.compile("^(\\w+)\\[(.*)]$");
    private static final Pattern PATCH_PATH = Pattern.compile("^(\\w+)(?:\\[(.*)])?(?:\\.(\\$?\\w+))?$");
    private static final Pattern CONDITION = Pattern.compile("^(\\w+) eq (\"(?:[^\"\\\\]|\\\\.)*\"|\\S+)$");

    /**
     * A recorded HTTP request.
     *
     * @param method      the HTTP method
     * @param uri         the request URI
     * @param body        the request body
     * @param contentType the {@code Content-Type} header, or {@code null}
     */
    public record Recorded(String method, String uri, String body, String contentType) {
    }

    private final HttpServer server;
    private final Map<String, ObjectNode> users = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, ObjectNode> groups = Collections.synchronizedMap(new LinkedHashMap<>());
    private volatile boolean strictMediaType;
    private volatile JsonNode resourceTypes;
    private volatile JsonNode schemas;
    private volatile int discoveryStatus;
    /** The requests received so far. */
    public final List<Recorded> requests = Collections.synchronizedList(new ArrayList<>());

    /**
     * Starts the server on an ephemeral port.
     *
     * @throws IOException if the server cannot be started
     */
    public FakeScimServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/scim/", this::handle);
        server.start();
    }

    /** {@return the SCIM base URI, e.g. {@code http://127.0.0.1:1234/scim/v2}} */
    public URI baseUri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/scim/v2");
    }

    /** {@return the stored users by id, without the computed {@code groups}} */
    public Map<String, ObjectNode> users() {
        return users;
    }

    /** {@return the stored groups by id} */
    public Map<String, ObjectNode> groups() {
        return groups;
    }

    /**
     * Stores a group.
     *
     * @param displayName the display name
     * @param memberIds   the ids of the members
     * @return the id of the group
     */
    public String addGroup(String displayName, String... memberIds) {
        String id = UUID.randomUUID().toString();
        ObjectNode group = Json.object().put("id", id).put("displayName", displayName);
        group.putArray("schemas").add(ScimConnector.GROUP_SCHEMA);
        ArrayNode members = group.putArray("members");
        for (String member : memberIds) {
            members.addObject().put("value", member);
        }
        group.putObject("meta").put("resourceType", "Group");
        groups.put(id, group);
        return id;
    }

    /**
     * Returns the member ids of a group.
     *
     * @param groupId the group id
     * @return the {@code value} of every member, empty if the group does not exist
     */
    public List<String> memberIds(String groupId) {
        ObjectNode group = groups.get(groupId);
        return group == null ? List.of()
                : group.path("members").valueStream().map(m -> m.path("value").asString("")).toList();
    }

    /**
     * Rejects request bodies that are not sent as {@code application/scim+json} with
     * {@code 415}, like strict service providers do.
     *
     * @param strict {@code true} to reject other media types
     */
    public void strictMediaType(boolean strict) {
        this.strictMediaType = strict;
    }

    /**
     * Serves schema discovery documents. Without documents, {@code /ResourceTypes} and
     * {@code /Schemas} answer {@code 404}.
     *
     * @param resourceTypesDocument the response of {@code GET /ResourceTypes}, or {@code null}
     * @param schemasDocument       the response of {@code GET /Schemas}, or {@code null}
     */
    public void discovery(JsonNode resourceTypesDocument, JsonNode schemasDocument) {
        this.resourceTypes = resourceTypesDocument;
        this.schemas = schemasDocument;
    }

    /**
     * Makes the discovery endpoints fail with a status, e.g. {@code 503}; {@code 0} restores
     * the normal behavior.
     *
     * @param status the HTTP status
     */
    public void discoveryStatus(int status) {
        this.discoveryStatus = status;
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String contentType = ex.getRequestHeaders().getFirst("Content-Type");
        requests.add(new Recorded(ex.getRequestMethod(), ex.getRequestURI().toString(), body, contentType));
        if (strictMediaType && !body.isEmpty()
                && (contentType == null || !contentType.startsWith("application/scim+json"))) {
            error(ex, 415, null, "unsupported media type " + contentType);
            return;
        }
        String path = ex.getRequestURI().getPath().substring("/scim/v2/".length());
        String[] segments = path.split("/");
        try {
            if (path.equals("ServiceProviderConfig")) {
                reply(ex, 200, Json.object().put("patch", true));
            } else if (path.equals("ResourceTypes") || path.equals("Schemas")) {
                JsonNode document = path.equals("Schemas") ? schemas : resourceTypes;
                if (discoveryStatus != 0) {
                    error(ex, discoveryStatus, null, "discovery failed");
                } else if (document == null) {
                    error(ex, 404, null, "unknown endpoint");
                } else {
                    reply(ex, 200, document);
                }
            } else if (!segments[0].equals("Users") && !segments[0].equals("Groups")) {
                error(ex, 404, null, "unknown endpoint");
            } else if (isUsers(segments[0]) && writesGroups(ex.getRequestMethod(), body)) {
                error(ex, 400, "mutability", "groups of a user is read-only");
            } else if (segments.length == 1) {
                switch (ex.getRequestMethod()) {
                    case "GET" -> list(ex, segments[0]);
                    case "POST" -> create(ex, segments[0], (ObjectNode) Json.mapper().readTree(body));
                    default -> error(ex, 405, null, "method not allowed");
                }
            } else {
                Map<String, ObjectNode> store = store(segments[0]);
                String id = segments[1];
                ObjectNode resource = store.get(id);
                if (resource == null) {
                    error(ex, 404, null, "Resource " + id + " not found");
                    return;
                }
                switch (ex.getRequestMethod()) {
                    case "GET" -> reply(ex, 200, view(segments[0], resource));
                    case "DELETE" -> {
                        store.remove(id);
                        reply(ex, 204, null);
                    }
                    case "PATCH" -> patch(ex, segments[0], resource, Json.mapper().readTree(body));
                    case "PUT" -> {
                        ObjectNode replacement = (ObjectNode) Json.mapper().readTree(body);
                        replacement.put("id", id);
                        store.put(id, replacement);
                        reply(ex, 200, view(segments[0], replacement));
                    }
                    default -> error(ex, 405, null, "method not allowed");
                }
            }
        } catch (RuntimeException e) {
            error(ex, 500, null, e.toString());
        }
    }

    private static boolean isUsers(String endpoint) {
        return endpoint.equals("Users");
    }

    private Map<String, ObjectNode> store(String endpoint) {
        return isUsers(endpoint) ? users : groups;
    }

    private static boolean writesGroups(String method, String body) {
        if (body.isEmpty() || !(method.equals("POST") || method.equals("PUT") || method.equals("PATCH"))) {
            return false;
        }
        JsonNode json = Json.mapper().readTree(body);
        if (!method.equals("PATCH")) {
            return json.has("groups");
        }
        return json.path("Operations").valueStream().anyMatch(op -> op.path("path").asString("").startsWith("groups")
                || op.path("value").has("groups"));
    }

    /** {@return the resource as returned to clients: users with the computed {@code groups}} */
    private ObjectNode view(String endpoint, ObjectNode resource) {
        if (!isUsers(endpoint)) {
            return resource;
        }
        String id = resource.path("id").asString("");
        ObjectNode copy = resource.deepCopy();
        List<ObjectNode> memberOf;
        synchronized (groups) {
            memberOf = groups.values().stream().filter(g -> g.path("members").valueStream()
                    .anyMatch(m -> m.path("value").asString("").equals(id))).toList();
        }
        if (!memberOf.isEmpty()) {
            ArrayNode array = copy.putArray("groups");
            for (ObjectNode g : memberOf) {
                array.addObject().put("value", g.path("id").asString()).put("display", g.path("displayName").asString())
                        .put("type", "direct");
            }
        }
        return copy;
    }

    private void create(HttpExchange ex, String endpoint, ObjectNode resource) throws IOException {
        String key = isUsers(endpoint) ? "userName" : "displayName";
        String name = resource.path(key).asString("");
        if (name.isEmpty()) {
            error(ex, 400, "invalidValue", key + " is required");
            return;
        }
        Map<String, ObjectNode> store = store(endpoint);
        synchronized (store) {
            boolean exists = store.values().stream()
                    .anyMatch(u -> u.path(key).asString("").equalsIgnoreCase(name));
            if (exists) {
                error(ex, 409, "uniqueness", key + " " + name + " already exists");
                return;
            }
            String id = UUID.randomUUID().toString();
            resource.put("id", id);
            resource.putObject("meta").put("resourceType", isUsers(endpoint) ? "User" : "Group");
            store.put(id, resource);
        }
        reply(ex, 201, view(endpoint, resource));
    }

    private void list(HttpExchange ex, String endpoint) throws IOException {
        Map<String, String> query = query(ex.getRequestURI().getRawQuery());
        List<ObjectNode> hits;
        Map<String, ObjectNode> store = store(endpoint);
        synchronized (store) {
            hits = new ArrayList<>(store.values());
        }
        hits = hits.stream().map(r -> view(endpoint, r)).toList();
        String filter = query.get("filter");
        Matcher valuePath = filter == null ? null : VALUE_PATH.matcher(filter);
        if (valuePath != null && valuePath.matches()) {
            hits = hits.stream().filter(u -> u.path(valuePath.group(1)).valueStream()
                    .anyMatch(e -> e.isObject() && matches(e, valuePath.group(2)))).toList();
        } else if (filter != null) {
            Matcher m = EQ.matcher(filter);
            if (!m.matches()) {
                error(ex, 400, "invalidFilter", "unsupported filter " + filter);
                return;
            }
            hits = hits.stream().filter(u -> value(u, m.group(1)).equalsIgnoreCase(m.group(2))).toList();
        }
        int start = Integer.parseInt(query.getOrDefault("startIndex", "1"));
        int count = Integer.parseInt(query.getOrDefault("count", "100"));
        List<ObjectNode> page = hits.subList(Math.min(start - 1, hits.size()), Math.min(start - 1 + count, hits.size()));
        ObjectNode response = Json.object();
        response.putArray("schemas").add("urn:ietf:params:scim:api:messages:2.0:ListResponse");
        response.put("totalResults", hits.size());
        response.put("startIndex", start);
        response.put("itemsPerPage", page.size());
        ArrayNode resources = response.putArray("Resources");
        page.forEach(resources::add);
        reply(ex, 200, response);
    }

    /**
     * Applies PATCH operations (RFC 7644, section 3.5.2) to a copy of the user, which replaces
     * the stored user if all operations succeed. Paths may be qualified with a schema URI and
     * contain a value filter of {@code eq} comparisons joined by {@code and}, e.g.
     * {@code emails[type eq "work"].value}. A {@code replace} whose filter matches no element
     * fails with {@code 400 noTarget}.
     */
    private void patch(HttpExchange ex, String endpoint, ObjectNode user, JsonNode body) throws IOException {
        ObjectNode copy = user.deepCopy();
        for (JsonNode op : body.path("Operations").values()) {
            String path = op.path("path").asString();
            String schema = null;
            String rest = path;
            int bracket = path.indexOf('[');
            int colon = (bracket < 0 ? path : path.substring(0, bracket)).lastIndexOf(':');
            if (colon > 0) {
                schema = path.substring(0, colon);
                rest = path.substring(colon + 1);
            }
            Matcher m = PATCH_PATH.matcher(rest);
            if (!m.matches()) {
                error(ex, 400, "invalidPath", "unsupported path " + path);
                return;
            }
            ObjectNode container = copy;
            if (schema != null) {
                JsonNode extension = copy.path(schema);
                container = extension.isObject() ? (ObjectNode) extension : copy.putObject(schema);
            }
            String attribute = m.group(1);
            String filter = m.group(2);
            String sub = m.group(3);
            JsonNode value = op.path("value");
            String operation = op.path("op").asString();
            if (filter != null) {
                List<ObjectNode> targets = new ArrayList<>();
                for (JsonNode element : container.path(attribute).values()) {
                    if (element.isObject() && matches(element, filter)) {
                        targets.add((ObjectNode) element);
                    }
                }
                if (targets.isEmpty() && !operation.equals("remove")) {
                    error(ex, 400, "noTarget", "no element matches " + path);
                    return;
                }
                switch (operation) {
                    case "add", "replace" -> targets.forEach(t -> {
                        if (sub != null) {
                            t.set(sub, value);
                        } else if (value.isObject()) {
                            t.setAll((ObjectNode) value);
                        }
                    });
                    case "remove" -> {
                        if (!container.path(attribute).isArray()) {
                            continue;
                        }
                        ArrayNode array = (ArrayNode) container.path(attribute);
                        for (int i = array.size() - 1; i >= 0; i--) {
                            if (targets.contains(array.get(i))) {
                                if (sub == null) {
                                    array.remove(i);
                                } else {
                                    ((ObjectNode) array.get(i)).remove(sub);
                                }
                            }
                        }
                        if (array.isEmpty()) {
                            container.remove(attribute);
                        }
                    }
                    default -> {
                        error(ex, 400, "invalidSyntax", "bad op");
                        return;
                    }
                }
            } else {
                switch (operation) {
                    case "replace" -> set(container, attribute, sub, value);
                    case "add" -> {
                        JsonNode existing = container.path(attribute);
                        if (sub == null && existing.isArray() && value.isArray()) {
                            for (JsonNode v : value.values()) {
                                if (!existing.valueStream().anyMatch(v::equals)) {
                                    ((ArrayNode) existing).add(v);
                                }
                            }
                        } else {
                            set(container, attribute, sub, value);
                        }
                    }
                    case "remove" -> {
                        if (sub == null) {
                            container.remove(attribute);
                        } else if (container.path(attribute).isObject()) {
                            ((ObjectNode) container.path(attribute)).remove(sub);
                            if (container.path(attribute).isEmpty()) {
                                container.remove(attribute);
                            }
                        }
                    }
                    default -> {
                        error(ex, 400, "invalidSyntax", "bad op");
                        return;
                    }
                }
            }
            if (schema != null && container.isEmpty()) {
                copy.remove(schema);
            }
        }
        user.removeAll();
        user.setAll(copy);
        reply(ex, 200, view(endpoint, user));
    }

    private static boolean matches(JsonNode element, String filter) {
        for (String condition : filter.split(" and ")) {
            Matcher m = CONDITION.matcher(condition.strip());
            if (!m.matches()) {
                throw new IllegalArgumentException("unsupported filter " + filter);
            }
            JsonNode expected = Json.mapper().readTree(m.group(2));
            JsonNode actual = element.path(m.group(1));
            boolean equal = expected.isString() && actual.isString()
                    ? expected.asString().equalsIgnoreCase(actual.asString())
                    : expected.equals(actual);
            if (!equal) {
                return false;
            }
        }
        return true;
    }

    private static void set(ObjectNode container, String attribute, String sub, JsonNode value) {
        if (sub == null) {
            container.set(attribute, value);
        } else {
            JsonNode parent = container.path(attribute);
            ObjectNode object = parent.isObject() ? (ObjectNode) parent : container.putObject(attribute);
            object.set(sub, value);
        }
    }

    private static String value(JsonNode node, String path) {
        int split = splitIndex(path);
        JsonNode current = split < 0 ? node.path(path)
                : node.path(path.substring(0, split)).path(path.substring(split + 1));
        return current.asString("");
    }

    /**
     * Returns the position separating a parent from a sub-attribute: the dot of
     * {@code name.givenName}, or the last colon of an extension path such as
     * {@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:employeeNumber}.
     */
    private static int splitIndex(String path) {
        return path.startsWith("urn:") ? path.lastIndexOf(':') : path.indexOf('.');
    }


    private static Map<String, String> query(String raw) {
        Map<String, String> result = new HashMap<>();
        if (raw != null) {
            for (String pair : raw.split("&")) {
                int eq = pair.indexOf('=');
                result.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private static void error(HttpExchange ex, int status, String scimType, String detail) throws IOException {
        ObjectNode error = Json.object();
        error.putArray("schemas").add("urn:ietf:params:scim:api:messages:2.0:Error");
        error.put("status", String.valueOf(status));
        if (scimType != null) {
            error.put("scimType", scimType);
        }
        error.put("detail", detail);
        reply(ex, status, error);
    }

    private static void reply(HttpExchange ex, int status, JsonNode body) throws IOException {
        byte[] bytes = body == null ? new byte[0] : body.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/scim+json");
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            ex.getResponseBody().write(bytes);
        }
        ex.close();
    }
}
