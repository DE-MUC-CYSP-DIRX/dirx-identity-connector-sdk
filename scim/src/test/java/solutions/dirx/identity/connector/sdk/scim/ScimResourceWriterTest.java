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
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.rest.Json;
import solutions.dirx.identity.connector.sdk.scim.ScimAttributeDefinition.Type;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Write path: resources for create and PUT, PATCH requests, value conversion. */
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
        return new ScimResourceWriter(model, objectType, n -> model.resolve(objectType, n), strict, infer,
                p -> model.isMultiValued(objectType, p));
    }

    private static ScimResourceWriter writer() {
        return writer(ScimSchemaModel.builtIn(), "User", false, false);
    }

    private static ObjectNode resource(Attribute... attributes) {
        return writer().toResource(List.of(attributes), List.of(CORE));
    }

    private static JsonNode patch(boolean removeAdd, Modification... modifications) {
        return ScimPatch.build(List.of(modifications), writer(), removeAdd).path("Operations");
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
        List<Attribute> all = new java.util.ArrayList<>(List.of(attributes));
        all.add(Attribute.of("userName", "jdoe"));
        return connector.create(new CreateRequest("User", Identifier.of("jdoe"), all)).identifier().value();
    }

    private void update(String id, Modification... modifications) throws ConnectorException {
        connector.update(new UpdateRequest("User", Identifier.of(id), List.of(modifications)));
    }

    // ---- create -------------------------------------------------------------------------

    @Test
    void mergesTypedValuesIntoOneElementPerType() {
        ObjectNode resource = resource(
                Attribute.of("emails@work", "w@example.com"),
                Attribute.of("emails@home", "h@example.com"),
                Attribute.of("emails@work.primary", "true"),
                Attribute.of("addresses@work.locality", "Munich"),
                Attribute.of("addresses@work.postalCode", "80331"));
        assertEquals(json("[{'type':'work','value':'w@example.com','primary':true},"
                + "{'type':'home','value':'h@example.com'}]"), resource.get("emails"));
        assertEquals(json("[{'type':'work','locality':'Munich','postalCode':'80331'}]"), resource.get("addresses"));
    }

    @Test
    void mergesSubAttributesByIndexIntoUntypedElements() {
        ObjectNode resource = resource(
                Attribute.of("emails.value", "a@example.com", "b@example.com"),
                Attribute.of("emails.display", "A"),
                Attribute.of("name.givenName", "John"),
                Attribute.of("name.familyName", "Doe"));
        assertEquals(json("[{'value':'a@example.com','display':'A'},{'value':'b@example.com'}]"),
                resource.get("emails"));
        assertEquals(json("{'givenName':'John','familyName':'Doe'}"), resource.get("name"));
    }

    @Test
    void acceptsJsonObjectStringsAndPlainValuesForComplexAttributes() {
        ObjectNode resource = resource(
                Attribute.of("emails", "{\"value\":\"a@example.com\",\"type\":\"work\"}", "b@example.com"),
                Attribute.of("emails@home", "h@example.com"));
        assertEquals(json("[{'value':'a@example.com','type':'work'},{'value':'b@example.com'},"
                + "{'type':'home','value':'h@example.com'}]"), resource.get("emails"));
        ObjectNode group = writer(ScimSchemaModel.builtIn(), "Group", false, false).toResource(
                List.of(Attribute.of("displayName", "admins"), Attribute.of("members", "42")),
                List.of(ScimConnector.GROUP_SCHEMA));
        assertEquals(json("[{'value':'42'}]"), group.get("members"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> resource(Attribute.of("name", "John Doe")));
        assertFalse(e.getMessage().contains("John"), e.getMessage());
    }

    @Test
    void writesExtensionAttributesIntoOneContainerAndListsTheSchema() {
        ObjectNode resource = resource(
                Attribute.of("userName", "jdoe"),
                Attribute.of(ENTERPRISE + ":employeeNumber", "00042"),
                Attribute.of(ENTERPRISE + "::department", "R&D"),
                Attribute.of(ENTERPRISE + ".manager.value", "m1"));
        assertEquals("schemas", resource.propertyNames().iterator().next());
        assertEquals(json("['" + CORE + "','" + ENTERPRISE + "']"), resource.get("schemas"));
        assertEquals(json("{'employeeNumber':'00042','department':'R&D','manager':{'value':'m1'}}"),
                resource.get(ENTERPRISE));
        assertFalse(resource.has("urn:ietf:params:scim:schemas:extension:enterprise:2"));
        assertEquals(json("['" + CORE + "']"), resource(Attribute.of("userName", "jdoe")).get("schemas"));
    }

    @Test
    void convertsValuesByType() {
        ScimSchemaModel model = ScimSchemaModel.builtIn().toBuilder()
                .attributeType(ENTERPRISE + ":costCenter", Type.INTEGER)
                .attributeType("x-score", Type.DECIMAL)
                .build();
        ObjectNode resource = writer(model, "User", false, false).toResource(List.of(
                Attribute.of("active", "TRUE"),
                Attribute.of(ENTERPRISE + ":costCenter", "4711"),
                Attribute.of("x-score", "1.50"),
                Attribute.of("x-level{n}", "3"),
                Attribute.of("x-flag{b}", "false"),
                Attribute.of(ENTERPRISE + ":employeeNumber{s}", "00042"),
                Attribute.of("x-plain", "007")), List.of(CORE));
        assertTrue(resource.get("active").isBoolean() && resource.get("active").asBoolean());
        assertEquals(json("4711"), resource.get(ENTERPRISE).get("costCenter"));
        assertEquals("1.50", resource.get("x-score").decimalValue().toPlainString());
        assertTrue(resource.get("x-level").isNumber());
        assertTrue(resource.get("x-flag").isBoolean());
        assertEquals("00042", resource.get(ENTERPRISE).get("employeeNumber").asString());
        assertEquals("007", resource.get("x-plain").asString());
    }

    @Test
    void rejectsInvalidValuesWithoutEchoingThem() {
        ScimSchemaModel model = ScimSchemaModel.builtIn().toBuilder()
                .attributeType("x-count", Type.INTEGER).attributeType("x-since", Type.DATE_TIME).build();
        for (Attribute a : List.of(Attribute.of("active", "s3cr3t"), Attribute.of("x-count", "s3cr3t"),
                Attribute.of("x-since", "s3cr3t"), Attribute.of("x509Certificates", "s3cr3t!"),
                Attribute.of("emails@work", "s3cr3t", "other"))) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> writer(model, "User", false, false).toResource(List.of(a), List.of()), a.name());
            assertFalse(e.getMessage().contains("s3cr3t"), e.getMessage());
            assertTrue(e.getMessage().contains(a.name()),
                    e.getMessage());
            assertEquals(null, e.getCause());
        }
    }

    @Test
    void strictSchemaRejectsUnknownAttributesAndInferenceIsOptIn() {
        ScimSchemaModel model = ScimSchemaModel.builtIn();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> writer(model, "User", true, false).toResource(List.of(Attribute.of("x-custom", "1")), List.of()));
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

    // ---- PUT ----------------------------------------------------------------------------

    @Test
    void appliesModificationsForPut() {
        ObjectNode resource = (ObjectNode) json("{'schemas':['" + CORE + "','" + ENTERPRISE + "'],'userName':'jdoe',"
                + "'emails':[{'type':'work','value':'w@example.com','primary':true},{'type':'home','value':'h@example.com'}],"
                + "'addresses':[{'type':'work','locality':'Munich','postalCode':'80331'}],"
                + "'" + ENTERPRISE + "':{'employeeNumber':'1'}}");
        writer().apply(resource, List.of(
                Modification.replace("emails@work", "new@example.com"),
                Modification.delete("emails@home"),
                Modification.add("emails.value", "x@example.com"),
                Modification.add("emails.value", "x@example.com"),
                Modification.delete("addresses@work.locality"),
                Modification.replace("active", "false"),
                Modification.delete(ENTERPRISE + ":employeeNumber")), List.of(CORE));
        assertEquals(json("[{'type':'work','value':'new@example.com','primary':true},{'value':'x@example.com'}]"),
                resource.get("emails"));
        assertEquals(json("[{'type':'work','postalCode':'80331'}]"), resource.get("addresses"));
        assertFalse(resource.get("active").asBoolean(true));
        assertFalse(resource.has(ENTERPRISE));
        assertEquals(json("['" + CORE + "']"), resource.get("schemas"));

        writer().apply(resource, List.of(
                Modification.delete("emails.value", "x@example.com"),
                Modification.delete("addresses@work.postalCode"),
                Modification.replace(ENTERPRISE + ":department", "R&D")), List.of(CORE));
        assertEquals(json("[{'type':'work','value':'new@example.com','primary':true}]"), resource.get("emails"));
        assertFalse(resource.has("addresses"));
        assertEquals(json("['" + CORE + "','" + ENTERPRISE + "']"), resource.get("schemas"));
        assertEquals(json("{'department':'R&D'}"), resource.get(ENTERPRISE));
    }

    // ---- PATCH --------------------------------------------------------------------------

    @Test
    void patchesTypedValues() {
        assertEquals(json("[{'op':'add','path':'emails','value':[{'type':'work','value':'w@example.com'}]}]"),
                patch(false, Modification.add("emails@work", "w@example.com")));
        assertEquals(json("[{'op':'replace','path':'emails[type eq \\\"work\\\"].value','value':'w@example.com'}]"),
                patch(false, Modification.replace("emails@work", "w@example.com")));
        assertEquals(json("[{'op':'remove','path':'emails[type eq \\\"work\\\"]'},"
                        + "{'op':'add','path':'emails','value':[{'type':'work','value':'w@example.com'}]}]"),
                patch(true, Modification.replace("emails@work", "w@example.com")));
        assertEquals(json("[{'op':'remove','path':'emails[type eq \\\"work\\\"]'},"
                        + "{'op':'remove','path':'addresses[type eq \\\"home\\\"].locality'}]"),
                patch(true, Modification.replace("emails@work"), Modification.delete("addresses@home.locality")));
        assertEquals(json("[{'op':'remove','path':'emails[type eq \\\"work\\\" and value eq \\\"a\\\"]'},"
                        + "{'op':'remove','path':'emails[type eq \\\"work\\\" and value eq \\\"b\\\"]'},"
                        + "{'op':'replace','path':'emails[type eq \\\"work\\\"].primary','value':true}]"),
                patch(false, Modification.delete("emails@work", "a", "b"), Modification.replace("emails@work.primary", "true")));
    }

    @Test
    void patchesElementsExtensionsAndPlainAttributes() {
        assertEquals(json("[{'op':'add','path':'emails','value':[{'value':'a'},{'value':'b'}]},"
                        + "{'op':'remove','path':'emails[value eq \\\"c\\\"]'},"
                        + "{'op':'remove','path':'emails'},"
                        + "{'op':'replace','path':'emails.display','value':'A'}]"),
                patch(false, Modification.add("emails.value", "a", "b"), Modification.delete("emails.value", "c"),
                        Modification.replace("emails.value"), Modification.replace("emails.display", "A")));
        assertEquals(json("[{'op':'replace','path':'" + ENTERPRISE + ":employeeNumber','value':'00042'},"
                        + "{'op':'replace','path':'" + ENTERPRISE + ":manager.value','value':'m1'},"
                        + "{'op':'remove','path':'" + ENTERPRISE + ":department'}]"),
                patch(false, Modification.replace(ENTERPRISE + ".employeeNumber", "00042"),
                        Modification.replace(ENTERPRISE + ":manager.value", "m1"),
                        Modification.delete(ENTERPRISE + "::department")));
        assertEquals(json("[{'op':'replace','path':'active','value':false},"
                        + "{'op':'add','path':'emails','value':[{'value':'a','type':'work'}]},"
                        + "{'op':'remove','path':'emails[value eq \\\"a\\\"]'},"
                        + "{'op':'replace','path':'name.givenName','value':'John'}]"),
                patch(false, Modification.replace("active", "FALSE"),
                        Modification.add("emails", "{\"value\":\"a\",\"type\":\"work\"}"),
                        Modification.delete("emails", "{\"value\":\"a\",\"type\":\"work\"}"),
                        Modification.replace("name.givenName", "John")));
    }

    // ---- end to end ---------------------------------------------------------------------

    @Test
    void createsAndPatchesThroughTheConnector() throws ConnectorException {
        connector();
        String id = createUser(Attribute.of("emails@work", "w@example.com"), Attribute.of("active", "true"),
                Attribute.of(ENTERPRISE + ":employeeNumber", "00042"));
        ObjectNode user = server.users().get(id);
        assertEquals(json("['" + CORE + "','" + ENTERPRISE + "']"), user.get("schemas"));
        assertEquals(json("[{'type':'work','value':'w@example.com'}]"), user.get("emails"));
        assertTrue(user.get("active").isBoolean());

        update(id, Modification.replace("emails@work", "new@example.com"), Modification.add("emails@home", "h@example.com"),
                Modification.replace(ENTERPRISE + ":manager.value", "m1"), Modification.delete("active"));
        user = server.users().get(id);
        assertEquals(json("[{'type':'work','value':'new@example.com'},{'type':'home','value':'h@example.com'}]"),
                user.get("emails"));
        assertEquals(json("{'employeeNumber':'00042','manager':{'value':'m1'}}"), user.get(ENTERPRISE));
        assertFalse(user.has("active"));

        update(id, Modification.delete("emails@home", "h@example.com"), Modification.delete(ENTERPRISE + ":employeeNumber"),
                Modification.delete(ENTERPRISE + ":manager.value"));
        user = server.users().get(id);
        assertEquals(json("[{'type':'work','value':'new@example.com'}]"), user.get("emails"));
        assertFalse(user.has(ENTERPRISE));
    }

    @Test
    void typedReplaceStyleControlsMissingElements() throws ConnectorException {
        connector();
        String id = createUser();
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> update(id, Modification.replace("emails@work", "w@example.com")));
        assertTrue(e.getMessage().contains("noTarget") || e.getMessage().contains("no element"), e.getMessage());
        connector.close();

        connector(ScimConnector.PROP_TYPED_REPLACE, "removeAdd");
        update(id, Modification.replace("emails@work", "w@example.com"));
        update(id, Modification.replace("emails@work", "w2@example.com"));
        assertEquals(json("[{'type':'work','value':'w2@example.com'}]"), server.users().get(id).get("emails"));

        connector.close();
        assertThrows(ConnectorException.class, () -> connector(ScimConnector.PROP_TYPED_REPLACE, "merge"));
    }

    @Test
    void updatesWithPut() throws ConnectorException {
        connector(ScimConnector.PROP_UPDATE_METHOD, "put");
        String id = createUser(Attribute.of("emails@work", "w@example.com"), Attribute.of("emails@home", "h@example.com"),
                Attribute.of(ENTERPRISE + ":employeeNumber", "1"));
        update(id, Modification.replace("emails@home", "h2@example.com"), Modification.delete(ENTERPRISE + ":employeeNumber"),
                Modification.replace("active", "true"));
        ObjectNode user = server.users().get(id);
        assertEquals(json("[{'type':'work','value':'w@example.com'},{'type':'home','value':'h2@example.com'}]"),
                user.get("emails"));
        assertFalse(user.has(ENTERPRISE));
        assertEquals(json("['" + CORE + "']"), user.get("schemas"));
        assertTrue(user.get("active").asBoolean());
    }

    @Test
    void rejectsInvalidValuesAsInvalidRequestBeforeSending() throws ConnectorException {
        connector(ScimConnector.PROP_STRICT_SCHEMA, "true");
        int before = server.requests.size();
        ConnectorException e = assertThrows(ConnectorException.class, () -> createUser(Attribute.of("active", "s3cr3t")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
        assertFalse(e.getMessage().contains("s3cr3t"), e.getMessage());
        e = assertThrows(ConnectorException.class, () -> update("x", Modification.replace("x-unknown", "1")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
        assertEquals(before, server.requests.size());
    }
}