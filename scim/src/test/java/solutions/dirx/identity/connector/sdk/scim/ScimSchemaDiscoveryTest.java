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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Schema model of the connector: discovery, definition files and property adjustments. */
class ScimSchemaDiscoveryTest {

    private static final String ACME = "urn:acme:scim:schemas:2.0:User";
    private static final String RESOURCE_TYPES = """
            {'schemas': ['urn:ietf:params:scim:api:messages:2.0:ListResponse'], 'totalResults': 1, 'Resources': [
              {'schemas': ['urn:ietf:params:scim:schemas:core:2.0:ResourceType'], 'id': 'User', 'name': 'User',
               'endpoint': '/Users', 'schema': 'urn:ietf:params:scim:schemas:core:2.0:User',
               'schemaExtensions': [{'schema': 'urn:acme:scim:schemas:2.0:User', 'required': true}]}]}
            """;
    private static final String SCHEMAS = """
            {'schemas': ['urn:ietf:params:scim:api:messages:2.0:ListResponse'], 'totalResults': 1, 'Resources': [
              {'schemas': ['urn:ietf:params:scim:schemas:core:2.0:Schema'], 'id': 'urn:acme:scim:schemas:2.0:User',
               'attributes': [{'name': 'costCenter', 'type': 'integer'}]}]}
            """;

    private FakeScimServer server;
    private ScimConnector connector;

    @BeforeEach
    void start() throws IOException {
        server = new FakeScimServer();
    }

    @AfterEach
    void stop() {
        if (connector != null) {
            connector.close();
        }
        server.close();
    }

    private static JsonNode json(String text) {
        return Json.mapper().readTree(text.replace('\'', '"'));
    }

