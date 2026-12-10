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
import java.util.*;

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
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.AttributeProjection;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.FilterEvaluator;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.ModificationApplier;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;
import solutions.dirx.identity.connector.sdk.api.spi.ConnectorInfo;
import solutions.dirx.identity.connector.sdk.rest.Json;
import solutions.dirx.identity.connector.sdk.rest.PageCookies;
import solutions.dirx.identity.connector.sdk.rest.RestClient;
import solutions.dirx.identity.connector.sdk.rest.RestRequest;
import solutions.dirx.identity.connector.sdk.rest.RestResponse;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A generic SCIM 2.0 connector (RFC 7643/7644). It can be used as is or subclassed to adapt
 * it to a specific service provider.
 *
 * <p>Input and output use the structured attribute model: top-level attributes such as
 * {@code userName}, complex attributes as {@link solutions.dirx.identity.connector.sdk.api.model.ComplexValue}
 * ({@code name}, the elements of {@code emails}), and extension attributes qualified with the
 * schema URI ({@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:employeeNumber}).
 * Names qualified with the core schema URI are accepted. Values are converted with
 * {@link solutions.dirx.identity.connector.sdk.api.model.ValueConversion} to the types of the
 * schema model and written as JSON strings, booleans, numbers and objects; values that do not fit
 * fail with {@link ErrorCode#SCHEMA_VIOLATION}.
 *
 * <p>Objects are identified by the SCIM {@code id}. Resources are read into the same model (see
 * {@link #toConnectorObject}). Requested attributes ({@code attr} or {@code attr.sub}) are sent
 * as {@code attributes} parameter and applied to the result with
 * {@link AttributeProjection}. Filters are translated by {@link ScimFilterTranslator};
 * {@link solutions.dirx.identity.connector.sdk.api.model.SearchFilter.ElementMatch} becomes a value
 * path ({@code emails[type eq "work" and value eq "x"]}). Searches use index-based paging.
 *
 * <p>Updates are sent as one {@code PATCH} request with one operation per {@link Modification}
 * (see {@link ScimPatch}), as read-modify-write {@code PUT}, or, with
 * {@value #PROP_VALUE_PATH_PATCH} {@code replaceAttribute}, as read-modify-{@code PATCH} for
 * providers without value path support (see {@link #update}).
 *
 * <p>Group membership is written on a Group as {@code members}, or on a User as {@code groups}
 * ({@code ComplexValue{value=<groupId>}} or group ids). Because {@code groups} is read-only,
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
 * <tr><td>{@value #PROP_VALUE_PATH_PATCH}</td><td>{@code native}</td>
 *     <td>{@code native} sends modifications with selectors ({@code emails[type eq "work"]}) as
 *         PATCH value paths; {@code replaceAttribute}, for providers without value path support or
 *         that answer unmatched {@code remove}s with {@code noTarget}, reads the touched attributes,
 *         applies the modifications with {@link ModificationApplier} and sends one {@code replace}
 *         or {@code remove} per touched attribute, with {@code If-Match} if the provider returned
 *         an {@code ETag}; without {@code ETag}, a concurrent write between read and PATCH can be
 *         overwritten</td></tr>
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
 * <p>The revision 1 properties {@code scim.attributeAliases} (now {@code flat.attributeAliases}
 * of the flat projection) and {@code scim.typedReplace} (now {@value #PROP_VALUE_PATH_PATCH}) are
 * rejected with {@link ErrorCode#CONFIGURATION}.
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
    /** Property: PATCH of modifications with selectors ({@code native} or {@code replaceAttribute}). */
    public static final String PROP_VALUE_PATH_PATCH = "scim.valuePathPatch";

    private static final String REMOVED_ATTRIBUTE_ALIASES = "scim.attributeAliases";
    private static final String REMOVED_TYPED_REPLACE = "scim.typedReplace";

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
    private boolean replaceAttribute;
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
        if (configuration.get(REMOVED_ATTRIBUTE_ALIASES).isPresent()) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, REMOVED_ATTRIBUTE_ALIASES
                    + " is no longer supported; use flat.attributeAliases of the flat projection");
        }
        if (configuration.get(REMOVED_TYPED_REPLACE).isPresent()) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, REMOVED_TYPED_REPLACE + " is no longer supported; use "
                    + PROP_VALUE_PATH_PATCH + " (filter: native, removeAdd: replaceAttribute)");
        }
        for (String spec : configuration.getList(PROP_RESOURCE_TYPES)) {
            ScimResourceType type = resourceType(spec);
            adjustments.add(b -> b.resourceType(type));
        }
        for (String mapping : configuration.getList(PROP_ENDPOINTS)) {
            String[] pair = pair(PROP_ENDPOINTS, "objectType=path", mapping);
            adjustments.add(b -> b.endpoint(pair[0], pair[1]));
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
        String valuePathPatch = configuration.get(PROP_VALUE_PATH_PATCH).orElse("native").strip();
        if (!valuePathPatch.equalsIgnoreCase("native") && !valuePathPatch.equalsIgnoreCase("replaceAttribute")) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_VALUE_PATH_PATCH
                    + " must be 'native' or 'replaceAttribute' but is '" + valuePathPatch + "'");
        }
        replaceAttribute = valuePathPatch.equalsIgnoreCase("replaceAttribute");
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
                                extensions.compute(key, (k, old) -> new ScimResourceType.Extension(uri.strip(),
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
     * Resolves a path of an object type with the schema model (see {@link ScimSchemaModel#resolve}):
     * names qualified with the core schema URI become simple names, and attribute and
     * sub-attribute names get the case of the schema definitions. Used for the attributes of
     * create requests, the paths of modifications and requested attributes.
     *
     * @param objectType the object type
     * @param path       the path
     * @return the resolved path
     */
    protected AttributePath resolve(@Nullable String objectType, AttributePath path) {
        return schemaModel().resolve(objectType, path);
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
        return send(method, path, body, null);
    }

    private JsonNode send(String method, String path, JsonNode body, @Nullable String ifMatch) throws ConnectorException {
        RestRequest.Builder request = RestRequest.method(method, path).header("Accept", ACCEPT).json(body, contentType);
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return RestClient.json(requireClient().send(request.build()));
    }

    /**
     * Returns the REST client.
     *
     * @return the client, available after {@link #init}
     */
    protected final @Nullable RestClient client() {
        return client;
    }

    /**
     * Returns the configuration.
     *
     * @return the configuration, available after {@link #init}
     */
    protected final @Nullable ConnectorConfiguration configuration() {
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
            return m.isMultiValued(objectType, m.resolve(objectType, AttributePath.parse(attribute)).attribute());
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
    protected @Nullable ScimFilterTranslator filterTranslator() {
        return filterTranslator;
    }

    /**
     * Returns the filter translator of an object type, which resolves names and value types
     * with the schema model of the type. If {@link #filterTranslator()} is overridden, its
     * translator is returned. The translator also renders the paths of PATCH operations.
     *
     * @param objectType the object type
     * @return the filter translator
     */
    protected @Nullable ScimFilterTranslator filterTranslator(@Nullable String objectType) {
        ScimFilterTranslator t = filterTranslator();
        return t != filterTranslator ? t : translator(objectType);
    }

    private ScimFilterTranslator translator(@Nullable String objectType) {
        return new ScimFilterTranslator(schemaModel(), objectType);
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
        RestClient c = requireClient();
        assert testPath != null;
        c.send(RestRequest.get(testPath).build());
    }

    /**
     * Creates a resource. On a User, the values of {@code groups} ({@code ComplexValue{value=<groupId>}}
     * or group ids) are not sent to the user endpoint; after the user has been created, it is
     * added to every group by a {@code PATCH} of the group's {@code members}.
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
        List<Modification> membership = new ArrayList<>();
        List<Attribute> others = new ArrayList<>();
        boolean user = isUser(type);
        for (Attribute a : request.attributes()) {
            if (user && !a.values().isEmpty() && ScimMembership.isMembership(resolvePath(type, a.name()))) {
                membership.add(new Modification(Modification.Operation.ADD, AttributePath.of(ScimMembership.GROUPS),
                        a.values()));
            } else {
                others.add(a);
            }
        }
        ScimMembership.Change change = membership.isEmpty() ? null : ScimMembership.change(membership, Set::of);
        try {
            resource = toResource(others.size() == request.attributes().size() ? request
                    : new CreateRequest(type, request.identifier(), others, request.options()));
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, e.getMessage(), e);
        }
        assert type != null;
        String path = endpoint(type);
        JsonNode created = sendJson("POST", path, resource);
        String id = ScimResponses.requireResource(created, "POST " + path);
        if (change != null && !change.isEmpty()) {
            ScimMembership.apply(this::sendJson, groupEndpoint(), id, change, ScimConnector::encodeId);
        }
        return CreateResult.of(Identifier.of(id));
    }

    private AttributePath resolvePath(@Nullable String objectType, String name) throws ConnectorException {
        try {
            return resolve(objectType, AttributePath.parse(name));
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, e.getMessage(), e);
        }
    }

    /** Tells whether an object type has the core User schema, whose {@code groups} is the user-side membership. */
    private boolean isUser(@Nullable String objectType) {
        return schemaModel().resourceType(objectType).map(t -> USER_SCHEMA.equalsIgnoreCase(t.schema())).orElse(false);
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
     * Builds the resource sent by {@link #create}: the attributes written with the types of the
     * schema model (see {@link ScimResourceWriter}), and {@code schemas} with {@link #schemas} and
     * the URIs of the extensions that have values.
     *
     * @param request the create request
     * @return the resource
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} if an attribute name or the
     *                            number of values is invalid, {@link ErrorCode#SCHEMA_VIOLATION}
     *                            if a value does not fit the type
     */
    protected ObjectNode toResource(CreateRequest request) throws ConnectorException {
        String type = request.objectType();
        List<Attribute> attributes = new ArrayList<>(request.attributes());
        if (createIdentifierAttribute != null && request.attribute(createIdentifierAttribute).isEmpty()) {
            attributes.add(Attribute.of(createIdentifierAttribute, request.identifier().value()));
        }
        assert type != null;
        return writer(type).toResource(attributes, schemas(type));
    }

    private ScimResourceWriter writer(@Nullable String objectType) {
        return new ScimResourceWriter(schemaModel(), objectType, strictSchema, inferValueTypes,
                p -> resolve(objectType, p));
    }

    @Override
    public SearchResult search(SearchRequest request, ResultHandler handler) throws ConnectorException {
        RestClient c = requireClient();
        String type = request.objectType();
        assert type != null;
        String path = endpoint(type);
        Set<String> projection = requestedAttributes(request);
        String attributes = projection.isEmpty() ? null : String.join(",", projection);
        if (request.base() != null && request.scope() == SearchScope.OBJECT) {
            RestResponse response = c.send(RestRequest.get(path + "/" + encodeId(request.base().value()))
                    .query("attributes", request.filter() == null ? attributes : null).accept(404).build());
            if (response.statusCode() != 404) {
                ConnectorObject object = toConnectorObject(request, RestClient.json(response));
                if (FilterEvaluator.matches(request.filter(), object, schemaModel().objectClass(type))) {
                    handler.handle(project(object, projection));
                }
            }
            return SearchResult.done();
        }
        String filter;
        try {
            filter = request.filter() == null ? null : Objects.requireNonNull(filterTranslator(type)).translate(request.filter());
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, e.getMessage(), e);
        }
        long startIndex = PageCookies.offset(request.pageCookie(), 1);
        int count = request.pageSize() > 0 ? request.pageSize() : defaultPageSize;
        while (true) {
            JsonNode page = RestClient.json(c.send(RestRequest.get(path)
                    .query("filter", filter)
                    .query("attributes", attributes)
                    .query("startIndex", startIndex)
                    .query("count", count)
                    .build()));
            List<JsonNode> resources = ScimResponses.resources(page, startIndex);
            int received = 0;
            for (JsonNode resource : resources) {
                received++;
                if (!handler.handle(project(toConnectorObject(request, resource), projection))) {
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

    /**
     * Returns the {@code attributes} parameter entries of the requested attributes: the resolved
     * {@code attr} or {@code attr.sub}; {@code id} if none is a valid name.
     */
    private Set<String> requestedAttributes(SearchRequest request) {
        if (request.attributesToGet().isEmpty()) {
            return Set.of();
        }
        Set<String> entries = new LinkedHashSet<>();
        for (String name : request.attributesToGet()) {
            try {
                AttributePath p = resolve(request.objectType(), AttributePath.parse(name));
                entries.add(ScimPaths.attributesEntry(p));
            } catch (IllegalArgumentException e) {
                // not a SCIM attribute; never returned
            }
        }
        return entries.isEmpty() ? Set.of("id") : entries;
    }

    private static ConnectorObject project(ConnectorObject object, Set<String> projection) {
        return projection.isEmpty() ? object : AttributeProjection.project(object, projection);
    }

    /**
     * Converts a SCIM resource into a connector object (see {@link ScimResourceReader}): complex
     * attributes as {@link solutions.dirx.identity.connector.sdk.api.model.ComplexValue}s,
     * extension attributes under their qualified names ({@code urn:…:User:employeeNumber}),
     * values by schema type. The search applies the requested attributes to the result.
     *
     * @param request  the search request
     * @param resource the resource
     * @return the object with all attributes of the resource
     * @throws ConnectorException if the resource is not an object or has no id
     */
    protected ConnectorObject toConnectorObject(SearchRequest request, JsonNode resource) throws ConnectorException {
        String id = ScimResponses.requireResource(resource, "the SCIM provider");
        String type = request.objectType();
        return new ConnectorObject(type, Identifier.of(id), new ScimResourceReader(schemaModel(), type)
                .toAttributes(resource));
    }

    /** A read resource with its entity tag. */
    private record Snapshot(JsonNode resource, ConnectorObject object, @Nullable String etag) {
    }

    private Snapshot read(String type, String id, String path, @Nullable String attributes) throws ConnectorException {
        RestResponse response = requireClient().send(RestRequest.get(path).query("attributes", attributes).build());
        JsonNode resource = RestClient.json(response);
        ScimResponses.requireResource(resource, "GET " + path);
        JsonNode version = resource.path("meta").path("version");
        String etag = response.header("ETag").orElse(version.isString() ? version.asString() : null);
        ConnectorObject object = new ConnectorObject(type, Identifier.of(id),
                new ScimResourceReader(schemaModel(), type).toAttributes(resource));
        return new Snapshot(resource, object, etag);
    }

    /**
     * Updates a resource. All modifications except membership go into one request:
     * <ul>
     * <li>by default one {@code PATCH} with one operation per modification (see {@link ScimPatch});</li>
     * <li>with {@value #PROP_UPDATE_METHOD} {@code put}, the resource is read, the modifications are
     *     applied with {@link ModificationApplier}, and the changed attributes are sent with
     *     {@code PUT} ({@code If-Match} if the provider returned an {@code ETag});</li>
     * <li>with {@value #PROP_VALUE_PATH_PATCH} {@code replaceAttribute} and a modification with a
     *     selector, the touched attributes are read and the modifications applied with
     *     {@link ModificationApplier}; one {@code PATCH} replaces or removes every touched attribute
     *     ({@code If-Match} if the provider returned an {@code ETag}). A failure of the applier
     *     ends the update before anything is sent.</li>
     * </ul>
     * On a User, modifications of {@code groups} are not sent to the user endpoint, but as one
     * {@code PATCH} of {@code members} per changed group, after the user has been updated (see
     * {@link ScimMembership}): ADD and REPLACE of {@code groups}, REMOVE of {@code groups}, and
     * REMOVE of {@code groups[value eq "<groupId>" or …]}; REPLACE and REMOVE compare with the
     * current {@code groups} of the user.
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
        assert type != null;
        String path = endpoint(type) + "/" + encodeId(id);
        ScimResourceWriter writer = writer(type);
        boolean user = isUser(type);
        List<Modification> membership = new ArrayList<>();
        List<Modification> others = new ArrayList<>();
        for (Modification m : request.modifications()) {
            AttributePath resolved = writer.resolve(m.path());
            Modification r = new Modification(m.operation(), resolved, m.values());
            if (user && ScimMembership.isMembership(resolved)) {
                membership.add(r);
            } else {
                others.add(r);
            }
        }
        Snapshot snapshot = null;
        if (usePut && !others.isEmpty()) {
            snapshot = read(type, id, path, null);
            sendPut(type, path, snapshot, others, user);
        } else if (replaceAttribute && others.stream().anyMatch(m -> m.path().hasSelector())) {
            sendReplaceAttribute(type, id, path, others, writer);
        } else if (!others.isEmpty()) {
            ScimFilterTranslator translator = filterTranslator(type);
            assert translator != null;
            ObjectNode patch = ScimPatch.build(others, writer, translator);
            if (ScimPatch.hasOperations(patch)) {
                sendJson("PATCH", path, patch);
            }
        }
        if (!membership.isEmpty()) {
            JsonNode known = snapshot == null ? null : snapshot.resource();
            ScimMembership.Change change = ScimMembership.change(membership, () -> ScimMembership.currentGroups(
                    known != null ? known : RestClient.json(c.send(RestRequest.get(path)
                            .query("attributes", ScimMembership.GROUPS).build()))));
            if (!change.isEmpty()) {
                ScimMembership.apply(this::sendJson, groupEndpoint(), id, change, ScimConnector::encodeId);
            }
        }
        return UpdateResult.unchanged();
    }

    /** Applies the modifications to the read resource and sends the changed top-level attributes with PUT. */
    private void sendPut(String type, String path, Snapshot snapshot, List<Modification> modifications, boolean user)
            throws ConnectorException {
        ConnectorObject result = ModificationApplier.apply(snapshot.object(), modifications,
                schemaModel().objectClass(type));
        ObjectNode body = ((ObjectNode) snapshot.resource()).deepCopy();
        body.remove("meta");
        if (user) {
            removeTopLevel(body, ScimMembership.GROUPS);
        }
        List<String> schemas = new ArrayList<>();
        body.path("schemas").values().forEach(s -> schemas.add(s.asString("")));
        if (schemas.isEmpty()) {
            schemas.addAll(schemas(type));
        }
        ScimResourceWriter writer = new ScimResourceWriter(schemaModel(), type, false, inferValueTypes, p -> p);
        for (String attribute : touched(modifications)) {
            removeTopLevel(body, attribute);
            Optional<Attribute> value = result.attribute(attribute);
            if (value.isPresent()) {
                ScimResourceWriter.put(body, value.get().name(), writer.attributeValue(value.get().name(),
                        value.get().values()), schemas);
            } else if (attribute.lastIndexOf(':') > 0) {
                String uri = attribute.substring(0, attribute.lastIndexOf(':'));
                boolean present = false;
                for (String name : body.propertyNames()) {
                    present |= name.equalsIgnoreCase(uri);
                }
                if (!present) {
                    schemas.removeIf(uri::equalsIgnoreCase);
                }
            }
        }
        setSchemas(body, schemas);
        send("PUT", path, body, snapshot.etag());
    }

    /**
     * Reads the touched attributes, applies the modifications and sends one {@code replace} or
     * {@code remove} per touched attribute.
     */
    private void sendReplaceAttribute(String type, String id, String path, List<Modification> modifications,
                                      ScimResourceWriter writer) throws ConnectorException {
        List<String> touched = touched(modifications);
        Snapshot snapshot = read(type, id, path, String.join(",", touched));
        ObjectClassInfo objectClass = schemaModel().objectClass(type);
        ConnectorObject result = ModificationApplier.apply(snapshot.object(), modifications, objectClass);
        List<Modification> replace = new ArrayList<>();
        for (String attribute : touched) {
            Optional<Attribute> after = result.attribute(attribute);
            Optional<Attribute> before = snapshot.object().attribute(attribute);
            if (after.isPresent() && before.isPresent() && after.get().values().equals(before.get().values())) {
                continue;
            }
            if (after.isPresent()) {
                if (before.isPresent() && dropsSubAttributes(type, attribute, before.get(), after.get())) {
                    // replace merges the sub-attributes of a single-valued complex attribute (RFC 7644 3.5.2.3)
                    replace.add(Modification.remove(AttributePath.of(attribute)));
                }
                replace.add(new Modification(Modification.Operation.REPLACE, AttributePath.of(after.get().name()),
                        after.get().values()));
            } else if (before.isPresent()) {
                replace.add(Modification.remove(AttributePath.of(attribute)));
            }
        }
        if (!replace.isEmpty()) {
            ScimFilterTranslator translator = filterTranslator(type);
            assert translator != null;
            send("PATCH", path, ScimPatch.build(replace, writer, translator), snapshot.etag());
        }
    }

    /** Tells whether the final value of a single-valued complex attribute lacks sub-attributes it had. */
    private boolean dropsSubAttributes(String type, String attribute, Attribute before, Attribute after) {
        if (schemaModel().isMultiValued(type, attribute) || before.values().size() != 1
                || after.values().size() != 1 || !(before.values().getFirst() instanceof ComplexValue(
                List<Attribute> attributes
        ))
                || !(after.values().getFirst() instanceof ComplexValue now)) {
            return false;
        }
        return attributes.stream().anyMatch(a -> now.attribute(a.name()).isEmpty());
    }

    /** {@return the distinct top-level attributes of modifications, in order} */
    private static List<String> touched(List<Modification> modifications) {
        List<String> result = new ArrayList<>();
        for (Modification m : modifications) {
            String attribute = m.path().attribute();
            if (result.stream().noneMatch(attribute::equalsIgnoreCase)) {
                result.add(attribute);
            }
        }
        return result;
    }

    /** Removes a top-level attribute, or an attribute of an extension object, ignoring case. */
    private static void removeTopLevel(ObjectNode resource, String attribute) {
        int colon = attribute.lastIndexOf(':');
        ObjectNode container = resource;
        String name = attribute;
        String uri = null;
        if (colon > 0) {
            uri = attribute.substring(0, colon);
            name = attribute.substring(colon + 1);
            container = null;
            for (Map.Entry<String, JsonNode> e : resource.properties()) {
                if (e.getKey().equalsIgnoreCase(uri) && e.getValue().isObject()) {
                    container = (ObjectNode) e.getValue();
                    uri = e.getKey();
                }
            }
            if (container == null) {
                return;
            }
        }
        List<String> keys = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : container.properties()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                keys.add(e.getKey());
            }
        }
        container.remove(keys);
        if (uri != null && container.isEmpty()) {
            resource.remove(uri);
        }
    }

    private static void setSchemas(ObjectNode resource, List<String> schemas) {
        if (schemas.isEmpty()) {
            return;
        }
        ArrayNode array = Json.mapper().createArrayNode();
        schemas.forEach(array::add);
        resource.set("schemas", array);
    }

    @Override
    public void delete(DeleteRequest request) throws ConnectorException {
        assert request.objectType() != null;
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
