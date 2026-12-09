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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.UpdateRequest;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;

/** Compatibility scenarios with strict and with non-conforming service providers. */
class ScimCompatibilityTest {

    private HttpServer server;
    private final AtomicReference<String> listBody = new AtomicReference<>();
    private final AtomicReference<String> responseContentType = new AtomicReference<>("application/scim+json");

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/Users", exchange -> {
            byte[] bytes = listBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", responseContentType.get());
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private ScimConnector connector(String... properties) throws ConnectorException {
        MapConnectorConfiguration.Builder config = MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder()
                        .url("http://127.0.0.1:" + server.getAddress().getPort()).build());
        for (int i = 0; i < properties.length; i += 2) {
            config.property(properties[i], properties[i + 1]);
        }
        ScimConnector connector = new ScimConnector();
        connector.init(ConnectorContext.of("compat", config.build()));
        return connector;
    }

    private List<String> searchIds(String body) throws ConnectorException {
        listBody.set(body);
        List<String> ids = new ArrayList<>();
        try (ScimConnector connector = connector()) {
            connector.search(SearchRequest.of("User", null), o -> ids.add(o.identifier().value()));
        }
        return ids;
    }

    private void assertMalformed(String body) {
        ConnectorException e = assertThrows(ConnectorException.class, () -> searchIds(body));
        assertEquals(ErrorCode.OTHER, e.getErrorCode());
        assertTrue(e.getMessage().startsWith("malformed SCIM response"), e.getMessage());
    }

    @Test
    void rejectsNonArrayResources() {
        assertMalformed("{\"totalResults\":1,\"Resources\":{\"id\":\"1\"}}");
    }

    @Test
    void rejectsResourceWithoutStringId() {
        assertMalformed("{\"totalResults\":1,\"Resources\":[{\"userName\":\"a\"}]}");
        assertMalformed("{\"totalResults\":1,\"Resources\":[{\"id\":7}]}");
        assertMalformed("{\"totalResults\":1,\"Resources\":[\"1\"]}");
    }

    @Test
    void rejectsScalarPayload() {
        assertMalformed("\"oops\"");
    }

    @Test
    void rejectsMissingResourcesWhenResultsAreAnnounced() {
        assertMalformed("{\"totalResults\":3}");
    }

    @Test
    void rejectsNonNumericPagingValues() {
        assertMalformed("{\"totalResults\":\"many\",\"Resources\":[]}");
    }

    @Test
    void rejectsInconsistentPagingMetadata() {
        assertMalformed("{\"totalResults\":1,\"startIndex\":2,\"Resources\":[{\"id\":\"1\"}]}");
        assertMalformed("{\"totalResults\":1,\"Resources\":[]}");
        assertMalformed("{\"totalResults\":-1,\"Resources\":[]}");
        assertMalformed("{\"totalResults\":\"-1\",\"Resources\":[]}");
        assertMalformed("{\"itemsPerPage\":-1,\"Resources\":[]}");
        assertMalformed("{\"itemsPerPage\":\"-1\",\"Resources\":[]}");
        assertMalformed("{\"startIndex\":0,\"Resources\":[]}");
        assertMalformed("{\"startIndex\":\"0\",\"Resources\":[]}");
    }

    @Test
    void acceptsEmptyListResponse() throws ConnectorException {
        assertEquals(List.of(), searchIds("{\"schemas\":[\"urn:ietf:params:scim:api:messages:2.0:ListResponse\"],"
                + "\"totalResults\":0}"));
        assertEquals(List.of(), searchIds("{\"totalResults\":0,\"Resources\":[]}"));
        assertEquals(List.of(), searchIds("{}"));
    }

    @Test
    void acceptsNumericPagingValuesAsStrings() throws ConnectorException {
        assertEquals(List.of("1"), searchIds("{\"totalResults\":\"1\",\"startIndex\":\"1\",\"itemsPerPage\":\"1\","
                + "\"Resources\":[{\"id\":\"1\"}]}"));
    }

    @Test
    void acceptsPlainJsonResponseToScimRequest() throws ConnectorException {
        responseContentType.set("application/json");
        assertEquals(List.of("1"), searchIds("{\"totalResults\":1,\"Resources\":[{\"id\":\"1\"}]}"));
    }

    @Test
    void strictProviderAcceptsScimMediaType() throws Exception {
        try (FakeScimServer fake = new FakeScimServer(); ScimConnector connector = new ScimConnector()) {
            fake.strictMediaType(true);
            connector.init(ConnectorContext.of("strict", MapConnectorConfiguration.builder()
                    .connection(ConnectionSettings.builder().url(fake.baseUri().toString()).build()).build()));
            String id = connector.create(new CreateRequest("User", Identifier.of("strict"), List.of(Attribute.of("userName", "strict"))))
                    .identifier().value();
            connector.update(new UpdateRequest("User", Identifier.of(id),
                    List.of(Modification.replace("displayName", "Strict"))));
            assertEquals("Strict", fake.users().get(id).path("displayName").asString());
            for (FakeScimServer.Recorded r : fake.requests) {
                if (!r.body().isEmpty()) {
                    assertEquals(ScimConnector.SCIM_MEDIA_TYPE, r.contentType(), r.method());
                }
            }
        }
    }

    @Test
    void contentTypeCanFallBackToPlainJson() throws Exception {
        try (FakeScimServer fake = new FakeScimServer(); ScimConnector connector = new ScimConnector()) {
            fake.strictMediaType(true);
            connector.init(ConnectorContext.of("lenient", MapConnectorConfiguration.builder()
                    .connection(ConnectionSettings.builder().url(fake.baseUri().toString()).build())
                    .property(ScimConnector.PROP_CONTENT_TYPE, "application/json").build()));
            ConnectorException e = assertThrows(ConnectorException.class, () -> connector.create(
                    new CreateRequest("User", Identifier.of("plain"), List.of(Attribute.of("userName", "plain")))));
            assertTrue(e.getMessage().contains("415"), e.getMessage());
            assertEquals("application/json", fake.requests.getLast().contentType());
        }
    }
}
