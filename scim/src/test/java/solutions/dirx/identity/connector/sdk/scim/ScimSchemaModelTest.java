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

import java.util.List;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.rest.Json;
import solutions.dirx.identity.connector.sdk.scim.ScimAttributeDefinition.Mutability;
import solutions.dirx.identity.connector.sdk.scim.ScimAttributeDefinition.Type;
import tools.jackson.databind.JsonNode;

class ScimSchemaModelTest {

    private static final String ENTERPRISE = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";
    private static final String ACME = "urn:acme:scim:schemas:2.0:Device";

    private static JsonNode json(String text) {
        return Json.mapper().readTree(text.replace('\'', '"'));
    }

    private static ScimPath path(ScimSchemaModel model, String objectType, String name) {
        return model.resolve(objectType, name);
    }

    @Test
    void builtInModelHasCoreSchemasAndResourceTypes() {
        ScimSchemaModel model = ScimSchemaModel.builtIn();
        assertEquals("Users", model.endpoint("User"));
        assertEquals("Groups", model.endpoint("Group"));
        assertEquals("Users", model.endpoint(null));
        assertEquals(List.of(ScimConnector.USER_SCHEMA), model.schemas("User"));
        assertEquals(List.of(ScimConnector.GROUP_SCHEMA), model.schemas("Group"));
        for (String name : ScimConnector.DEFAULT_MULTI_VALUED) {
            String objectType = name.equals("members") ? "Group" : "User";
            assertTrue(model.isMultiValued(objectType, path(model, objectType, name)), name);
        }
        assertEquals(Type.BOOLEAN, model.type("User", path(model, "User", "active")));
        assertEquals(Type.BOOLEAN, model.type("User", path(model, "User", "emails@work.primary")));
        assertEquals(Type.STRING, model.type("User", path(model, "User", "emails@work")));
        assertEquals(Type.BINARY, model.type("User", path(model, "User", "x509Certificates.value")));
        assertTrue(model.isKnownSchema(ENTERPRISE));
        assertEquals(Mutability.WRITE_ONLY,
                model.definition("User", path(model, "User", "password")).orElseThrow().mutability());
    }

    @Test
    void resolvesNamesPerObjectType() {
        ScimSchemaModel model = ScimSchemaModel.builtIn();
        ScimPath core = path(model, "User", ScimConnector.USER_SCHEMA + ":name.givenName");
        assertNull(core.schema());
        assertEquals("name.givenName", core.canonicalName());
        ScimPath extension = path(model, "User", ENTERPRISE + ".manager.value");
        assertEquals(ENTERPRISE + ":manager.value", extension.canonicalName());
        assertEquals("value", model.valueDefinition("User", extension).orElseThrow().name());
        assertTrue(model.definition("User", path(model, "User", "members")).isEmpty(),
                "unqualified names refer to the core schema of the resource type");
        assertTrue(model.definition("Device", path(model, "Device", "members")).isPresent(),
                "object types without resource type use all core schemas");
    }

    @Test
    void mapsConfiguredEndpointsToResourceTypes() {
        ScimSchemaModel model = ScimSchemaModel.builtIn().toBuilder()
                .endpoint("Account", "/Users")
                .endpoint("Role", "Roles")
                .build();
        assertEquals("/Users", model.endpoint("Account"));
        assertEquals(List.of(ScimConnector.USER_SCHEMA), model.schemas("Account"));
        assertTrue(model.isMultiValued("Account", path(model, "Account", "emails")));
        assertEquals("Roles", model.endpoint("Role"));
        assertEquals(List.of(), model.schemas("Role"));
        assertEquals("Printer", model.endpoint("Printer"));
        assertEquals(List.of("User", "Group", "Account", "Role"), List.copyOf(model.objectTypes()));
    }

