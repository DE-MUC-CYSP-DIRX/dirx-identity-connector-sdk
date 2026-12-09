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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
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
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.FilterEvaluator;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;
import solutions.dirx.identity.connector.sdk.api.spi.ConnectorInfo;
import solutions.dirx.identity.connector.sdk.rest.Json;
import solutions.dirx.identity.connector.sdk.rest.PageCookies;
import solutions.dirx.identity.connector.sdk.rest.RestClient;
import solutions.dirx.identity.connector.sdk.rest.RestRequest;
import solutions.dirx.identity.connector.sdk.rest.RestResponse;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A generic SCIM 2.0 connector (RFC 7643/7644). It can be used as is or subclassed to adapt
 * it to a specific service provider.
 *
 * <p>Attribute names follow the grammar of {@link ScimPath}: {@code userName},
 * {@code name.givenName}, typed values such as {@code emails@work} or
 * {@code addresses@home.locality}, and extension attributes qualified with the schema URI
 * ({@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:employeeNumber}). Values are
 * written with the types of the schema model: booleans and numbers as JSON booleans and numbers,
 * complex values as JSON objects (JSON object strings, or plain values for the {@code value}
 * sub-attribute). Invalid values are rejected with {@link ErrorCode#INVALID_REQUEST}.
 *
 * <p>Objects are identified by the SCIM {@code id}. Resources are read with the same names
 * (see {@link #toConnectorObject}): typed elements as {@code emails@work}, untyped elements and
 * references as {@code members.value}, extension attributes with the schema URI. Requested
 * attributes and filters are translated through {@link ScimPath}; typed names in filters
 * become value paths ({@code emails[type eq "work" and value eq "x"]}). Searches use
 * index-based paging.
 *
 * <p>Group membership is written on a Group as {@code members.value}, or on a User as
 * {@code groups} or {@code groups.value} (group ids). Because {@code groups} is read-only,
 * user-side changes are sent as {@code PATCH} of the {@code members} of every changed group
 * (see {@link #create} and {@link #update}).
 *
 * <p>Configuration (besides the connection URL, which is the SCIM base URL, and the
 * authentication properties of {@link RestClient#fromConfiguration}):
 * <table>
 * <caption>Configuration properties</caption>
 * <tr><th>Property</th><th>Default</th><th>Meaning</th></tr>
 * <tr><td>{@value #PROP_ENDPOINTS}</td><td>{@code User=Users, Group=Groups}</td>
 *     <td>multi-valued {@code objectType=path} mappings; unmapped types use the type as path</td></tr>
 * <tr><td>{@value #PROP_RESOURCE_TYPES}</td><td>{@code User} and {@code Group} of RFC 7643</td>
 *     <td>multi-valued resource types of object types,
 *         {@code objectType=endpoint;schema=uri[;extensions=uri,…][;requiredExtensions=uri,…]},
 *         e.g. {@code Account=Users;schema=urn:ietf:params:scim:schemas:core:2.0:User;}
 *         {@code extensions=urn:ietf:params:scim:schemas:extension:enterprise:2.0:User}; they
 *         override discovered and defined resource types of the same name</td></tr>
 * <tr><td>{@value #PROP_ATTRIBUTE_ALIASES}</td><td>(none)</td>
 *     <td>multi-valued {@code alias=name} mappings of simple names to attribute names, e.g.
 *         {@code department=urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department};
 *         an alias applies on write, read, in filters and in requested attributes, also with a
 *         type, sub-attribute or hint ({@code department{s}})</td></tr>
 * <tr><td>{@value #PROP_DISCOVERY}</td><td>{@code lazy}</td>
 *     <td>schema discovery through {@code /ResourceTypes} and {@code /Schemas}: {@code lazy} on the
 *         first operation that needs the schema model, {@code init} on {@link #init}, or
 *         {@code off}; failures fall back to the built-in and configured definitions</td></tr>
 * <tr><td>{@value #PROP_SCHEMA_DEFINITIONS}</td><td>(none)</td>
 *     <td>multi-valued RFC 7643 {@code Schema} and {@code ResourceType} definitions, each inline
 *         JSON (starting with <code>{</code> or {@code [}) or the path of a JSON file; they
 *         override discovered and built-in definitions</td></tr>
 * <tr><td>{@value #PROP_MULTI_VALUED}</td><td>(none)</td>
 *     <td>multi-valued list of additional attributes that are always sent as arrays; the
 *         multi-valued attributes of the schema model (see {@link #DEFAULT_MULTI_VALUED}) are
 *         always arrays</td></tr>
 * <tr><td>{@value #PROP_ATTRIBUTE_TYPES}</td><td>(none)</td>
 *     <td>multi-valued {@code name=type} overrides of attribute types, with the SCIM types
 *         {@code string}, {@code boolean}, {@code integer}, {@code decimal}, {@code dateTime},
 *         {@code binary}, {@code reference} and {@code complex}</td></tr>
 * <tr><td>{@value #PROP_NON_STRING}</td><td>boolean and number attributes of the schema model</td>
 *     <td>attributes whose filter values are written unquoted (booleans, numbers); replaces the
 *         types of the schema model for filters</td></tr>
 * <tr><td>{@value #PROP_STRICT_SCHEMA}</td><td>{@code false}</td>
 *     <td>reject attributes that are unknown to the schema model with
 *         {@link ErrorCode#INVALID_REQUEST} instead of sending them as given</td></tr>
 * <tr><td>{@value #PROP_INFER_VALUE_TYPES}</td><td>{@code false}</td>
 *     <td>send values of unknown attributes that look like booleans or numbers as JSON booleans
 *         and numbers instead of strings</td></tr>
 * <tr><td>{@value #PROP_TYPED_REPLACE}</td><td>{@code filter}</td>
 *     <td>PATCH of a REPLACE of a typed name ({@code emails@work}): {@code filter} replaces
 *         {@code emails[type eq "work"].value}; {@code removeAdd} removes the element and adds a
 *         new one, for providers that answer {@code noTarget} when the element does not exist
 *         (unmapped sub-attributes of the element are lost)</td></tr>
 * <tr><td>{@value #PROP_CREATE_IDENTIFIER_ATTRIBUTE}</td><td>(none)</td>
 *     <td>attribute that receives the identifier of create requests, e.g. {@code userName};
 *         without it, the identifier is ignored and the provider assigns the id</td></tr>
 * <tr><td>{@value #PROP_UPDATE_METHOD}</td><td>{@code patch}</td>
 *     <td>{@code patch}, or {@code put} for providers without PATCH support
 *         (read-modify-write)</td></tr>
 * <tr><td>{@value #PROP_PAGE_SIZE}</td><td>100</td>
 *     <td>page size used when the caller requests no paging</td></tr>
 * <tr><td>{@value #PROP_TEST_PATH}</td><td>{@code ServiceProviderConfig}</td>
 *     <td>path read by the test operation</td></tr>
 * <tr><td>{@value #PROP_CONTENT_TYPE}</td><td>{@code application/scim+json}</td>
 *     <td>content type of request bodies; {@code application/json} for providers that reject
 *         the SCIM media type</td></tr>
 * </table>
 *
 * <p>Responses are validated: list responses must contain an array of objects with a non-empty
 * string {@code id}, and paging values must be integers. Malformed responses fail with
 * {@link ErrorCode#OTHER} instead of being treated as empty.
 *
 * <p>The schema model ({@link #schemaModel()}) combines the built-in RFC 7643 definitions, the
 * discovered definitions, {@value #PROP_SCHEMA_DEFINITIONS} and the adjustments of the
 * properties above. It provides endpoints, {@code schemas} URIs, multi-valued attributes, the
 * attribute types and the schema reported by {@link #schema()}. Set {@value #PROP_DISCOVERY} to
 * {@code off} for providers whose {@code /Schemas} returns invalid or incomplete data.
 */
@ConnectorInfo(name = "scim", displayName = "SCIM 2.0", description = "Generic SCIM 2.0 connector",
        objectTypes = {"User", "Group"})
public class ScimConnector implements Connector, TestOp, CreateOp, SearchOp, UpdateOp, DeleteOp, SchemaOp {

    /** Property: object type to endpoint mappings. */
    public static final String PROP_ENDPOINTS = "scim.endpoints";
    /** Property: resource types of object types ({@code objectType=endpoint;schema=uri;…}). */
    public static final String PROP_RESOURCE_TYPES = "scim.resourceTypes";
    /** Property: attribute aliases ({@code alias=name}). */
    public static final String PROP_ATTRIBUTE_ALIASES = "scim.attributeAliases";
    /** Property: multi-valued attributes. */
    public static final String PROP_MULTI_VALUED = "scim.multiValuedAttributes";
    /** Property: attributes with non-string values in filters. */
    public static final String PROP_NON_STRING = "scim.nonStringAttributes";
    /** Property: attribute receiving the identifier on create. */
    public static final String PROP_CREATE_IDENTIFIER_ATTRIBUTE = "scim.createIdentifierAttribute";
    /** Property: update method ({@code patch} or {@code put}). */
    public static final String PROP_UPDATE_METHOD = "scim.updateMethod";
    /** Property: default page size. */
    public static final String PROP_PAGE_SIZE = "scim.pageSize";
    /** Property: path read by the test operation. */
    public static final String PROP_TEST_PATH = "scim.testPath";
    /** Property: content type of request bodies. */
    public static final String PROP_CONTENT_TYPE = "scim.contentType";
    /** Property: schema discovery mode ({@code lazy}, {@code init} or {@code off}). */
    public static final String PROP_DISCOVERY = "scim.discovery";
    /** Property: RFC 7643 schema and resource type definitions, inline JSON or file paths. */
    public static final String PROP_SCHEMA_DEFINITIONS = "scim.schemaDefinitions";
    /** Property: attribute type overrides ({@code name=type}). */
    public static final String PROP_ATTRIBUTE_TYPES = "scim.attributeTypes";
    /** Property: reject attributes unknown to the schema model. */
    public static final String PROP_STRICT_SCHEMA = "scim.strictSchema";
    /** Property: send values of unknown attributes as booleans and numbers when they look like ones. */
    public static final String PROP_INFER_VALUE_TYPES = "scim.inferValueTypes";
    /** Property: PATCH style of REPLACE of typed names ({@code filter} or {@code removeAdd}). */
    public static final String PROP_TYPED_REPLACE = "scim.typedReplace";

    /** The SCIM media type (RFC 7644, section 8.1). */
    public static final String SCIM_MEDIA_TYPE = "application/scim+json";
    /** The {@code Accept} header sent with every request. */
    public static final String ACCEPT = SCIM_MEDIA_TYPE + ", application/json";

    /** The schema URI of the core user resource. */
    public static final String USER_SCHEMA = "urn:ietf:params:scim:schemas:core:2.0:User";
    /** The schema URI of the core group resource. */
    public static final String GROUP_SCHEMA = "urn:ietf:params:scim:schemas:core:2.0:Group";

    /** Multi-valued attributes of the SCIM core schemas. */
    public static final Set<String> DEFAULT_MULTI_VALUED = Set.of("emails", "phoneNumbers", "ims", "photos",
            "addresses", "groups", "entitlements", "roles", "x509Certificates", "members", "schemas");

    private @Nullable RestClient client;
    private @Nullable ConnectorConfiguration configuration;
    private System.Logger logger = System.getLogger(ScimConnector.class.getName());
    private System.Logger wireLogger = System.getLogger(RestClient.class.getName());
    private final List<JsonNode> definitions = new ArrayList<>();
    private final List<java.util.function.Consumer<ScimSchemaModel.Builder>> adjustments = new ArrayList<>();
    private @Nullable ScimSchemaModel configuredModel;
    private volatile @Nullable ScimSchemaModel model;
    private @Nullable ScimFilterTranslator filterTranslator;
    private @Nullable String createIdentifierAttribute;
    private boolean usePut;
    private boolean strictSchema;
    private boolean inferValueTypes;
    private boolean typedRemoveAdd;
    private int defaultPageSize;
    private @Nullable String testPath;
    private String contentType = SCIM_MEDIA_TYPE;

    /** Creates the connector. */
    public ScimConnector() {
    }

    @Override
    public void init(ConnectorContext context) throws ConnectorException {
        configuration = context.configuration();
        logger = context.logger(ScimConnector.class);
        wireLogger = context.logger(RestClient.class);
        definitions.clear();
        adjustments.clear();
        model = null;
        for (String spec : configuration.getList(PROP_RESOURCE_TYPES)) {
            ScimResourceType type = resourceType(spec);
            adjustments.add(b -> b.resourceType(type));
        }
        for (String mapping : configuration.getList(PROP_ENDPOINTS)) {
            String[] pair = pair(PROP_ENDPOINTS, "objectType=path", mapping);
            adjustments.add(b -> b.endpoint(pair[0], pair[1]));
        }
        for (String mapping : configuration.getList(PROP_ATTRIBUTE_ALIASES)) {
            String[] pair = pair(PROP_ATTRIBUTE_ALIASES, "alias=name", mapping);
            adjustments.add(b -> b.alias(pair[0], pair[1]));
        }
        List<String> schemaDefinitions = configuration.getList(PROP_SCHEMA_DEFINITIONS);
        for (int i = 0; i < schemaDefinitions.size(); i++) {
            definitions.add(readDefinitions(schemaDefinitions.get(i), i + 1));
        }
        for (String name : configuration.getList(PROP_MULTI_VALUED)) {
            adjustments.add(b -> b.multiValued(name));
        }
        for (String mapping : configuration.getList(PROP_ATTRIBUTE_TYPES)) {
            String[] pair = pair(PROP_ATTRIBUTE_TYPES, "name=type", mapping);
            ScimAttributeDefinition.Type type;
            try {
                type = ScimAttributeDefinition.Type.of(pair[1]);
            } catch (IllegalArgumentException e) {
                throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_ATTRIBUTE_TYPES + ": " + e.getMessage(), e);
            }
            adjustments.add(b -> b.attributeType(pair[0], type));
        }
        List<String> nonString = configuration.getList(PROP_NON_STRING);
        if (!nonString.isEmpty()) {
            adjustments.add(b -> b.nonStringAttributes(nonString));
        }
        try {
            configuredModel = buildModel(List.of());
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, "invalid SCIM schema configuration: "
                    + e.getMessage(), e);
        }
        String discovery = configuration.get(PROP_DISCOVERY).orElse("lazy").strip().toLowerCase(Locale.ROOT);
        if (!discovery.equals("lazy") && !discovery.equals("init") && !discovery.equals("off")) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    PROP_DISCOVERY + " must be 'lazy', 'init' or 'off' but is '" + discovery + "'");
        }
        if (discovery.equals("off")) {
            model = configuredModel;
        }
        filterTranslator = translator(null);
        createIdentifierAttribute = configuration.get(PROP_CREATE_IDENTIFIER_ATTRIBUTE).orElse(null);
        String method = configuration.get(PROP_UPDATE_METHOD).orElse("patch").toLowerCase(Locale.ROOT);
        if (!method.equals("patch") && !method.equals("put")) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    PROP_UPDATE_METHOD + " must be 'patch' or 'put' but is '" + method + "'");
        }
        usePut = method.equals("put");
        strictSchema = configuration.getBoolean(PROP_STRICT_SCHEMA, false);
        inferValueTypes = configuration.getBoolean(PROP_INFER_VALUE_TYPES, false);
        String typedReplace = configuration.get(PROP_TYPED_REPLACE).orElse("filter").strip();
        if (!typedReplace.equalsIgnoreCase("filter") && !typedReplace.equalsIgnoreCase("removeAdd")) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    PROP_TYPED_REPLACE + " must be 'filter' or 'removeAdd' but is '" + typedReplace + "'");
        }
        typedRemoveAdd = typedReplace.equalsIgnoreCase("removeAdd");
        defaultPageSize = configuration.getInt(PROP_PAGE_SIZE, 100);
        if (defaultPageSize < 1) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_PAGE_SIZE + " must be positive");
        }
        testPath = configuration.get(PROP_TEST_PATH).orElse("ServiceProviderConfig");
        contentType = configuration.get(PROP_CONTENT_TYPE).map(String::strip).orElse(SCIM_MEDIA_TYPE);
        client = createClient(configuration);
        if (discovery.equals("init")) {
            schemaModel();
        }
    }

    private static String[] pair(String property, String expected, String mapping) throws ConnectorException {
        int eq = mapping.indexOf('=');
        String key = eq < 0 ? "" : mapping.substring(0, eq).strip();
        String value = eq < 0 ? "" : mapping.substring(eq + 1).strip();
        if (key.isEmpty() || value.isEmpty()) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    property + ": expected " + expected + " but got '" + mapping + "'");
        }
        return new String[] {key, value};
    }

    private static ScimResourceType resourceType(String spec) throws ConnectorException {
        String expected = "objectType=endpoint;schema=uri[;extensions=uri,...][;requiredExtensions=uri,...]";
        String[] parts = spec.split(";");
        String[] head = pair(PROP_RESOURCE_TYPES, expected, parts[0]);
        String schema = null;
        Map<String, ScimResourceType.Extension> extensions = new LinkedHashMap<>();
        try {
            for (int i = 1; i < parts.length; i++) {
                if (parts[i].isBlank()) {
                    continue;
                }
                String[] option = pair(PROP_RESOURCE_TYPES, expected, parts[i]);
                switch (option[0].toLowerCase(Locale.ROOT)) {
                    case "schema" -> schema = option[1];
                    case "extensions", "requiredextensions" -> {
                        boolean required = option[0].equalsIgnoreCase("requiredExtensions");
                        for (String uri : option[1].split(",")) {
                            if (!uri.isBlank()) {
                                String key = uri.strip().toLowerCase(Locale.ROOT);
                                ScimResourceType.Extension old = extensions.get(key);
                                extensions.put(key, new ScimResourceType.Extension(uri.strip(),
                                        required || old != null && old.required()));
                            }
                        }
                    }
                    default -> throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_RESOURCE_TYPES
                            + ": unknown option '" + option[0] + "' in '" + spec + "', expected " + expected);
                }
            }
            if (schema == null) {
                throw new ConnectorException(ErrorCode.CONFIGURATION,
                        PROP_RESOURCE_TYPES + ": missing schema in '" + spec + "', expected " + expected);
            }
            return new ScimResourceType(head[0], head[1], schema, List.copyOf(extensions.values()));
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    PROP_RESOURCE_TYPES + ": '" + spec + "': " + e.getMessage(), e);
        }
    }

    private static JsonNode readDefinitions(String value, int index) throws ConnectorException {
        String text = value.strip();
        boolean inline = text.startsWith("{") || text.startsWith("[");
        String source = inline ? "inline definition #" + index : "file '" + text + "'";
        try {
            if (!inline) {
                text = Files.readString(Path.of(text));
            }
            return Json.mapper().readTree(text);
        } catch (IOException | InvalidPathException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    PROP_SCHEMA_DEFINITIONS + ": cannot read " + source + ": " + e.getMessage(), e);
        } catch (JacksonException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    PROP_SCHEMA_DEFINITIONS + ": invalid JSON in " + source + ": " + e.getOriginalMessage(), e);
        }
    }

    private ScimSchemaModel buildModel(List<JsonNode> discovered) {
        ScimSchemaModel.Builder builder = ScimSchemaModel.builtIn().toBuilder();
        discovered.forEach(builder::definitions);
        definitions.forEach(builder::definitions);
        adjustments.forEach(a -> a.accept(builder));
        return builder.build();
    }

    /**
     * Returns the schema model. With {@value #PROP_DISCOVERY} {@code lazy}, the first call
     * discovers the definitions of the provider. Discovery failures are logged and fall back to
     * the built-in and configured definitions; failures that may be temporary (timeouts,
     * unavailable provider) are retried on the next call.
     *
     * @return the model, the built-in model before {@link #init}
     */
    protected ScimSchemaModel schemaModel() {
        ScimSchemaModel m = model;
        if (m != null) {
            return m;
        }
        ScimSchemaModel configured = configuredModel;
        if (configured == null) {
            return ScimSchemaModel.builtIn();
        }
        synchronized (this) {
            m = model;
            if (m != null) {
                return m;
            }
            RestClient c = client;
            if (c == null) {
                return configured;
            }
            List<JsonNode> discovered = new ArrayList<>();
            boolean retry = discover(c, "ResourceTypes", discovered) | discover(c, "Schemas", discovered);
            m = configured;
            if (!discovered.isEmpty()) {
                try {
                    m = buildModel(discovered);
                } catch (IllegalArgumentException e) {
                    logger.log(System.Logger.Level.WARNING, "SCIM schema discovery returned invalid definitions,"
                            + " using the built-in and configured definitions: {0}", e.getMessage());
                }
            }
            if (!retry) {
                model = m;
            }
            return m;
        }
    }

    /** Reads a discovery endpoint; returns {@code true} if the failure may be temporary. */
    private boolean discover(RestClient c, String path, List<JsonNode> discovered) {
        try {
            JsonNode document = RestClient.json(c.send(RestRequest.get(path).build()));
            ScimSchemaModel.builder().definitions(document);
            discovered.add(document);
            return false;
        } catch (ConnectorException e) {
            logger.log(System.Logger.Level.WARNING, "SCIM schema discovery of {0} failed, using the built-in"
                    + " and configured definitions: {1}", path, e.getMessage());
            return e.isRetryable();
        } catch (IllegalArgumentException e) {
            logger.log(System.Logger.Level.WARNING, "SCIM schema discovery of {0} returned invalid definitions,"
                    + " using the built-in and configured definitions: {1}", path, e.getMessage());
            return false;
        }
    }

    /**
     * Parses an attribute name of an object type with the schema model (see {@link ScimPath}).
     *
     * @param objectType the object type
     * @param name       the attribute name
     * @return the path
     * @throws IllegalArgumentException if the name is invalid
     */
    protected ScimPath resolve(@Nullable String objectType, String name) {
        return schemaModel().resolve(objectType, name);
    }


    /**
     * Returns the schema of the schema model (see {@link ScimSchemaModel#toSchema()}).
     *
     * @return the schema
     */
    @Override
    public Schema schema() {
        return schemaModel().toSchema();
    }

    /**
     * Creates the REST client. Override to add headers or a custom authentication. The client
     * logs to the context logger of {@link RestClient}; see {@link RestClient#PROP_LOG_BODIES}.
     *
     * @param config the configuration
     * @return the client
     * @throws ConnectorException if the configuration is invalid
     */
    protected RestClient createClient(ConnectorConfiguration config) throws ConnectorException {
        return RestClient.fromConfiguration(config)
                .errorMapper(ScimErrorMapper.INSTANCE)
                .defaultHeader("Accept", ACCEPT)
                .logger(wireLogger)
                .build();
    }

    /**
     * Sends a request with a JSON body using the configured content type
     * ({@value #PROP_CONTENT_TYPE}) and parses the response.
     *
     * @param method the HTTP method
     * @param path   the path relative to the base URL
     * @param body   the body
     * @return the JSON response, a missing node if empty
     * @throws ConnectorException if the request failed
     */
    protected final JsonNode sendJson(String method, String path, JsonNode body) throws ConnectorException {
        return RestClient.json(requireClient().send(RestRequest.method(method, path)
                .header("Accept", ACCEPT).json(body, contentType).build()));
    }

    /**
     * Returns the REST client.
     *
     * @return the client, available after {@link #init}
     */
    protected final RestClient client() {
        return client;
    }

    /**
     * Returns the configuration.
     *
     * @return the configuration, available after {@link #init}
     */
    protected final ConnectorConfiguration configuration() {
        return configuration;
    }

    /**
     * Returns the endpoint path of an object type, relative to the base URL.
     *
     * @param objectType the object type
     * @return the path
     */
    protected String endpoint(String objectType) {
        return schemaModel().endpoint(objectType);
    }

    /**
     * Returns the schema URIs written into new resources.
     *
     * @param objectType the object type
     * @return the schema URIs; empty to omit the {@code schemas} attribute
     */
    protected List<String> schemas(String objectType) {
        return schemaModel().schemas(objectType);
    }

    /**
     * Tells whether an attribute is multi-valued and must be sent as array.
     *
     * @param objectType the object type
     * @param attribute  the attribute name
     * @return {@code true} if multi-valued
     */
    protected boolean isMultiValued(String objectType, String attribute) {
        try {
            ScimSchemaModel m = schemaModel();
            return m.isMultiValued(objectType, m.resolve(objectType, attribute));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Returns the filter translator for attribute names without object type. Override to
     * customize filter translation; an overriding translator is used for all object types.
     *
     * @return the filter translator, available after {@link #init}
     */
    protected ScimFilterTranslator filterTranslator() {
        return filterTranslator;
    }

    /**
     * Returns the filter translator of an object type, which resolves names and value types
     * with the schema model of the type (see {@link #resolve}). If {@link #filterTranslator()}
     * is overridden, its translator is returned.
     *
     * @param objectType the object type
     * @return the filter translator
     */
    protected ScimFilterTranslator filterTranslator(@Nullable String objectType) {
        ScimFilterTranslator t = filterTranslator();
        return t != filterTranslator ? t : translator(objectType);
    }

    private ScimFilterTranslator translator(@Nullable String objectType) {
        return new ScimFilterTranslator(name -> resolve(objectType, name),
                p -> schemaModel().isNonString(objectType, p));
    }

    private RestClient requireClient() throws ConnectorException {
        RestClient c = client;
        if (c == null) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, "connector is not initialized or already closed");
        }
        return c;
    }

    @Override
    public void test() throws ConnectorException {
        requireClient().send(RestRequest.get(testPath).build());
    }

    /**
     * Creates a resource. On a User, values of {@code groups} or {@code groups.value} (group
     * ids) are not sent to the user endpoint; after the user has been created, it is added to
     * every group by a {@code PATCH} of the group's {@code members}.
     *
     * @param request the request
     * @return the id of the created resource
     * @throws ConnectorException if the request is invalid or a request fails; if a group
     *                            update fails, the user exists and the message names the groups
     *                            that were and were not changed
     */
    @Override
    public CreateResult create(CreateRequest request) throws ConnectorException {
        String type = request.objectType();
        ObjectNode resource;
        List<String> groupIds = new ArrayList<>();
        try {
            List<Attribute> others = new ArrayList<>();
            for (Attribute a : request.attributes()) {
                if (isMembership(type, a.name())) {
                    groupIds.addAll(ScimMembership.groupIds(a.values()));
                } else {
                    others.add(a);
                }
            }
            resource = toResource(others.size() == request.attributes().size() ? request
                    : new CreateRequest(type, request.identifier(), others, request.options()));
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, e.getMessage(), e);
        }
        String path = endpoint(type);
        JsonNode created = sendJson("POST", path, resource);
        String id = ScimResponses.requireResource(created, "POST " + path);
        if (!groupIds.isEmpty()) {
            ScimMembership.apply(this::sendJson, groupEndpoint(), id,
                    new ScimMembership.Change(Set.copyOf(groupIds), Set.of()), ScimConnector::encodeId);
        }
        return CreateResult.of(Identifier.of(id));
    }

    /**
     * Tells whether an attribute is the user-side membership ({@code groups} or
     * {@code groups.value}) of an object type with the core User schema.
     */
    private boolean isMembership(@Nullable String objectType, String name) {
        boolean user = schemaModel().resourceType(objectType)
                .map(t -> USER_SCHEMA.equalsIgnoreCase(t.schema())).orElse(false);
        if (!user) {
            return false;
        }
        ScimPath path;
        try {
            path = resolve(objectType, name);
        } catch (IllegalArgumentException e) {
            return false;
        }
        return ScimMembership.isMembership(path);
    }

    /** {@return the endpoint of the first object type with the core Group schema, by default {@code Groups}} */
    private String groupEndpoint() {
        ScimSchemaModel model = schemaModel();
        for (String objectType : model.objectTypes()) {
            if (model.resourceType(objectType).map(t -> GROUP_SCHEMA.equalsIgnoreCase(t.schema())).orElse(false)) {
                return model.endpoint(objectType);
            }
        }
        return "Groups";
    }

    /**
     * Builds the resource sent by {@link #create}: the attributes written with the schema
     * model (see {@link ScimPath}), and {@code schemas} with {@link #schemas} and the URIs of
     * the extensions that have values.
     *
     * @param request the create request
     * @return the resource
     * @throws IllegalArgumentException if an attribute name or value is invalid; {@link #create}
     *                                  reports it as {@link ErrorCode#INVALID_REQUEST}
     */
    protected ObjectNode toResource(CreateRequest request) {
        String type = request.objectType();
        List<Attribute> attributes = new ArrayList<>(request.attributes());
        if (createIdentifierAttribute != null && request.attribute(createIdentifierAttribute).isEmpty()) {
            attributes.add(Attribute.of(createIdentifierAttribute, request.identifier().value()));
        }
        return writer(type).toResource(attributes, schemas(type));
    }

    private ScimResourceWriter writer(String objectType) {
        return new ScimResourceWriter(schemaModel(), objectType, n -> resolve(objectType, n), strictSchema, inferValueTypes,
                p -> isMultiValued(objectType, p.canonicalName()));
    }

    @Override
    public SearchResult search(SearchRequest request, ResultHandler handler) throws ConnectorException {
        RestClient c = requireClient();
        String path = endpoint(request.objectType());
        if (request.base() != null && request.scope() == SearchScope.OBJECT) {
            RestResponse response = c.send(RestRequest.get(path + "/" + encodeId(request.base().value()))
                    .query("attributes", attributesParameter(request)).accept(404).build());
            if (response.statusCode() != 404) {
                ConnectorObject object = toConnectorObject(request, RestClient.json(response));
                if (request.filter() == null || FilterEvaluator.matches(request.filter(), object)) {
                    handler.handle(object);
                }
            }
            return SearchResult.done();
        }
        String filter;
        try {
            filter = request.filter() == null ? null : filterTranslator(request.objectType()).translate(request.filter());
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, e.getMessage(), e);
        }
        long startIndex = PageCookies.offset(request.pageCookie(), 1);
        int count = request.pageSize() > 0 ? request.pageSize() : defaultPageSize;
        while (true) {
            JsonNode page = RestClient.json(c.send(RestRequest.get(path)
                    .query("filter", filter)
                    .query("attributes", attributesParameter(request))
                    .query("startIndex", startIndex)
                    .query("count", count)
                    .build()));
            List<JsonNode> resources = ScimResponses.resources(page, startIndex);
            int received = 0;
            for (JsonNode resource : resources) {
                received++;
                if (!handler.handle(toConnectorObject(request, resource))) {
                    return SearchResult.done();
                }
            }
            OptionalLong total = ScimResponses.number(page, "totalResults");
            long next = startIndex + received;
            boolean done = total.isPresent()
                    ? (received == 0 || next > total.getAsLong())
                    : received == 0;
            if (done) {
                return SearchResult.done();
            }
            if (request.pageSize() > 0) {
                return SearchResult.nextPage(PageCookies.ofOffset(next));
            }
            startIndex = next;
        }
    }

    private @Nullable String attributesParameter(SearchRequest request) {
        if (request.attributesToGet().isEmpty()) {
            return null;
        }
        Set<String> entries = new java.util.LinkedHashSet<>();
        for (String name : request.attributesToGet()) {
            try {
                entries.add(resolve(request.objectType(), name).attributesParameter());
            } catch (IllegalArgumentException e) {
                // not a SCIM attribute; never returned
            }
        }
        return entries.isEmpty() ? "id" : String.join(",", entries);
    }

    /**
     * Converts a SCIM resource into a connector object, with the names the write path accepts:
     * typed elements as {@code emails@work} or {@code addresses@home.locality}, untyped elements
     * and reference attributes as {@code members.value}, extension attributes as
     * {@code urn:…:employeeNumber}, and sub-attributes of singular complex attributes as
     * {@code name.givenName}. Elements of multi-valued complex attributes are also returned as
     * JSON object strings under the bare name (e.g. {@code emails}) if that name is requested
     * explicitly.
     *
     * @param request  the search request
     * @param resource the resource
     * @return the object
     * @throws ConnectorException if the resource is not an object or has no id
     */
    protected ConnectorObject toConnectorObject(SearchRequest request, JsonNode resource) throws ConnectorException {
        String id = ScimResponses.requireResource(resource, "the SCIM provider");
        String type = request.objectType();
        ConnectorObject.Builder builder = ConnectorObject.builder(type, Identifier.of(id));
        ScimResourceReader reader = new ScimResourceReader(schemaModel(), type, n -> resolve(type, n),
                request.attributesToGet());
        for (Attribute a : reader.toAttributes(resource)) {
            builder.attribute(a);
        }
        return builder.build();
    }

    /**
     * Updates a resource with {@code PATCH}, or with {@code PUT} if {@value #PROP_UPDATE_METHOD} is
     * {@code put}. On a User, modifications of {@code groups} or {@code groups.value} (group ids) are
     * not sent to the user endpoint, but as one {@code PATCH} of {@code members} per changed
     * group, after the user has been updated. {@code REPLACE}, and {@code DELETE} without
     * values, compare with the current {@code groups} of the user.
     *
     * @param request the request
     * @return the result
     * @throws ConnectorException if the request is invalid or a request fails; if a group
     *                            update fails, the message names the groups that were and were
     *                            not changed
     */
    @Override
    public UpdateResult update(UpdateRequest request) throws ConnectorException {
        RestClient c = requireClient();
        if (request.modifications().isEmpty()) {
            return UpdateResult.unchanged();
        }
        String type = request.objectType();
        String id = request.identifier().value();
        String path = endpoint(type) + "/" + encodeId(id);
        List<Modification> membership = new ArrayList<>();
        List<Modification> others = new ArrayList<>();
        try {
            for (Modification m : request.modifications()) {
                if (isMembership(type, m.attributeName())) {
                    ScimMembership.groupIds(m.values());
                    membership.add(m);
                } else {
                    others.add(m);
                }
            }
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, e.getMessage(), e);
        }
        ObjectNode current = null;
        if (usePut) {
            JsonNode read = RestClient.json(c.send(RestRequest.get(path).build()));
            ScimResponses.requireResource(read, "GET " + path);
            current = (ObjectNode) read;
        }
        ScimMembership.Change change = null;
        if (!membership.isEmpty()) {
            JsonNode user = current;
            change = ScimMembership.change(membership, () -> ScimMembership.currentGroups(user != null ? user
                    : RestClient.json(c.send(RestRequest.get(path).query("attributes", ScimMembership.GROUPS).build()))));
        }
        if (current != null && !others.isEmpty()) {
            ObjectNode resource = current;
            resource.remove("meta");
            if (isMembership(type, ScimMembership.GROUPS)) {
                resource.remove(ScimMembership.GROUPS);
            }
            try {
                writer(type).apply(resource, others, schemas(type));
            } catch (IllegalArgumentException e) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST, e.getMessage(), e);
            }
            sendJson("PUT", path, resource);
        } else if (current == null) {
            ObjectNode patch;
            try {
                patch = ScimPatch.build(others, writer(type), typedRemoveAdd);
            } catch (IllegalArgumentException e) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST, e.getMessage(), e);
            }
            if (ScimPatch.hasOperations(patch)) {
                sendJson("PATCH", path, patch);
            }
        }
        if (change != null && !change.isEmpty()) {
            ScimMembership.apply(this::sendJson, groupEndpoint(), id, change, ScimConnector::encodeId);
        }
        return UpdateResult.unchanged();
    }

    @Override
    public void delete(DeleteRequest request) throws ConnectorException {
        requireClient().delete(endpoint(request.objectType()) + "/" + encodeId(request.identifier().value()));
    }

    private static String encodeId(String id) {
        return java.net.URLEncoder.encode(id, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
    }

    @Override
    public void close() {
        RestClient c = client;
        client = null;
        if (c != null) {
            c.close();
        }
    }
}
