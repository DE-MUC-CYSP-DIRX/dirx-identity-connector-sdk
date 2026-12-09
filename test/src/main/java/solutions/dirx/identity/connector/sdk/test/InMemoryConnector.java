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

package solutions.dirx.identity.connector.sdk.test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateOp;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.CreateResult;
import solutions.dirx.identity.connector.sdk.api.DeleteOp;
import solutions.dirx.identity.connector.sdk.api.DeleteRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.ResultHandler;
import solutions.dirx.identity.connector.sdk.api.SchemaOp;
import solutions.dirx.identity.connector.sdk.api.SearchOp;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.SearchResult;
import solutions.dirx.identity.connector.sdk.api.TestOp;
import solutions.dirx.identity.connector.sdk.api.UpdateOp;
import solutions.dirx.identity.connector.sdk.api.UpdateRequest;
import solutions.dirx.identity.connector.sdk.api.UpdateResult;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.AttributeProjection;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.FilterEvaluator;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.ModificationApplier;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.ValueConversion;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;
import solutions.dirx.identity.connector.sdk.api.spi.ConnectorInfo;

/**
 * A complete connector that keeps its objects in memory.
 *
 * <p>It serves as a reference implementation of all operations, as a stand-in target in
 * tests of hosts and workflows, and as a starting point for new connectors.
 *
 * <p>Behavior:
 * <ul>
 *   <li>Objects are keyed by object type and identifier value (case-insensitive).</li>
 *   <li>If a create request has no identifier, a random UUID is assigned.</li>
 *   <li>The configuration property {@value #PROP_STORE} names a shared store. Instances
 *       with the same store name see the same objects, which simulates one target system
 *       accessed by several threads. Without it, each instance has a private store.</li>
 *   <li>Updates follow RFC 7644 section 3.5.2 through {@link ModificationApplier}; they support
 *       {@link ComplexValue}s, sub-attribute paths and selectors.</li>
 *   <li>Searches evaluate filters with {@link FilterEvaluator}, project the result with
 *       {@link AttributeProjection}, return objects sorted by identifier, and support paging with
 *       a numeric offset as cookie.</li>
 *   <li>By default the {@link Schema} is empty and any object type and attribute is accepted.
 *       With {@link #InMemoryConnector(Schema)}, the schema is reported, values of described
 *       attributes are converted to their types with {@link ValueConversion}, and multiplicity,
 *       mutability and {@code caseExact} apply. Attributes the schema does not describe are still
 *       accepted.</li>
 * </ul>
 */
@ConnectorInfo(name = "in-memory", version = "1.0", displayName = "In-memory connector",
        description = "Keeps objects in memory. For tests and as a reference implementation.")
public class InMemoryConnector implements Connector, CreateOp, UpdateOp, DeleteOp, SearchOp, SchemaOp, TestOp {

    /** Configuration property naming a store shared between instances. */
    public static final String PROP_STORE = "store";

    private static final Map<String, Map<String, ConnectorObject>> SHARED = new ConcurrentHashMap<>();

    private final Schema schema;
    private @Nullable Map<String, ConnectorObject> objects;

    /** Creates an uninitialized connector. Hosts instantiate connectors through this constructor. */
    public InMemoryConnector() {
        this(Schema.of());
    }

    /**
     * Creates an uninitialized connector that reports and applies a schema.
     *
     * @param schema the schema
     */
    public InMemoryConnector(Schema schema) {
        this.schema = Objects.requireNonNull(schema, "schema");
    }

    /**
     * Removes all objects from a shared store.
     *
     * @param storeName the store name
     */
    public static void clearStore(String storeName) {
        Map<String, ConnectorObject> store = SHARED.get(storeName);
        if (store != null) {
            store.clear();
        }
    }

    @Override
    public void init(ConnectorContext context) {
        Optional<String> store = context.configuration().get(PROP_STORE);
        objects = store.isPresent()
                ? SHARED.computeIfAbsent(store.get(), k -> new ConcurrentHashMap<>())
                : new ConcurrentHashMap<>();
        context.logger(InMemoryConnector.class).log(System.Logger.Level.DEBUG,
                "Initialized in-memory connector {0}", context.instanceName());
    }

    @Override
    public void close() {
        objects = null;
    }

    @Override
    public void test() throws ConnectorException {
        state();
    }

    @Override
    public Schema schema() {
        return schema;
    }