    @Test
    void mergesDefinitionsAttributeByAttribute() {
        ScimSchemaModel model = ScimSchemaModel.builtIn().toBuilder().definitions(json("""
                {'schemas': ['urn:ietf:params:scim:api:messages:2.0:ListResponse'], 'Resources': [
                  {'schemas': ['urn:ietf:params:scim:schemas:core:2.0:Schema'],
                   'id': 'urn:ietf:params:scim:schemas:core:2.0:User',
                   'attributes': [{'name': 'active', 'type': 'string'},
                                  {'name': 'badgeNumber', 'type': 'integer'}]},
                  {'schemas': ['urn:ietf:params:scim:schemas:core:2.0:ResourceType'], 'name': 'Device',
                   'endpoint': '/Devices', 'schema': 'urn:acme:scim:schemas:2.0:Device',
                   'schemaExtensions': [{'schema': 'urn:acme:scim:schemas:2.0:Tracking', 'required': true}]},
                  {'id': 'urn:acme:scim:schemas:2.0:Device', 'attributes': [
                    {'name': 'serial', 'type': 'string', 'required': true, 'mutability': 'immutable'},
                    {'name': 'ports', 'type': 'complex', 'multiValued': true, 'subAttributes': [
                      {'name': 'value', 'type': 'integer'},
                      {'name': 'type', 'type': 'string', 'canonicalValues': ['usb', 'lan']}]}]},
                  {'id': 'urn:acme:scim:schemas:2.0:Tracking', 'attributes': [
                    {'name': 'lastSeen', 'type': 'dateTime', 'mutability': 'readOnly'}]}]}
                """)).build();
        assertEquals(Type.STRING, model.type("User", path(model, "User", "active")));
        assertEquals(Type.INTEGER, model.type("User", path(model, "User", "badgeNumber")));
        assertTrue(model.isMultiValued("User", path(model, "User", "emails")), "other attributes are kept");
        assertEquals("Devices", model.endpoint("Device"));
        assertEquals(List.of(ACME, "urn:acme:scim:schemas:2.0:Tracking"), model.schemas("Device"));
        assertEquals(Type.INTEGER, model.type("Device", path(model, "Device", "ports@usb")));
        assertEquals(Type.DATE_TIME,
                model.type("Device", path(model, "Device", "urn:acme:scim:schemas:2.0:Tracking:lastSeen")));

        Schema.ObjectClassInfo device = model.toSchema().objectClass("Device").orElseThrow();
        AttributeInfo serial = device.attribute("serial").orElseThrow();
        assertTrue(serial.required() && serial.creatable() && !serial.updatable());
        assertEquals(AttributeType.LONG, device.attribute("ports@usb").orElseThrow().type());
        assertTrue(device.attribute("ports@lan").isPresent());
        AttributeInfo lastSeen = device.attribute("urn:acme:scim:schemas:2.0:Tracking:lastSeen").orElseThrow();
        assertFalse(lastSeen.creatable() || lastSeen.updatable());
    }

    @Test
    void appliesPropertyAdjustmentsAndHints() {
        ScimSchemaModel model = ScimSchemaModel.builtIn().toBuilder()
                .multiValued("proxyAddresses")
                .attributeType(ENTERPRISE + "::employeeNumber", Type.INTEGER)
                .attributeType(ScimConnector.USER_SCHEMA + ":nickName", Type.BOOLEAN)
                .build();
        assertTrue(model.isMultiValued("User", path(model, "User", "proxyAddresses")));
        assertTrue(model.isMultiValued("User", path(model, "User", "emails")), "adjustments are additive");
        assertFalse(model.isMultiValued("User", path(model, "User", "emails@work")));
        ScimPath employeeNumber = path(model, "User", ENTERPRISE + ":employeeNumber");
        assertEquals(Type.INTEGER, model.type("User", employeeNumber));
        assertTrue(model.isNonString("User", employeeNumber));
        assertEquals(Type.BOOLEAN, model.type("User", path(model, "User", "nickName")));
        assertEquals(Type.STRING, model.type("User", path(model, "User", ENTERPRISE + ":employeeNumber{s}")));
        assertFalse(model.isNonString("User", path(model, "User", ENTERPRISE + ":employeeNumber{s}")));
        assertTrue(model.isNonString("User", path(model, "User", "custom{n}")));
        assertTrue(model.isNonString("User", path(model, "User", "active")));
        assertFalse(model.isNonString("User", path(model, "User", "userName")));
        assertFalse(model.isKnown("User", path(model, "User", "custom")));
        assertTrue(model.isKnown("User", path(model, "User", "proxyAddresses")));

        ScimSchemaModel explicit = model.toBuilder().nonStringAttributes(List.of("level")).build();
        assertTrue(explicit.isNonString("User", path(explicit, "User", "level")));
        assertFalse(explicit.isNonString("User", path(explicit, "User", "active")),
                "configured non-string attributes replace the types for filters");
    }

