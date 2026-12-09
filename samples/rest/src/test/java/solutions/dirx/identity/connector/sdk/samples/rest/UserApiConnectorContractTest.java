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

package solutions.dirx.identity.connector.sdk.samples.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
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
import solutions.dirx.identity.connector.sdk.test.ConnectorContractTests;

class UserApiConnectorContractTest extends ConnectorContractTests {

    private static final FakeUserApi SERVER;

    static {
        try {
            SERVER = new FakeUserApi();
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
        return new UserApiConnector();
    }

    @Override
    protected ConnectorConfiguration configuration() {
        return MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().url(SERVER.baseUri().toString()).build())
                .build();
    }

    @Override
    protected String objectType() {
        return UserApiConnector.USER;
    }

    @Override
    protected CreateRequest newObject(String suffix) {
        return new CreateRequest(UserApiConnector.USER, Identifier.of("user-" + suffix), List.of(
                Attribute.of("email", suffix + "@example.com"),
                Attribute.of("name", ComplexValue.of("given", "Given " + suffix)),
                Attribute.of("roles", "reader")));
    }

    @Override
    protected Modification sampleModification() {
        return Modification.replace("name.family", "Changed");
    }

    @Override
    protected SearchFilter filterMatching(CreateRequest request) {
        return Filters.and(
                Filters.eq("email", request.attribute("email").orElseThrow().firstString().orElseThrow()),
                Filters.startsWith("name.given", "Given"));
    }

    @Test
    void nestedObjectIsAComplexAttribute() throws ConnectorException {
        Identifier id = create(newObject("nested"));
        kit().update(UserApiConnector.USER, id, Modification.replace("name.family", "Doe"),
                Modification.replace("active", "true"));
        ConnectorObject read = kit().read(UserApiConnector.USER, id).orElseThrow();
        assertEquals(ComplexValue.of("given", "Given nested", "family", "Doe"),
                read.attribute("name").orElseThrow().values().getFirst());
        assertEquals(List.of(true), read.attribute("active").orElseThrow().values());
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> kit().update(UserApiConnector.USER, id, Modification.replace("created", "x")));
        assertEquals(ErrorCode.SCHEMA_VIOLATION, e.getErrorCode());
    }

    @Test
    void equalityFilterIsSentToTheServer() throws ConnectorException {
        create(newObject("filter"));
        SERVER.requests.clear();
        List<ConnectorObject> hits = kit().search(UserApiConnector.USER, Filters.eq("email", "filter@example.com"));
        assertEquals(1, hits.size());
        assertTrue(SERVER.requests.stream().anyMatch(r -> r.contains("email=filter%40example.com")),
                () -> "requests: " + SERVER.requests);
    }

    @Test
    void equalityFilterUsesSchemaConvertedValue() throws ConnectorException {
        Identifier id = create(newObject("typed-filter"));
        kit().update(UserApiConnector.USER, id, Modification.replace("active", true));
        SERVER.requests.clear();
        List<ConnectorObject> hits = kit().search(UserApiConnector.USER, Filters.eq("active", " true "));
        assertTrue(hits.stream().anyMatch(hit -> hit.identifier().equals(id)));
        assertTrue(SERVER.requests.stream().anyMatch(r -> r.contains("active=true")),
                () -> "requests: " + SERVER.requests);
        assertTrue(kit().search(UserApiConnector.USER, Filters.eq("active", "not-a-boolean")).isEmpty());
    }

    @Test
    void multiValuedAttributeStaysAnArray() throws ConnectorException {
        Identifier id = create(newObject("multi"));
        kit().update(UserApiConnector.USER, id, Modification.add("roles", "writer"));
        assertEquals(List.of("reader", "writer"),
                kit().read(UserApiConnector.USER, id).orElseThrow().attribute("roles").orElseThrow().strings());
        kit().update(UserApiConnector.USER, id, Modification.removeValues("roles", "reader", "writer"));
        assertTrue(kit().read(UserApiConnector.USER, id).orElseThrow().attribute("roles").isEmpty());
    }
}
