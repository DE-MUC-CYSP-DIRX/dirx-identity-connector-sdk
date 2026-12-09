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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.UpdateRequest;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.rest.Json;
import solutions.dirx.identity.connector.sdk.scim.ScimAttributeDefinition.Type;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Write path: resources for create, PATCH, PUT and {@code replaceAttribute}, value conversion. */
class ScimResourceWriterTest {

    private static final String CORE = ScimConnector.USER_SCHEMA;
    private static final String ENTERPRISE = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";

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

    private static ScimResourceWriter writer(ScimSchemaModel model, String objectType, boolean strict, boolean infer) {
        return new ScimResourceWriter(model, objectType, strict, infer);
    }

    private static ObjectNode resource(Attribute... attributes) throws ConnectorException {
        return writer(ScimSchemaModel.builtIn(), "User", false, false).toResource(List.of(attributes), List.of(CORE));
    }

    private static ComplexValue email(String type, String value) {
        return ComplexValue.of("type", type, "value", value);
    }

    private ScimConnector connector(String... properties) throws ConnectorException {
        MapConnectorConfiguration.Builder config = MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().url(server.baseUri().toString()).build())
                .property("maxRetries", "0")
                .property(ScimConnector.PROP_DISCOVERY, "off");
        for (int i = 0; i < properties.length; i += 2) {
            config.property(properties[i], properties[i + 1]);
        }
        connector = new ScimConnector();
        connector.init(ConnectorContext.of("test", config.build()));
        return connector;
    }

    private String createUser(Attribute... attributes) throws ConnectorException {
        List<Attribute> all = new ArrayList<>(List.of(attributes));
        all.add(Attribute.of("userName", "jdoe"));
        return connector.create(new CreateRequest("User", Identifier.of("jdoe"), all)).identifier().value();
    }

    private void update(String id, Modification... modifications) throws ConnectorException {
        connector.update(new UpdateRequest("User", Identifier.of(id), List.of(modifications)));
    }

    private List<FakeScimServer.Recorded> writes() {
        return server.requests.stream().filter(r -> !r.method().equals("GET")).toList();
    }

    // ---- create -------------------------------------------------------------------------

    @Test
    void writesComplexValuesAsObjectsAndMultiValuedAttributesAsArrays() throws ConnectorException {
        ObjectNode resource = resource(
                Attribute.of("emails", email("work", "w@example.com"), email("home", "h@example.com")),
                Attribute.of("name", ComplexValue.of("givenName", "John", "familyName", "Doe")),
                Attribute.of("phoneNumbers", ComplexValue.of("value", "+49")),
                Attribute.of("NICKNAME", "Jo"));
        assertEquals(json("[{'type':'work','value':'w@example.com'},{'type':'home','value':'h@example.com'}]"),
                resource.get("emails"));
        assertEquals(json("{'givenName':'John','familyName':'Doe'}"), resource.get("name"));
        assertEquals(json("[{'value':'+49'}]"), resource.get("phoneNumbers"));
        assertEquals("Jo", resource.get("nickName").asString());

        ObjectNode group = writer(ScimSchemaModel.builtIn(), "Group", false, false).toResource(
                List.of(Attribute.of("displayName", "admins"), Attribute.of("members", ComplexValue.of("value", "42"))),
                List.of(ScimConnector.GROUP_SCHEMA));
        assertEquals(json("[{'value':'42'}]"), group.get("members"));
    }

    @Test
    void writesExtensionAttributesIntoOneContainerAndListsTheSchema() throws ConnectorException {
        ObjectNode resource = resource(
                Attribute.of("userName", "jdoe"),
                Attribute.of(ENTERPRISE + ":employeeNumber", "00042"),
                Attribute.of(ENTERPRISE + ":department", "R&D"),
                Attribute.of(ENTERPRISE + ":manager", ComplexValue.of("value", "m1")));
        assertEquals("schemas", resource.propertyNames().iterator().next());
        assertEquals(json("['" + CORE + "','" + ENTERPRISE + "']"), resource.get("schemas"));
        assertEquals(json("{'employeeNumber':'00042','department':'R&D','manager':{'value':'m1'}}"),
                resource.get(ENTERPRISE));
        assertEquals(json("['" + CORE + "']"), resource(Attribute.of("userName", "jdoe")).get("schemas"));
        assertEquals(json("['" + CORE + "','urn:example:x']"),
                resource(Attribute.of("schemas", "urn:example:x", CORE)).get("schemas"));
    }

    @Test
    void convertsValuesByType() throws ConnectorException {
        ScimSchemaModel model = ScimSchemaModel.builtIn().toBuilder()
                .attributeType(ENTERPRISE + ":costCenter", Type.INTEGER)
                .attributeType("x-score", Type.DECIMAL)
                .attributeType("x-since", Type.DATE_TIME)
                .build();
        ObjectNode resource = writer(model, "User", false, false).toResource(List.of(
                Attribute.of("active", "TRUE"),
                Attribute.of(ENTERPRISE + ":costCenter", "4711"),
                Attribute.of("x-score", "1.50"),
                Attribute.of("x-since", Instant.parse("2024-01-01T00:00:00Z")),
                Attribute.of("x509Certificates", ComplexValue.of("value", new byte[] {1, 2})),
                Attribute.of(ENTERPRISE + ":employeeNumber", "00042"),
                Attribute.of("x-plain", "007")), List.of(CORE));
        assertTrue(resource.get("active").isBoolean() && resource.get("active").asBoolean());
        assertTrue(resource.get(ENTERPRISE).get("costCenter").isIntegralNumber());
        assertEquals(4711, resource.get(ENTERPRISE).get("costCenter").asLong());
        assertEquals("1.50", resource.get("x-score").decimalValue().toPlainString());
        assertEquals("2024-01-01T00:00:00Z", resource.get("x-since").asString());
        assertEquals(json("[{'value':'AQI='}]"), resource.get("x509Certificates"));
        assertEquals("00042", resource.get(ENTERPRISE).get("employeeNumber").asString());
        assertEquals("007", resource.get("x-plain").asString());
    }

    @Test
    void rejectsValuesThatDoNotFitWithoutEchoingThem() {
        ScimSchemaModel model = ScimSchemaModel.builtIn().toBuilder()
                .attributeType("x-count", Type.INTEGER).attributeType("x-since", Type.DATE_TIME).build();
        for (Attribute a : List.of(Attribute.of("active", "s3cr3t"), Attribute.of("x-count", "s3cr3t"),
                Attribute.of("x-since", "s3cr3t"), Attribute.of("x509Certificates",
                        ComplexValue.of("value", "s3cr3t!")))) {
            ConnectorException e = assertThrows(ConnectorException.class,
                    () -> writer(model, "User", false, false).toResource(List.of(a), List.of()), a.name());
            assertEquals(ErrorCode.SCHEMA_VIOLATION, e.getErrorCode(), a.name());
            assertFalse(e.getMessage().contains("s3cr3t"), e.getMessage());
            assertTrue(e.getMessage().contains(a.name()), e.getMessage());
        }
    }

    @Test
    void rejectsFlatNamesValueCountsAndDeepNesting() {
        for (Attribute a : List.of(Attribute.of("emails.value", "a@example.com"),
                Attribute.of("emails[type eq \"work\"]", "a@example.com"),
                Attribute.of("displayName", "a", "b"),
                Attribute.of("x-custom", ComplexValue.of("a", ComplexValue.of("x", "y"))))) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> resource(a), a.name());
            assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode(), a.name());
        }
    }

    @Test
    void strictSchemaRejectsUnknownAttributesAndInferenceIsOptIn() throws ConnectorException {
        ScimSchemaModel model = ScimSchemaModel.builtIn();
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> writer(model, "User", true, false).toResource(List.of(Attribute.of("x-custom", "1")), List.of()));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
        assertTrue(e.getMessage().contains("x-custom"), e.getMessage());
        writer(model, "User", true, false).toResource(List.of(Attribute.of("userName", "jdoe")), List.of());

        List<Attribute> attributes = List.of(Attribute.of("x-flag", "true"), Attribute.of("x-count", "42"),
                Attribute.of("x-rate", "0.5"), Attribute.of("x-text", "abc"), Attribute.of("userName", "123"));
        ObjectNode plain = writer(model, "User", false, false).toResource(attributes, List.of());
        assertEquals(json("{'x-flag':'true','x-count':'42','x-rate':'0.5','x-text':'abc','userName':'123'}"), plain);
        ObjectNode inferred = writer(model, "User", false, true).toResource(attributes, List.of());
        assertEquals(json("{'x-flag':true,'x-count':42,'x-rate':0.5,'x-text':'abc','userName':'123'}").toString(),
                inferred.toString());
    }

    // ---- connector: create and native PATCH ---------------------------------------------

    @Test
    void createsAndPatchesThroughTheConnector() throws ConnectorException {
        connector();
        String id = createUser(Attribute.of("emails", email("work", "w@example.com")), Attribute.of("active", "true"),
                Attribute.of(ENTERPRISE + ":employeeNumber", "00042"));
        ObjectNode user = server.users().get(id);
        assertEquals(json("['" + CORE + "','" + ENTERPRISE + "']"), user.get("schemas"));
        assertEquals(json("[{'type':'work','value':'w@example.com'}]"), user.get("emails"));
        assertTrue(user.get("active").isBoolean());

        update(id, Modification.replace("emails[type eq \"work\"].value", "new@example.com"),
                Modification.add("emails", email("home", "h@example.com")),
                Modification.replace(ENTERPRISE + ":manager.value", "m1"), Modification.remove("active"));
        user = server.users().get(id);
        assertEquals(json("[{'type':'work','value':'new@example.com'},{'type':'home','value':'h@example.com'}]"),
                user.get("emails"));
        assertEquals(json("{'employeeNumber':'00042','manager':{'value':'m1'}}"), user.get(ENTERPRISE));
        assertFalse(user.has("active"));
        assertEquals(1, writes().stream().filter(r -> r.method().equals("PATCH")).count());

        update(id, Modification.remove("emails[type eq \"home\"]"), Modification.remove(ENTERPRISE + ":employeeNumber"),
                Modification.remove(ENTERPRISE + ":manager"));
        user = server.users().get(id);
        assertEquals(json("[{'type':'work','value':'new@example.com'}]"), user.get("emails"));
        assertFalse(user.has(ENTERPRISE));
    }

    @Test
    void reportsNoTargetAsNoSuchAttribute() throws ConnectorException {
        connector();
        String id = createUser();

        ConnectorException e = assertThrows(ConnectorException.class,
                () -> update(id, Modification.replace("emails[type eq \"work\"].value", "w@example.com")));
        assertEquals(ErrorCode.NO_SUCH_ATTRIBUTE, e.getErrorCode());
    }

    @Test
    void rejectsInvalidRequestsBeforeSending() throws ConnectorException {
        connector(ScimConnector.PROP_STRICT_SCHEMA, "true");
        int before = server.requests.size();
        ConnectorException e = assertThrows(ConnectorException.class, () -> createUser(Attribute.of("active", "s3cr3t")));
        assertEquals(ErrorCode.SCHEMA_VIOLATION, e.getErrorCode());
        assertFalse(e.getMessage().contains("s3cr3t"), e.getMessage());
        e = assertThrows(ConnectorException.class, () -> update("x", Modification.replace("x-unknown", "1")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
        e = assertThrows(ConnectorException.class, () -> update("x", Modification.replace("displayName", "a", "b")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
        assertEquals(before, server.requests.size());
    }

    // ---- connector: replaceAttribute ----------------------------------------------------

    @Test
    void replaceAttributeReadsAppliesAndReplacesWholeAttributes() throws ConnectorException {
        server.valuePathPatch(false);
        connector(ScimConnector.PROP_VALUE_PATH_PATCH, "replaceAttribute");
        String id = createUser(Attribute.of("emails", email("work", "w@example.com"), email("home", "h@example.com")),
                Attribute.of("title", "Dev"));
        server.requests.clear();

        update(id, Modification.replace("emails[type eq \"work\"].value", "n@example.com"),
                Modification.remove("emails[type eq \"home\"]"), Modification.replace("displayName", "John"),
                Modification.remove("title"));

        assertEquals(json("[{'type':'work','value':'n@example.com'}]"), server.users().get(id).get("emails"));
        assertEquals("John", server.users().get(id).path("displayName").asString());
        assertFalse(server.users().get(id).has("title"));
        assertEquals(List.of("GET", "PATCH"), server.requests.stream().map(FakeScimServer.Recorded::method).toList());
        String uri = java.net.URLDecoder.decode(server.requests.getFirst().uri(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(uri.contains("attributes=emails,displayName,title"), uri);
        JsonNode ops = json(server.requests.getLast().body()).path("Operations");
        assertEquals(json("[{'op':'replace','path':'emails','value':[{'type':'work','value':'n@example.com'}]},"
                + "{'op':'replace','path':'displayName','value':'John'},{'op':'remove','path':'title'}]"), ops);
        assertNull(server.requests.getLast().ifMatch());

        server.requests.clear();
        update(id, Modification.replace("displayName", "Jo"));
        assertEquals(List.of("PATCH"), server.requests.stream().map(FakeScimServer.Recorded::method).toList());
    }

    @Test
    void replaceAttributeRemovesASingleValuedComplexAttributeWhoseSubAttributesWereDropped()
            throws ConnectorException {
        server.valuePathPatch(false);
        connector(ScimConnector.PROP_VALUE_PATH_PATCH, "replaceAttribute");
        String id = createUser(Attribute.of("emails", email("work", "w@example.com")),
                Attribute.of("name", ComplexValue.of("givenName", "John", "middleName", "M")));
        server.requests.clear();

        update(id, Modification.replace("emails[type eq \"work\"].value", "n@example.com"),
                Modification.remove("name.middleName"));

        JsonNode ops = json(server.requests.getLast().body()).path("Operations");
        assertEquals(json("[{'op':'replace','path':'emails','value':[{'type':'work','value':'n@example.com'}]},"
                + "{'op':'remove','path':'name'},{'op':'replace','path':'name','value':{'givenName':'John'}}]"), ops);
        assertEquals(json("{'givenName':'John'}"), server.users().get(id).get("name"));
    }

    @Test
    void createRejectsAnInvalidAttributeName() throws ConnectorException {
        connector();
        ConnectorException e = assertThrows(ConnectorException.class, () -> createUser(
                Attribute.of("emails@work", "w@example.com")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
    }

    @Test
    void replaceAttributeSendsNothingWhenAModificationFails() throws ConnectorException {
        connector(ScimConnector.PROP_VALUE_PATH_PATCH, "replaceAttribute");
        String id = createUser(Attribute.of("emails", email("work", "w@example.com")));
        server.requests.clear();
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> update(id, Modification.replace("emails[type eq \"home\"].value", "h@example.com")));
        assertEquals(ErrorCode.NO_SUCH_ATTRIBUTE, e.getErrorCode());
        assertEquals(List.of(), writes());

        update(id, Modification.remove("emails[type eq \"home\"]"));
        assertEquals(List.of(), writes());
    }

    @Test
    void replaceAttributeUsesIfMatchAndFailsOnAConcurrentWrite() throws ConnectorException {
        server.etags(true);
        connector(ScimConnector.PROP_VALUE_PATH_PATCH, "replaceAttribute");
        String id = createUser(Attribute.of("emails", email("work", "w@example.com")));
        server.requests.clear();

        update(id, Modification.replace("emails[type eq \"work\"].value", "n@example.com"));
        String etag = server.requests.getLast().ifMatch();
        assertTrue(etag != null && !etag.isEmpty(), String.valueOf(etag));

        server.beforeNextWrite(() -> server.touch(id));
        assertThrows(ConnectorException.class,
                () -> update(id, Modification.replace("emails[type eq \"work\"].value", "x@example.com")));
        assertEquals(json("[{'type':'work','value':'n@example.com'}]"), server.users().get(id).get("emails"));
    }

    // ---- connector: PUT -----------------------------------------------------------------

    @Test
    void updatesWithPutAndIfMatch() throws ConnectorException {
        server.etags(true);
        connector(ScimConnector.PROP_UPDATE_METHOD, "put");
        String id = createUser(Attribute.of("emails", email("work", "w@example.com"), email("home", "h@example.com")),
                Attribute.of(ENTERPRISE + ":employeeNumber", "1"), Attribute.of("x-custom", "keep"));
        server.requests.clear();

        update(id, Modification.replace("emails[type eq \"home\"].value", "h2@example.com"),
                Modification.remove(ENTERPRISE + ":employeeNumber"), Modification.replace("active", "true"));

        ObjectNode user = server.users().get(id);
        assertEquals(json("[{'type':'work','value':'w@example.com'},{'type':'home','value':'h2@example.com'}]"),
                user.get("emails"));
        assertFalse(user.has(ENTERPRISE));
        assertEquals(json("['" + CORE + "']"), user.get("schemas"));
        assertTrue(user.get("active").asBoolean());
        assertEquals("keep", user.get("x-custom").asString());
        assertEquals(List.of("GET", "PUT"), server.requests.stream().map(FakeScimServer.Recorded::method).toList());
        assertTrue(server.requests.getLast().ifMatch() != null);

        server.beforeNextWrite(() -> server.touch(id));
        assertThrows(ConnectorException.class, () -> update(id, Modification.replace("displayName", "x")));
        assertFalse(server.users().get(id).has("displayName"));
    }

    // ---- configuration ------------------------------------------------------------------

    @Test
    void rejectsRemovedAndInvalidProperties() {
        for (String[] property : List.of(new String[] {"scim.attributeAliases", "mail=emails"},
                new String[] {"scim.typedReplace", "removeAdd"},
                new String[] {ScimConnector.PROP_VALUE_PATH_PATCH, "removeAdd"})) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> connector(property));
            assertEquals(ErrorCode.CONFIGURATION, e.getErrorCode(), property[0]);
            connector = null;
        }
    }
}
