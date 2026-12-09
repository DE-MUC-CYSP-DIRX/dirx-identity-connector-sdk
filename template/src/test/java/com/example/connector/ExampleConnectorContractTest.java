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

package com.example.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.ServiceLoader;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.test.ConnectorContractTests;
import solutions.dirx.identity.connector.sdk.test.ConnectorTestKit;

/**
 * Runs the SDK contract tests against the connector.
 *
 * <p>TODO: Point {@link #configuration()} to a test instance of your target system,
 * and adapt the sample objects to its schema.
 */
class ExampleConnectorContractTest extends ConnectorContractTests {

    private final String url = "memory://" + UUID.randomUUID();

    @Override
    protected Connector newConnector() {
        return new ExampleConnector();
    }

    @Override
    protected ConnectorConfiguration configuration() {
        return MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().url(url).build())
                .build();
    }

    @Override
    protected String objectType() {
        return ExampleConnector.ACCOUNT;
    }

    @Override
    protected CreateRequest newObject(String suffix) {
        return new CreateRequest(ExampleConnector.ACCOUNT, Identifier.of("user-" + suffix), List.of(
                Attribute.of("displayName", "User " + suffix),
                Attribute.of("mail", suffix + "@example.com")));
    }

    @Override
    protected Modification sampleModification() {
        return Modification.replace("mail", "changed@example.com");
    }

    @Override
    protected SearchFilter filterMatching(CreateRequest request) {
        return Filters.eq("mail", request.attribute("mail").orElseThrow().firstString().orElseThrow());
    }

    @Test
    void isRegisteredAsService() {
        List<Class<?>> types = ServiceLoader.load(Connector.class).stream()
                .<Class<?>>map(ServiceLoader.Provider::type).toList();
        assertTrue(types.contains(ExampleConnector.class), "service registration missing: " + types);
    }

    @Test
    void missingUrlIsAConfigurationError() {
        ConnectorException e = assertThrows(ConnectorException.class, () -> new ExampleConnector()
                .init(ConnectorContext.of("test", MapConnectorConfiguration.builder().build())));
        assertEquals(ErrorCode.CONFIGURATION, e.getErrorCode());
    }

    @Test
    void rejectsStructuredInput() throws ConnectorException {
        try (ConnectorTestKit kit = ConnectorTestKit.open(newConnector(), configuration())) {
            Identifier id = kit.create(newObject("scalar")).identifier();
            assertInvalid(() -> kit.create(new CreateRequest(ExampleConnector.ACCOUNT, Identifier.of("user-complex"),
                    List.of(Attribute.of("name", ComplexValue.of("givenName", "Barbara"))))));
            assertInvalid(() -> kit.update(ExampleConnector.ACCOUNT, id, Modification.replace("name.givenName", "B")));
            assertInvalid(() -> kit.searchAll(SearchRequest.of(ExampleConnector.ACCOUNT,
                    new SearchFilter.ElementMatch("emails", Filters.eq("type", "work")))));
            kit.update(ExampleConnector.ACCOUNT, id, Modification.add("mail", "second@example.com"),
                    Modification.removeValues("mail", "scalar@example.com"));
            assertEquals(List.of("second@example.com"),
                    kit.read(ExampleConnector.ACCOUNT, id).orElseThrow().attribute("mail").orElseThrow().values());
        }
    }

    @Test
    void scalarSelectorModificationsFollowRfcSemantics() throws ConnectorException {
        try (ConnectorTestKit kit = ConnectorTestKit.open(newConnector(), configuration())) {
            Identifier id = kit.create(new CreateRequest(ExampleConnector.ACCOUNT, Identifier.of("selector-" + UUID.randomUUID()),
                    List.of(Attribute.of("mail", "first@example.com", "second@example.com", "keep@example.com"))))
                    .identifier();

            ConnectorException add = assertThrows(ConnectorException.class,
                    () -> kit.update(ExampleConnector.ACCOUNT, id,
                            Modification.add("mail[value eq \"first@example.com\"]", "added@example.com")));
            assertEquals(ErrorCode.INVALID_REQUEST, add.getErrorCode());

            kit.update(ExampleConnector.ACCOUNT, id, Modification.replace(
                    "mail[value eq \"first@example.com\" or value eq \"second@example.com\"]", "changed@example.com"));
            assertEquals(List.of("changed@example.com", "changed@example.com", "keep@example.com"),
                    kit.read(ExampleConnector.ACCOUNT, id).orElseThrow().attribute("mail").orElseThrow().values());

            ConnectorException unmatched = assertThrows(ConnectorException.class,
                    () -> kit.update(ExampleConnector.ACCOUNT, id,
                            Modification.replace("mail[value eq \"missing@example.com\"]",
                                    "changed@example.com", "another@example.com")));
            assertEquals(ErrorCode.NO_SUCH_ATTRIBUTE, unmatched.getErrorCode());

            ConnectorException multiple = assertThrows(ConnectorException.class,
                    () -> kit.update(ExampleConnector.ACCOUNT, id,
                            Modification.replace("mail[value eq \"keep@example.com\"]",
                                    "changed@example.com", "another@example.com")));
            assertEquals(ErrorCode.INVALID_REQUEST, multiple.getErrorCode());
        }
    }

    private static void assertInvalid(org.junit.jupiter.api.function.Executable call) {
        ConnectorException e = assertThrows(ConnectorException.class, call);
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
    }
}