    private ScimConnector connector(String... properties) throws ConnectorException {
        MapConnectorConfiguration.Builder config = MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().url(server.baseUri().toString()).build())
                .property("maxRetries", "0");
        for (int i = 0; i < properties.length; i += 2) {
            config.property(properties[i], properties[i + 1]);
        }
        connector = new ScimConnector();
        connector.init(ConnectorContext.of("test", config.build()));
        return connector;
    }

    private long discoveryRequests() {
        synchronized (server.requests) {
            return server.requests.stream()
                    .filter(r -> r.uri().endsWith("/ResourceTypes") || r.uri().endsWith("/Schemas"))
                    .count();
        }
    }

    private ObjectNode created() {
        return server.users().values().iterator().next();
    }

    private void createUser() throws ConnectorException {
        connector.create(new CreateRequest("User", Identifier.of("u1"), List.of(Attribute.of("userName", "u1"))));
    }

    @Test
    void discoversDefinitionsLazilyOnce() throws ConnectorException {
        server.discovery(json(RESOURCE_TYPES), json(SCHEMAS));
        connector();
        assertEquals(0, discoveryRequests(), "lazy discovery waits for the first operation");
        Schema.ObjectClassInfo user = connector.schema().objectClass("User").orElseThrow();
        assertEquals(Schema.AttributeType.LONG, user.attribute(ACME + ":costCenter").orElseThrow().type());
        assertTrue(user.attribute("emails@work").isPresent(), "built-in definitions are kept");
        createUser();
        assertEquals(2, discoveryRequests());
        assertEquals(List.of(ScimConnector.USER_SCHEMA, ACME), connector.schemas("User"));
        assertEquals("[\"" + ScimConnector.USER_SCHEMA + "\",\"" + ACME + "\"]", created().get("schemas").toString());
    }

    @Test
    void discoversOnInit() throws ConnectorException {
        server.discovery(json(RESOURCE_TYPES), json(SCHEMAS));
        connector(ScimConnector.PROP_DISCOVERY, "init");
        assertEquals(2, discoveryRequests());
        connector.schema();
        assertEquals(2, discoveryRequests());
    }

    @Test
    void fallsBackToBuiltInDefinitionsWhenDiscoveryIsUnsupported() throws ConnectorException {
        connector();
        createUser();
        connector.schema();
        assertEquals(2, discoveryRequests(), "permanent failures are not retried");
        assertEquals(List.of(ScimConnector.USER_SCHEMA), connector.schemas("User"));
        assertEquals("[\"" + ScimConnector.USER_SCHEMA + "\"]", created().get("schemas").toString());
    }

    @Test
    void retriesDiscoveryAfterTemporaryFailures() throws ConnectorException {
        server.discoveryStatus(503);
        connector();
        assertTrue(connector.schema().objectClass("User").orElseThrow().attribute(ACME + ":costCenter").isEmpty());
        assertEquals(2, discoveryRequests());
        server.discoveryStatus(0);
        server.discovery(json(RESOURCE_TYPES), json(SCHEMAS));
        assertTrue(connector.schema().objectClass("User").orElseThrow().attribute(ACME + ":costCenter").isPresent());
        assertEquals(4, discoveryRequests());
        connector.schema();
        assertEquals(4, discoveryRequests());
    }

    @Test
    void ignoresInvalidDiscoveryDocuments() throws ConnectorException {
        server.discovery(json(RESOURCE_TYPES), json("{'Resources': [{'id': 'urn:x:y', 'attributes': 'none'}]}"));
        connector();
        assertEquals(List.of(ScimConnector.USER_SCHEMA, ACME), connector.schemas("User"),
                "the valid resource types are used");
        assertTrue(connector.schema().objectClass("User").orElseThrow().attribute("emails").isPresent());
    }

    @Test
    void usesConfiguredDefinitionsWithoutDiscovery(@TempDir Path dir) throws ConnectorException, IOException {
        Path file = dir.resolve("schemas.json");
        Files.writeString(file, ("[" + RESOURCE_TYPES + "," + SCHEMAS.replace("integer", "boolean") + "]")
                .replace('\'', '"'));
        connector(ScimConnector.PROP_DISCOVERY, "off",
                ScimConnector.PROP_SCHEMA_DEFINITIONS, RESOURCE_TYPES.replace('\'', '"'));
        assertEquals(List.of(ScimConnector.USER_SCHEMA, ACME), connector.schemas("User"));
        connector.close();
        connector(ScimConnector.PROP_DISCOVERY, "off", ScimConnector.PROP_SCHEMA_DEFINITIONS, file.toString());
        assertEquals(Schema.AttributeType.BOOLEAN,
                connector.schema().objectClass("User").orElseThrow().attribute(ACME + ":costCenter").orElseThrow().type());
        createUser();
        assertEquals(0, discoveryRequests());
    }

    @Test
    void configuredDefinitionsOverrideDiscoveredOnes() throws ConnectorException {
        server.discovery(json(RESOURCE_TYPES), json(SCHEMAS));
        connector(ScimConnector.PROP_SCHEMA_DEFINITIONS,
                "{\"id\": \"" + ACME + "\", \"attributes\": [{\"name\": \"costCenter\", \"type\": \"string\"}]}",
                ScimConnector.PROP_ATTRIBUTE_TYPES, "nickName=boolean");
        Schema.ObjectClassInfo user = connector.schema().objectClass("User").orElseThrow();
        assertEquals(Schema.AttributeType.STRING, user.attribute(ACME + ":costCenter").orElseThrow().type());
        assertEquals(Schema.AttributeType.BOOLEAN, user.attribute("nickName").orElseThrow().type());
    }

    @Test
    void multiValuedAttributesAreAdditive() throws ConnectorException {
        connector(ScimConnector.PROP_MULTI_VALUED, "proxyAddresses", ScimConnector.PROP_ENDPOINTS, "Account=Users");
        ObjectNode resource = connector.toResource(new CreateRequest("Account", Identifier.of("a"), List.of(
                Attribute.of("proxyAddresses", "smtp:a@example.com"), Attribute.of("emails", "{\"value\":\"a@x\"}"))));
        assertTrue(resource.get("proxyAddresses").isArray());
        assertTrue(resource.get("emails").isArray());
        assertEquals("[\"" + ScimConnector.USER_SCHEMA + "\"]", resource.get("schemas").toString());
        assertEquals("Users", connector.endpoint("Account"));
    }

    @Test
    void filtersUseSchemaTypes() throws ConnectorException {
        connector(ScimConnector.PROP_ATTRIBUTE_TYPES,
                "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:employeeNumber=integer");
        assertEquals("active eq true", connector.filterTranslator().translate(Filters.eq("active", "TRUE")));
        assertEquals("urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:employeeNumber eq 42",
                connector.filterTranslator().translate(Filters.eq(
                        "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:employeeNumber", "42")));
        assertEquals("userName eq \"42\"", connector.filterTranslator().translate(Filters.eq("userName", "42")));
    }

    @Test
    void rejectsInvalidSchemaConfiguration() {
        for (String[] properties : List.of(
                new String[] {ScimConnector.PROP_DISCOVERY, "sometimes"},
                new String[] {ScimConnector.PROP_SCHEMA_DEFINITIONS, "{not json"},
                new String[] {ScimConnector.PROP_SCHEMA_DEFINITIONS, "missing-file.json"},
                new String[] {ScimConnector.PROP_SCHEMA_DEFINITIONS, "{\"name\": \"x\"}"},
                new String[] {ScimConnector.PROP_ATTRIBUTE_TYPES, "nickName=float"},
                new String[] {ScimConnector.PROP_ATTRIBUTE_TYPES, "nickName"},
                new String[] {ScimConnector.PROP_ATTRIBUTE_TYPES, "bad name=string"},
                new String[] {ScimConnector.PROP_MULTI_VALUED, "x) or (y"},
                new String[] {ScimConnector.PROP_ENDPOINTS, "User="},
                new String[] {ScimConnector.PROP_RESOURCE_TYPES, "Account=Users"},
                new String[] {ScimConnector.PROP_RESOURCE_TYPES, "Account=Users;schema=not a uri"},
                new String[] {ScimConnector.PROP_RESOURCE_TYPES, "Account=Users;schema=" + ACME + ";color=red"},
                new String[] {ScimConnector.PROP_RESOURCE_TYPES, "Account=Users;schema=" + ACME + ";extensions=x y"},
                new String[] {ScimConnector.PROP_ATTRIBUTE_ALIASES, "a.b=userName"},
                new String[] {ScimConnector.PROP_ATTRIBUTE_ALIASES, "dept"},
                new String[] {ScimConnector.PROP_ATTRIBUTE_ALIASES, "dept=bad name"})) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> connector(properties),
                    String.join("=", properties));
            assertEquals(ErrorCode.CONFIGURATION, e.getErrorCode(), e.getMessage());
            assertFalse(e.getMessage().isBlank());
        }
    }

    @Test
    void configuresResourceTypesAndAliases() throws ConnectorException {
        String enterprise = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";
        server.discovery(json(RESOURCE_TYPES), json(SCHEMAS));
        connector(ScimConnector.PROP_RESOURCE_TYPES, "Account=/Users;schema=" + ScimConnector.USER_SCHEMA
                        + ";extensions=" + enterprise + ";requiredExtensions=" + ACME,
                ScimConnector.PROP_ATTRIBUTE_ALIASES, "costCenter=" + ACME + ":costCenter",
                ScimConnector.PROP_ATTRIBUTE_TYPES, "costCenter=boolean");
        assertEquals("Users", connector.endpoint("Account"));
        assertEquals(List.of(ScimConnector.USER_SCHEMA, ACME), connector.schemas("Account"));
        assertEquals(List.of(ScimConnector.USER_SCHEMA, ACME), connector.schemas("User"), "discovered User is kept");
        assertTrue(connector.schema().objectClass("Account").isPresent());
        assertEquals(ACME + ":costCenter eq true",
                connector.filterTranslator("Account").translate(Filters.eq("costCenter", "TRUE")),
                "aliases apply to the attribute types of the configuration");
        ObjectNode resource = connector.toResource(new CreateRequest("Account", Identifier.of("a"), List.of(
                Attribute.of("userName", "a"), Attribute.of(enterprise + ":department", "R&D"))));
        assertEquals("[\"" + ScimConnector.USER_SCHEMA + "\",\"" + ACME + "\",\"" + enterprise + "\"]",
                resource.get("schemas").toString());
    }
}