    @Override
    public CreateResult create(CreateRequest request) throws ConnectorException {
        Map<String, ConnectorObject> store = state();
        Identifier id = request.identifier() != null ? request.identifier()
                : Identifier.of(UUID.randomUUID().toString());
        String key = key(request.objectType(), id);
        ObjectClassInfo info = objectClass(request.objectType());
        List<Attribute> attributes = new ArrayList<>();
        for (Attribute a : request.attributes()) {
            if (a.values().isEmpty()) {
                continue;
            }
            Optional<AttributeInfo> attr = info == null ? Optional.empty() : info.attribute(a.name());
            if (attr.isPresent()) {
                if (!attr.get().multiValued() && a.values().size() > 1) {
                    throw new ConnectorException(ErrorCode.INVALID_REQUEST, "attribute " + a.name()
                            + " is single-valued");
                }
                attributes.add(new Attribute(a.name(), ValueConversion.convertAll(a.name(), a.values(), attr.get())));
            } else {
                attributes.add(a);
            }
        }
        if (store.putIfAbsent(key, new ConnectorObject(request.objectType(), id, attributes)) != null) {
            throw new ConnectorException(ErrorCode.ALREADY_EXISTS, "Object already exists: " + id.value());
        }
        return CreateResult.of(id);
    }

    @Override
    public UpdateResult update(UpdateRequest request) throws ConnectorException {
        Map<String, ConnectorObject> store = state();
        String key = key(request.objectType(), request.identifier());
        synchronized (store) {
            ConnectorObject current = store.get(key);
            if (current == null) {
                throw notFound(request.identifier());
            }
            store.put(key, ModificationApplier.apply(current, request.modifications(),
                    objectClass(request.objectType())));
        }
        return UpdateResult.unchanged();
    }

    @Override
    public void delete(DeleteRequest request) throws ConnectorException {
        if (state().remove(key(request.objectType(), request.identifier())) == null) {
            throw notFound(request.identifier());
        }
    }

    @Override
    public SearchResult search(SearchRequest request, ResultHandler handler) throws ConnectorException {
        Map<String, ConnectorObject> store = state();
        if (request.objectType() == null) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "Object type is required");
        }
        ObjectClassInfo info = objectClass(request.objectType());
        List<ConnectorObject> hits;
        if (request.scope() == SearchScope.OBJECT && request.base() != null) {
            ConnectorObject object = store.get(key(request.objectType(), request.base()));
            hits = object != null && FilterEvaluator.matches(request.filter(), object, info)
                    ? List.of(object) : List.of();
        } else {
            hits = store.values().stream()
                    .filter(o -> o.objectType().equalsIgnoreCase(request.objectType()))
                    .filter(o -> FilterEvaluator.matches(request.filter(), o, info))
                    .sorted(Comparator.comparing(o -> o.identifier().value().toLowerCase(Locale.ROOT)))
                    .toList();
        }
        int offset = parseCookie(request.pageCookie());
        int end = request.pageSize() > 0
                ? (int) Math.min(hits.size(), (long) offset + request.pageSize())
                : hits.size();
        for (int i = offset; i < end; i++) {
            if (!handler.handle(AttributeProjection.project(hits.get(i), request.attributesToGet()))) {
                return SearchResult.done();
            }
        }
        return end < hits.size() ? SearchResult.nextPage(Integer.toString(end)) : SearchResult.done();
    }

    /**
     * Returns a snapshot of all stored objects. Intended for assertions in tests.
     *
     * @return the objects
     * @throws ConnectorException if the connector is not initialized
     */
    public List<ConnectorObject> objects() throws ConnectorException {
        return Collections.unmodifiableList(new ArrayList<>(state().values()));
    }

    private Map<String, ConnectorObject> state() throws ConnectorException {
        Map<String, ConnectorObject> store = objects;
        if (store == null) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, "Connector is not initialized");
        }
        return store;
    }

    private static String key(String objectType, Identifier id) throws ConnectorException {
        if (objectType == null || id == null) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "Object type and identifier are required");
        }
        return objectType.toLowerCase(Locale.ROOT) + '\u0000' + id.value().toLowerCase(Locale.ROOT);
    }

    private static ConnectorException notFound(Identifier id) {
        return new ConnectorException(ErrorCode.NOT_FOUND, "No such object: " + id.value());
    }

    private static int parseCookie(String cookie) throws ConnectorException {
        if (cookie == null || cookie.isEmpty()) {
            return 0;
        }
        try {
            int offset = Integer.parseInt(cookie);
            if (offset < 0) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST, "Invalid page cookie: " + cookie);
            }
            return offset;
        } catch (NumberFormatException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "Invalid page cookie: " + cookie, e);
        }
    }

    private @Nullable ObjectClassInfo objectClass(@Nullable String objectType) {
        return objectType == null ? null : schema.objectClass(objectType).orElse(null);
    }
}