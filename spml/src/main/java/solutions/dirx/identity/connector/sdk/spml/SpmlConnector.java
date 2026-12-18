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

package solutions.dirx.identity.connector.sdk.spml;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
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
import solutions.dirx.identity.connector.sdk.api.SearchOp;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.SearchResult;
import solutions.dirx.identity.connector.sdk.api.TestOp;
import solutions.dirx.identity.connector.sdk.api.UpdateOp;
import solutions.dirx.identity.connector.sdk.api.UpdateRequest;
import solutions.dirx.identity.connector.sdk.api.UpdateResult;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.AttributeProjection;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.FilterEvaluator;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;
import solutions.dirx.identity.connector.sdk.api.spi.ConnectorInfo;
import solutions.dirx.identity.connector.sdk.soap.SoapClient;

/**
 * A generic connector for SPML 1.0 and 2.0 services. It can be used as is or subclassed, for
 * example to add target specific requests via {@link #client()} or to override an operation.
 *
 * <p>Objects are identified by the SPML identifier (1.0) or {@code psoID} (2.0); attributes are
 * DSML attributes with simple values. Object types can be mapped to object classes: the class is
 * added on create, searches are restricted to it, and found objects get the type whose class they
 * have. Without mapping, object types are ignored.
 *
 * <p>Modifications only take plain attribute names: {@code ADD}, {@code REPLACE} and
 * {@code REMOVE} become DSML {@code add}, {@code replace} and {@code delete}; a value selector as
 * created by {@link Modification#removeValues} deletes the selected values. Sub-attributes, other
 * selectors and complex values fail with {@link ErrorCode#SCHEMA_VIOLATION}.
 *
 * <p>Searches with scope {@code OBJECT} and a base are lookups. SPML 2.0 searches are paged with
 * the search iterator, whose ID is encoded in the page cookie; SPML 1.0 returns all results at once. The
 * requested attributes are selected on the client side.
 *
 * <p>Configuration, besides the connection URL, user, password and the properties of
 * {@link SoapClient} and {@link solutions.dirx.identity.connector.sdk.rest.RestClient}:
 * <table>
 * <caption>Configuration properties</caption>
 * <tr><th>Property</th><th>Default</th><th>Meaning</th></tr>
 * <tr><td>{@value #PROP_VERSION}</td><td>{@code 2}</td><td>SPML version, {@code 1} or {@code 2}</td></tr>
 * <tr><td>{@value #PROP_TARGET_ID}</td><td>(none)</td><td>SPML 2.0 target ID of all requests</td></tr>
 * <tr><td>{@value #PROP_IDENTIFIER_TYPE}</td><td>by identifier</td><td>SPML 1.0 identifier type of all
 *     identifiers, for example {@code GenericString} or a full URI</td></tr>
 * <tr><td>{@value #PROP_SOAP_ACTION}</td><td>empty</td><td>SOAP action of all requests</td></tr>
 * <tr><td>{@value #PROP_OBJECT_CLASSES}</td><td>(none)</td><td>multi-valued {@code objectType=class}
 *     mappings</td></tr>
 * <tr><td>{@value #PROP_OBJECT_CLASS_ATTRIBUTE}</td><td>{@code objectclass}</td><td>attribute holding
 *     the object class</td></tr>
 * <tr><td>{@value #PROP_CONTAINER_IDS}</td><td>(none)</td><td>multi-valued {@code objectType=ID}
 *     mappings to the SPML 2.0 container of new objects</td></tr>
 * <tr><td>{@value #PROP_PAGE_SIZE}</td><td>{@code 100}</td><td>SPML 2.0 page size of unpaged
 *     searches</td></tr>
 * </table>
 */
@ConnectorInfo(name = "spml", displayName = "SPML (SOAP)",
        description = "Generic connector for SPML 1.0 and 2.0 services over SOAP")
public class SpmlConnector implements Connector, TestOp, CreateOp, SearchOp, UpdateOp, DeleteOp {

