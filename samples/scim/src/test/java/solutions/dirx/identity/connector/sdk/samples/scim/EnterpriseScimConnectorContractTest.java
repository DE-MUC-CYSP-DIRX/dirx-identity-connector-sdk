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

package solutions.dirx.identity.connector.sdk.samples.scim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.scim.FakeScimServer;
import solutions.dirx.identity.connector.sdk.rest.Json;
import solutions.dirx.identity.connector.sdk.scim.ScimConnector;
import solutions.dirx.identity.connector.sdk.scim.ScimSchemaModel;
import solutions.dirx.identity.connector.sdk.test.ConnectorContractTests;
import solutions.dirx.identity.connector.sdk.test.ConnectorTestKit;

/**
 * Runs the contract tests against the configuration-only enterprise setup: the generic
 * {@link ScimConnector} with {@link EnterpriseScimConnector#PROPERTIES}.
 */
class EnterpriseScimConnectorContractTest extends ConnectorContractTests {

    private static final String EMPLOYEE_NUMBER = EnterpriseScimConnector.ENTERPRISE_SCHEMA + ":employeeNumber";
    private static final String DEPARTMENT = EnterpriseScimConnector.ENTERPRISE_SCHEMA + ":department";
    private static final String MANAGER = EnterpriseScimConnector.ENTERPRISE_SCHEMA + ":manager";
    /** {@code roles} as multi-valued string, as the schema fixture of the structured tests expects. */
    private static final String ROLES = "{\"id\": \"" + ScimConnector.USER_SCHEMA
            + "\", \"attributes\": [{\"name\": \"roles\", \"type\": \"string\", \"multiValued\": true}]}";
    private static final FakeScimServer SERVER;

    static {
        try {
            SERVER = new FakeScimServer();
            SERVER.model(ScimSchemaModel.builtIn().toBuilder().definitions(Json.mapper().readTree(ROLES)).build());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @AfterAll
    static void stopServer() {
        SERVER.close();
    }

    @Override
    protected Connector newConnector() {
        return new ScimConnector();
    }

    @Override
    protected ConnectorConfiguration configuration() {
        MapConnectorConfiguration.Builder builder = MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().url(SERVER.baseUri().toString()).build());
        EnterpriseScimConnector.PROPERTIES.forEach((name, values) -> builder.property(name, values.toArray(String[]::new)));
        builder.property(ScimConnector.PROP_SCHEMA_DEFINITIONS, ROLES);
        return builder.build();
    }

    @Override
    protected String objectType() {
        return EnterpriseScimConnector.ACCOUNT;
    }

    @Override
    protected CreateRequest newObject(String suffix) {
        return new CreateRequest(EnterpriseScimConnector.ACCOUNT, Identifier.of("account-" + suffix), List.of(
                Attribute.of("name", ComplexValue.of("givenName", "Given" + suffix, "familyName", "Family")),
                Attribute.of(EMPLOYEE_NUMBER, "E-" + suffix),
                Attribute.of(DEPARTMENT, "Sales"),
                Attribute.of(MANAGER, ComplexValue.of("value", "boss-" + suffix))));
    }

    @Override
    protected List<String> verifiedAttributes(CreateRequest request) {
        return List.of("name", EMPLOYEE_NUMBER, DEPARTMENT, MANAGER);
    }

    @Override
    protected Modification sampleModification() {
        return Modification.replace(DEPARTMENT, "Marketing");
    }

    @Override
    protected SearchFilter filterMatching(CreateRequest request) {
        return Filters.eq("userName", request.identifier().value());
    }

    @Test
    void storesQualifiedAttributesInEnterpriseExtension() throws Exception {
        create(newObject("ext"));
        ObjectNode stored = stored("account-ext");
        ObjectNode extension = (ObjectNode) stored.path(EnterpriseScimConnector.ENTERPRISE_SCHEMA);
        assertEquals("E-ext", extension.path("employeeNumber").asString(""));
        assertEquals("boss-ext", extension.path("manager").path("value").asString(""));
        assertTrue(stored.path("schemas").toString().contains(EnterpriseScimConnector.ENTERPRISE_SCHEMA));
        assertTrue(stored.path("displayName").isMissingNode());

        ConnectorObject read = kit().read(EnterpriseScimConnector.ACCOUNT, idOf(stored)).orElseThrow();
        assertEquals("E-ext", read.firstString(EMPLOYEE_NUMBER).orElseThrow());
        assertEquals(ComplexValue.of("value", "boss-ext"), read.attribute(MANAGER).orElseThrow().first().orElseThrow());
        assertTrue(read.attribute("employeeNumber").isEmpty());
    }

    @Test
    void filtersAndRequestsQualifiedAttributes() throws Exception {
        create(newObject("filter"));
        SERVER.requests.clear();
        List<ConnectorObject> found = kit().searchAll(SearchRequest.of(EnterpriseScimConnector.ACCOUNT,
                Filters.eq(EMPLOYEE_NUMBER, "E-filter")).withAttributesToGet(Set.of(DEPARTMENT)));
        assertEquals(1, found.size());
        assertEquals("Sales", found.get(0).firstString(DEPARTMENT).orElseThrow());
        assertTrue(found.get(0).attribute(EMPLOYEE_NUMBER).isEmpty());
        String query = SERVER.requests.get(SERVER.requests.size() - 1).uri();
        assertTrue(query.contains("employeeNumber"), query);
    }

    @Test
    void patchesExtensionAttributesWithSchemaQualifiedPath() throws Exception {
        create(newObject("patch"));
        ObjectNode stored = stored("account-patch");
        SERVER.requests.clear();
        kit().update(EnterpriseScimConnector.ACCOUNT, idOf(stored), Modification.replace(EMPLOYEE_NUMBER, "E-9"));
        assertTrue(SERVER.requests.stream().anyMatch(r -> "PATCH".equals(r.method())
                && r.body().contains(EnterpriseScimConnector.ENTERPRISE_SCHEMA + ":employeeNumber")));
        assertEquals("E-9", SERVER.users().get(stored.path("id").asString()).path(
                EnterpriseScimConnector.ENTERPRISE_SCHEMA).path("employeeNumber").asString(""));
    }

    @Test
    void subclassDerivesDisplayName() throws Exception {
        try (ConnectorTestKit kit = ConnectorTestKit.open(new EnterpriseScimConnector(), configuration())) {
            kit.create(newObject("display"));
        }
        assertEquals("Givendisplay Family", stored("account-display").path("displayName").asString(""));
    }

    private static ObjectNode stored(String userName) {
        return SERVER.users().values().stream()
                .filter(u -> userName.equals(u.path("userName").asString("")))
                .findFirst().orElseThrow();
    }

    private static Identifier idOf(ObjectNode stored) {
        return Identifier.of(stored.path("id").asString());
    }
}