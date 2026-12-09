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
import java.io.UncheckedIOException;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.test.ConnectorContractTests;

/**
 * The contract with {@value ScimConnector#PROP_VALUE_PATH_PATCH} {@code replaceAttribute} against a provider
 * that rejects value paths in PATCH: the results equal those of the native PATCH.
 */
class ScimReplaceAttributeContractTest extends ConnectorContractTests {

    /** {@code roles} as multi-valued string, as the schema fixture of the structured tests expects. */
    private static final String ROLES = "{\"id\": \"" + ScimConnector.USER_SCHEMA
            + "\", \"attributes\": [{\"name\": \"roles\", \"type\": \"string\", \"multiValued\": true}]}";
    private static final FakeScimServer SERVER;

    static {
        try {
            SERVER = new FakeScimServer();
            SERVER.valuePathPatch(false);
            SERVER.etags(true);
            SERVER.model(ScimSchemaModel.builtIn().toBuilder()
                    .definitions(solutions.dirx.identity.connector.sdk.rest.Json.mapper().readTree(ROLES)).build());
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
        return MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().url(SERVER.baseUri().toString()).build())
                .property(ScimConnector.PROP_CREATE_IDENTIFIER_ATTRIBUTE, "userName")
                .property(ScimConnector.PROP_SCHEMA_DEFINITIONS, ROLES)
                .property(ScimConnector.PROP_VALUE_PATH_PATCH, "replaceAttribute")
                .build();
    }

    @Override
    protected String objectType() {
        return "User";
    }

    @Override
    protected CreateRequest newObject(String suffix) {
        return new CreateRequest("User", Identifier.of("user-" + suffix), List.of(
                Attribute.of("title", "Title " + suffix),
                Attribute.of("displayName", "User " + suffix)));
    }

    @Override
    protected List<String> verifiedAttributes(CreateRequest request) {
        return List.of("title", "displayName");
    }

    @Override
    protected Modification sampleModification() {
        return Modification.replace("displayName", "changed");
    }

    @Override
    protected SearchFilter filterMatching(CreateRequest request) {
        return Filters.eq("userName", request.identifier().value());
    }
}