    /** Property: SPML version. */
    public static final String PROP_VERSION = "spml.version";
    /** Property: SPML 2.0 target ID. */
    public static final String PROP_TARGET_ID = "spml.targetId";
    /** Property: SPML 1.0 identifier type. */
    public static final String PROP_IDENTIFIER_TYPE = "spml.identifierType";
    /** Property: SOAP action. */
    public static final String PROP_SOAP_ACTION = "spml.soapAction";
    /** Property: object type to object class mappings. */
    public static final String PROP_OBJECT_CLASSES = "spml.objectClasses";
    /** Property: name of the object class attribute. */
    public static final String PROP_OBJECT_CLASS_ATTRIBUTE = "spml.objectClassAttribute";
    /** Property: object type to SPML 2.0 container ID mappings. */
    public static final String PROP_CONTAINER_IDS = "spml.containerIds";
    /** Property: SPML 2.0 page size of unpaged searches. */
    public static final String PROP_PAGE_SIZE = "spml.pageSize";

    private @Nullable ConnectorContext context;
    private @Nullable SpmlClient client;
    private SpmlVersion version = SpmlVersion.V2;
    private final Map<String, String> objectClasses = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, String> containerIds = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private String objectClassAttribute = "objectclass";
    private int pageSize = 100;

    /** Creates the connector; {@link #init} configures it. */
    public SpmlConnector() {
        // configured in init
    }

