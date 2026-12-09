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
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.FilterEvaluator;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A minimal in-memory SCIM service provider for tests (Users and Groups). Filters are parsed with
 * {@link Filters#parse} (RFC 7644 notation, including value paths) and evaluated with
 * {@link FilterEvaluator}. PATCH operations are applied with the semantics of RFC 7644 section
 * 3.5.2 ({@link Json#apply}, based on {@code ModificationApplier}) against the built-in schema
 * model, atomically; a {@code replace} or {@code add} whose selector matches nothing fails with
 * {@code 400 noTarget}. Like a real provider, it maintains the read-only {@code groups} of users
 * from the {@code members} of groups and rejects writes of {@code groups} on users with
 * {@code 400 mutability}. Options simulate providers with entity tags ({@link #etags}), without
 * value path support in PATCH ({@link #valuePathPatch}) and with {@code noTarget} for unmatched
 * {@code remove}s ({@link #noTargetOnUnmatchedRemove}).
 */
public final class FakeScimServer implements AutoCloseable {

    /**
     * A recorded HTTP request.
     *
     * @param method      the HTTP method
     * @param uri         the request URI
     * @param body        the request body
     * @param contentType the {@code Content-Type} header, or {@code null}
     * @param ifMatch     the {@code If-Match} header, or {@code null}
     */
    public record Recorded(String method, String uri, String body, String contentType, String ifMatch) {
    }

    private final HttpServer server;
    private final Map<String, ObjectNode> users = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, ObjectNode> groups = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, Integer> versions = Collections.synchronizedMap(new HashMap<>());
    private volatile ScimSchemaModel model = ScimSchemaModel.builtIn();
    private volatile boolean strictMediaType;
    private volatile boolean etags;
    private volatile boolean valuePathPatch = true;
    private volatile boolean noTargetOnUnmatchedRemove;
    private volatile Runnable beforeNextWrite;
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
     * Returns entity tags: an {@code ETag} header and {@code meta.version} on reads of single
     * resources. Writes with a non-matching {@code If-Match} fail with {@code 412}, whether or
     * not entity tags are returned.
     *
     * @param enabled {@code true} to return entity tags
     */
    public void etags(boolean enabled) {
        this.etags = enabled;
    }

    /**
     * Simulates a write by another client: changes the version of a resource, so that writes
     * with the previous entity tag fail with {@code 412}.
     *
     * @param id the resource id
     */
    public void touch(String id) {
        versions.merge(id, 1, Integer::sum);
    }

    /**
     * Sets the schema model for filters and PATCH; by default {@link ScimSchemaModel#builtIn()}.
     *
     * @param model the model
     */
    public void model(ScimSchemaModel model) {
        this.model = model;
    }

    /**
     * Runs an action once, when the next {@code PUT} or {@code PATCH} of a single resource arrives,
     * before its {@code If-Match} is checked; e.g. {@link #touch} to simulate a concurrent write
     * between a read and a write.
     *
     * @param action the action
     */
    public void beforeNextWrite(Runnable action) {
        this.beforeNextWrite = action;
    }

    /**
     * Sets whether PATCH paths may contain value filters ({@code emails[type eq "work"]});
     * without, such paths fail with {@code 400 invalidPath}.
     *
     * @param supported {@code true} (default) to support value paths
     */
    public void valuePathPatch(boolean supported) {
        this.valuePathPatch = supported;
    }

    /**
     * Answers a {@code remove} whose value filter matches nothing with {@code 400 noTarget}
     * instead of the no-op of RFC 7644, like some providers do.
     *
     * @param enabled {@code true} to fail unmatched removes
     */
    public void noTargetOnUnmatchedRemove(boolean enabled) {
        this.noTargetOnUnmatchedRemove = enabled;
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
        String ifMatch = ex.getRequestHeaders().getFirst("If-Match");
        requests.add(new Recorded(ex.getRequestMethod(), ex.getRequestURI().toString(), body, contentType, ifMatch));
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
                String method = ex.getRequestMethod();
                Runnable hook = beforeNextWrite;
                if (hook != null && (method.equals("PUT") || method.equals("PATCH"))) {
                    beforeNextWrite = null;
                    hook.run();
                }
                if (ifMatch != null && (method.equals("PUT") || method.equals("PATCH")) && !ifMatch.equals(etag(id))) {
                    error(ex, 412, null, "version mismatch: " + ifMatch + " is not " + etag(id));
                    return;
                }
                switch (method) {
                    case "GET" -> {
                        if (etags) {
                            ex.getResponseHeaders().add("ETag", etag(id));
                        }
                        reply(ex, 200, view(segments[0], resource));
                    }
                    case "DELETE" -> {
                        store.remove(id);
                        reply(ex, 204, null);
                    }
                    case "PATCH" -> patch(ex, segments[0], resource, Json.mapper().readTree(body));
                    case "PUT" -> {
                        ObjectNode replacement = (ObjectNode) Json.mapper().readTree(body);
                        replacement.put("id", id);
                        replacement.set("meta", resource.path("meta").deepCopy());
                        store.put(id, replacement);
                        touch(id);
                        reply(ex, 200, view(segments[0], replacement));
                    }
                    default -> error(ex, 405, null, "method not allowed");
                }
            }
        } catch (RuntimeException e) {
            error(ex, 500, null, e.toString());
        }
    }

    private String etag(String id) {
        return "W/\"" + versions.getOrDefault(id, 0) + "\"";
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
        ObjectNode copy = resource.deepCopy();
        String id = resource.path("id").asString("");
        if (etags && copy.path("meta").isObject()) {
            ((ObjectNode) copy.path("meta")).put("version", etag(id));
        }
        if (!isUsers(endpoint)) {
            return copy;
        }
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
        if (filter != null) {
            SearchFilter parsed;
            try {
                parsed = Filters.parse(filter);
            } catch (IllegalArgumentException e) {
                error(ex, 400, "invalidFilter", "unsupported filter " + filter + ": " + e.getMessage());
                return;
            }
            String type = objectType(endpoint);
            ObjectClassInfo schema = model.objectClass(type);
            hits = hits.stream().filter(r -> FilterEvaluator.matches(parsed, toObject(type, r), schema)).toList();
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

    private static String objectType(String endpoint) {
        return isUsers(endpoint) ? "User" : "Group";
    }

    /** Converts a resource into a connector object, with extension attributes under qualified names. */
    private static ConnectorObject toObject(String type, JsonNode resource) {
        List<Attribute> attributes = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : resource.properties()) {
            String key = e.getKey();
            if (key.equals("id") || key.equals("schemas")) {
                continue;
            }
            if (key.indexOf(':') > 0 && e.getValue().isObject()) {
                for (Map.Entry<String, JsonNode> sub : e.getValue().properties()) {
                    attributes.add(new Attribute(key + ":" + sub.getKey(), values(sub.getValue())));
                }
            } else {
                attributes.add(new Attribute(key, values(e.getValue())));
            }
        }
        return new ConnectorObject(type, Identifier.of(resource.path("id").asString("")), attributes);
    }

    private static List<Object> values(JsonNode node) {
        List<Object> values = new ArrayList<>();
        if (node.isArray()) {
            node.values().forEach(element -> values.add(value(element)));
        } else if (!node.isMissingNode() && !node.isNull()) {
            values.add(value(node));
        }
        return values;
    }

    private static Object value(JsonNode node) {
        return node.isObject() ? new ComplexValue(Json.toAttributes(node)) : Json.toValue(node);
    }

    /**
     * Applies PATCH operations (RFC 7644, section 3.5.2) to a copy of the resource, which replaces
     * the stored resource if all operations succeed. Paths are parsed with
     * {@link AttributePath#parse}; extension attributes are applied to the object of their schema.
     */
    private void patch(HttpExchange ex, String endpoint, ObjectNode resource, JsonNode body) throws IOException {
        ObjectNode copy = resource.deepCopy();
        String type = objectType(endpoint);
        ObjectClassInfo schema = model.objectClass(type);
        for (JsonNode op : body.path("Operations").values()) {
            String text = op.path("path").asString("");
            if (!valuePathPatch && text.indexOf('[') >= 0) {
                error(ex, 400, "invalidPath", "value paths are not supported: " + text);
                return;
            }
            AttributePath path;
            Modification.Operation operation;
            try {
                path = model.resolve(type, AttributePath.parse(text));
                operation = Modification.Operation.valueOf(op.path("op").asString("").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                error(ex, 400, "invalidPath", "invalid operation " + op + ": " + e.getMessage());
                return;
            }
            ObjectNode container = copy;
            ObjectClassInfo containerSchema = schema;
            String uri = path.schemaUri().orElse(null);
            if (uri != null) {
                JsonNode extension = copy.path(uri);
                container = extension.isObject() ? (ObjectNode) extension : Json.object();
                List<AttributeInfo> infos = new ArrayList<>();
                for (AttributeInfo info : schema.attributes()) {
                    if (info.name().regionMatches(true, 0, uri + ":", 0, uri.length() + 1)) {
                        infos.add(info.withName(info.name().substring(uri.length() + 1)));
                    }
                }
                containerSchema = new ObjectClassInfo(type, infos);
                path = new AttributePath(path.simpleName(), path.selector(), path.subAttribute());
            }
            List<Object> values = operation == Modification.Operation.REMOVE ? List.of() : values(op.path("value"));
            ObjectNode before = container.deepCopy();
            try {
                Json.apply(container, List.of(new Modification(operation, path, values)), containerSchema);
            } catch (ConnectorException e) {
                String scimType = switch (e.getErrorCode()) {
                    case NO_SUCH_ATTRIBUTE -> "noTarget";
                    case SCHEMA_VIOLATION -> "mutability";
                    default -> "invalidValue";
                };
                error(ex, 400, scimType, e.getMessage());
                return;
            }
            if (noTargetOnUnmatchedRemove && operation == Modification.Operation.REMOVE && path.hasSelector()
                    && before.equals(container)) {
                error(ex, 400, "noTarget", "no element matches " + text);
                return;
            }
            if (uri != null) {
                if (container.isEmpty()) {
                    copy.remove(uri);
                } else {
                    copy.set(uri, container);
                }
            }
        }
        resource.removeAll();
        resource.setAll(copy);
        touch(resource.path("id").asString(""));
        reply(ex, 200, view(endpoint, resource));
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