    @Test
    void reportsSchemaUnderMappingNames() {
        Schema schema = ScimSchemaModel.builtIn().toSchema();
        Schema.ObjectClassInfo user = schema.objectClass("User").orElseThrow();
        assertEquals(AttributeInfo.of("userName", AttributeType.STRING).asRequired(),
                user.attribute("userName").orElseThrow());
        assertEquals(AttributeType.BOOLEAN, user.attribute("active").orElseThrow().type());
        assertTrue(user.attribute("name").isEmpty(), "singular complex attributes are reported by sub-attribute");
        assertTrue(user.attribute("name.givenName").isPresent());
        assertTrue(user.attribute("emails").orElseThrow().multiValued());
        assertTrue(user.attribute("emails.value").orElseThrow().multiValued());
        AttributeInfo work = user.attribute("emails@work").orElseThrow();
        assertFalse(work.multiValued());
        assertTrue(work.updatable());
        assertTrue(user.attribute("addresses@home.locality").isPresent());
        assertTrue(user.attribute("addresses@home.value").isEmpty());
        assertTrue(user.attribute("emails@work.type").isEmpty());
        AttributeInfo password = user.attribute("password").orElseThrow();
        assertEquals(AttributeType.SECRET, password.type());
        assertFalse(password.readable());
        assertTrue(password.updatable());
        AttributeInfo groups = user.attribute("groups.value").orElseThrow();
        assertFalse(groups.creatable() || groups.updatable());
        assertTrue(user.attribute(ENTERPRISE + ":department").isPresent());
        assertTrue(user.attribute(ENTERPRISE + ":manager.value").isPresent());
        assertFalse(user.attribute(ENTERPRISE + ":manager.displayName").orElseThrow().updatable());
        assertTrue(user.attribute("externalId").isPresent());
        assertFalse(user.attribute("meta.lastModified").orElseThrow().updatable());
        assertEquals(AttributeType.BINARY, user.attribute("x509Certificates.value").orElseThrow().type());

        AttributeInfo members = schema.objectClass("Group").orElseThrow().attribute("members.value").orElseThrow();
        assertTrue(members.creatable() && !members.updatable() && members.multiValued());
    }

    @Test
    void rejectsInvalidDefinitions() {
        ScimSchemaModel.Builder builder = ScimSchemaModel.builder();
        assertThrows(IllegalArgumentException.class, () -> builder.definitions(json("'text'")));
        assertThrows(IllegalArgumentException.class, () -> builder.definitions(json("{'name': 'x'}")));
        assertThrows(IllegalArgumentException.class, () -> builder.definitions(json("{'Resources': {}}")));
        assertThrows(IllegalArgumentException.class, () -> builder.definitions(json(
                "{'id': 'relative', 'attributes': []}")));
        assertThrows(IllegalArgumentException.class, () -> builder.definitions(json(
                "{'id': 'urn:a:b', 'attributes': {}}")));
        IllegalArgumentException type = assertThrows(IllegalArgumentException.class, () -> builder.definitions(
                json("{'id': 'urn:a:b', 'attributes': [{'name': 'x', 'type': 'float'}]}")));
        assertTrue(type.getMessage().contains("float") && type.getMessage().contains("'x'"), type.getMessage());
        assertThrows(IllegalArgumentException.class, () -> builder.definitions(json(
                "{'id': 'urn:a:b', 'attributes': [{'name': 'bad name'}]}")));
        assertThrows(IllegalArgumentException.class, () -> builder.definitions(json(
                "{'endpoint': '/Things', 'schema': 'urn:a:b'}")), "resource type without name");
        assertThrows(IllegalArgumentException.class, () -> ScimSchemaModel.builder().multiValued("bad name").build());
    }
}