    @Override
    public void init(ConnectorContext ctx) throws ConnectorException {
        this.context = ctx;
        ConnectorConfiguration config = ctx.configuration();
        try {
            version = SpmlVersion.of(config.get(PROP_VERSION).orElse("2"));
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, e.getMessage(), e);
        }
        objectClasses.clear();
        objectClasses.putAll(mappings(config, PROP_OBJECT_CLASSES));
        containerIds.clear();
        containerIds.putAll(mappings(config, PROP_CONTAINER_IDS));
        if (!containerIds.isEmpty() && version == SpmlVersion.V1) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_CONTAINER_IDS + " requires SPML 2.0");
        }
        objectClassAttribute = config.get(PROP_OBJECT_CLASS_ATTRIBUTE).map(String::strip).filter(s -> !s.isEmpty())
                .orElse("objectclass");
        pageSize = config.getInt(PROP_PAGE_SIZE, 100);
        if (pageSize < 1) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_PAGE_SIZE + " must be positive");
        }
        client = createClient(config);
    }

    private static Map<String, String> mappings(ConnectorConfiguration config, String property)
            throws ConnectorException {
        Map<String, String> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String entry : config.getList(property)) {
            int eq = entry.indexOf('=');
            String key = eq < 0 ? "" : entry.substring(0, eq).strip();
            String value = eq < 0 ? "" : entry.substring(eq + 1).strip();
            if (key.isEmpty() || value.isEmpty()) {
                throw new ConnectorException(ErrorCode.CONFIGURATION,
                        "invalid " + property + " entry '" + entry + "'; expected objectType=value");
            }
            result.put(key, value);
        }
        return result;
    }

    /**
     * Creates the SPML client. The default creates a {@link SoapClient} from the configuration
     * with the logger of the context.
     *
     * @param config the configuration
     * @return the client
     * @throws ConnectorException if the configuration is invalid
     */
    protected SpmlClient createClient(ConnectorConfiguration config) throws ConnectorException {
        SoapClient soap = SoapClient.fromConfiguration(config).logger(context().logger(SoapClient.class)).build();
        return new SpmlClient(soap, version, config.get(PROP_TARGET_ID).orElse(null),
                config.get(PROP_IDENTIFIER_TYPE).orElse(null), config.get(PROP_SOAP_ACTION).orElse(""));
    }

    /**
     * Returns the context.
     *
     * @return the context
     * @throws IllegalStateException if the connector is not initialized
     */
    protected ConnectorContext context() {
        ConnectorContext c = context;
        if (c == null) {
            throw new IllegalStateException("the connector is not initialized");
        }
        return c;
    }

    /**
     * Returns the SPML client.
     *
     * @return the client
     * @throws IllegalStateException if the connector is not initialized
     */
    protected SpmlClient client() {
        SpmlClient c = client;
        if (c == null) {
            throw new IllegalStateException("the connector is not initialized");
        }
        return c;
    }

    /**
     * Returns the object class of an object type.
     *
     * @param objectType the object type, or {@code null}
     * @return the class, or {@code null} if there is no mapping or no type
     * @throws ConnectorException with {@link ErrorCode#UNSUPPORTED_OPERATION} if there are
     *                            mappings but none for the type
     */
    protected @Nullable String objectClass(@Nullable String objectType) throws ConnectorException {
        if (objectType == null || objectClasses.isEmpty()) {
            return null;
        }
        String cls = objectClasses.get(objectType);
        if (cls == null) {
            throw new ConnectorException(ErrorCode.UNSUPPORTED_OPERATION,
                    "unsupported object type '" + objectType + "'; configured are " + objectClasses.keySet());
        }
        return cls;
    }

    @Override
    public void test() throws ConnectorException {
        client().test();
    }

    @Override
    public CreateResult create(CreateRequest request) throws ConnectorException {
        String cls = objectClass(request.objectType());
        List<Attribute> attributes = new ArrayList<>(request.attributes());
        if (cls != null) {
            Optional<Attribute> existing = request.attribute(objectClassAttribute);
            if (existing.isEmpty()) {
                attributes.add(Attribute.of(objectClassAttribute, cls));
            } else if (existing.get().strings().stream().noneMatch(cls::equalsIgnoreCase)) {
                List<Object> values = new ArrayList<>(existing.get().values());
                values.add(cls);
                attributes.set(attributes.indexOf(existing.get()), new Attribute(existing.get().name(), values));
            }
        }
        String container = request.objectType() == null ? null : containerIds.get(request.objectType());
        return CreateResult.of(client().add(request.identifier(), container, attributes));
    }

    @Override
    public UpdateResult update(UpdateRequest request) throws ConnectorException {
        objectClass(request.objectType());
        List<SpmlModification> modifications = new ArrayList<>();
        for (Modification m : request.modifications()) {
            modifications.add(toSpml(m));
        }
        if (!modifications.isEmpty()) {
            client().modify(request.identifier(), modifications);
        }
        return UpdateResult.unchanged();
    }

    /**
     * Converts a modification.
     *
     * @param m the modification
     * @return the DSML modification
     * @throws ConnectorException with {@link ErrorCode#SCHEMA_VIOLATION} for sub-attributes and
     *                            selectors other than value selectors of {@code REMOVE}
     */
    protected SpmlModification toSpml(Modification m) throws ConnectorException {
        AttributePath path = m.path();
        if (path.hasSubAttribute()) {
            throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION,
                    "SPML attributes have no sub-attributes: " + path);
        }
        String name = path.attribute();
        return switch (m.operation()) {
            case ADD, REPLACE -> {
                if (path.hasSelector()) {
                    throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION,
                            "selectors are not supported for " + m.operation() + ": " + path);
                }
                yield new SpmlModification(m.operation() == Modification.Operation.ADD
                        ? SpmlModification.Operation.ADD : SpmlModification.Operation.REPLACE, name, m.values());
            }
            case REMOVE -> {
                SearchFilter selector = path.selector();
                if (selector == null) {
                    yield new SpmlModification(SpmlModification.Operation.DELETE, name, List.of());
                }
                List<Object> values = selectedValues(selector);
                if (values == null) {
                    throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION,
                            "only value selectors are supported for REMOVE: " + path);
                }
                yield new SpmlModification(SpmlModification.Operation.DELETE, name, values);
            }
        };
    }

    private static @Nullable List<Object> selectedValues(SearchFilter selector) {
        if (selector instanceof SearchFilter.Equals eq) {
            return eq.attribute().equalsIgnoreCase("value") ? List.of(eq.value()) : null;
        }
        if (selector instanceof SearchFilter.Or or) {
            List<Object> values = new ArrayList<>();
            for (SearchFilter f : or.filters()) {
                List<Object> v = selectedValues(f);
                if (v == null) {
                    return null;
                }
                values.addAll(v);
            }
            return values;
        }
        return null;
    }

    @Override
    public void delete(DeleteRequest request) throws ConnectorException {
        objectClass(request.objectType());
        client().delete(request.identifier());
    }

    @Override
    public SearchResult search(SearchRequest request, ResultHandler handler) throws ConnectorException {
        String cls = objectClass(request.objectType());
        SearchFilter filter = request.filter();
        if (cls != null) {
            SearchFilter byClass = new SearchFilter.Equals(objectClassAttribute, cls);
            filter = filter == null ? byClass : new SearchFilter.And(List.of(byClass, filter));
        }
        Set<String> attributes = request.attributesToGet();
        Set<String> fetched = attributes;
        if (!attributes.isEmpty() && !objectClasses.isEmpty()) {
            fetched = new LinkedHashSet<>(attributes);
            fetched.add(objectClassAttribute);
        }
        SpmlClient spml = client();
        if (request.scope() == SearchScope.OBJECT && request.base() != null) {
            Optional<ConnectorObject> found = spml.lookup(request.base(), Set.of());
            if (found.isPresent() && FilterEvaluator.matches(filter, found.get())) {
                handler.handle(typed(found.get(), request));
            }
            return SearchResult.done();
        }
        if (version == SpmlVersion.V1) {
            for (ConnectorObject o : spml.search(request.base(), request.scope(), filter, fetched, 0).objects()) {
                if (!handler.handle(typed(o, request))) {
                    break;
                }
            }
            return SearchResult.done();
        }
        boolean paged = request.pageSize() > 0;
        String cookie = request.pageCookie();
        BigInteger sequence = BigInteger.ZERO;
        String open = null;
        if (cookie != null) {
            int separator = cookie.indexOf(':');
            if (separator <= 0 || separator == cookie.length() - 1
                    || !cookie.substring(0, separator).matches("[0-9]+")) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST, "Invalid page cookie");
            }
            sequence = new BigInteger(cookie.substring(0, separator));
            open = cookie.substring(separator + 1);
        }
        try {
            SpmlPage page = open != null
                    ? spml.iterate(open)
                    : spml.search(request.base(), request.scope(), filter, Set.of(), paged ? request.pageSize() : pageSize);
            while (true) {
                open = page.iteratorId();
                for (ConnectorObject o : page.objects()) {
                    if (!handler.handle(typed(o, request))) {
                        return SearchResult.done();
                    }
                }
                if (open == null) {
                    return SearchResult.done();
                }
                if (paged) {
                    String nextCookie = sequence.add(BigInteger.ONE) + ":" + open;
                    open = null;
                    return SearchResult.nextPage(nextCookie);
                }
                page = spml.iterate(open);
            }
        } finally {
            closeQuietly(open);
        }
    }

    private void closeQuietly(@Nullable String iterator) {
        if (iterator == null) {
            return;
        }
        try {
            client().closeIterator(iterator);
        } catch (ConnectorException e) {
            context().logger(SpmlConnector.class).log(System.Logger.Level.DEBUG,
                    "closing the search iterator failed: " + e.getMessage());
        }
    }

    /**
     * Sets the object type of a found object from its object class and selects the requested
     * attributes. The requested type wins when the object has its class.
     *
     * @param object  the object as returned by the target
     * @param request the search request
     * @return the object to return
     */
    protected ConnectorObject typed(ConnectorObject object, SearchRequest request) {
        String type = request.objectType();
        Optional<Attribute> classes = object.attribute(objectClassAttribute);
        if (classes.isPresent()) {
            List<String> values = classes.get().strings();
            String requested = type == null ? null : objectClasses.get(type);
            if (requested == null || values.stream().noneMatch(requested::equalsIgnoreCase)) {
                for (Map.Entry<String, String> e : objectClasses.entrySet()) {
                    if (values.stream().anyMatch(e.getValue()::equalsIgnoreCase)) {
                        type = e.getKey();
                        break;
                    }
                }
            }
        }
        ConnectorObject withType = new ConnectorObject(type, object.identifier(), object.attributes());
        return AttributeProjection.project(withType, request.attributesToGet());
    }

    @Override
    public void close() {
        SpmlClient c = client;
        client = null;
        if (c != null) {
            c.close();
        }
    }
}
