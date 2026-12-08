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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpHeaders;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.RetryableConnectorException;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.rest.RestResponse;
import tools.jackson.databind.JsonNode;

class ScimHelpersTest {

    private final ScimFilterTranslator translator = new ScimFilterTranslator(Set.of("active")::contains);

    @Test
    void translatesFilters() throws ConnectorException {
        assertEquals("userName eq \"a\\\"b\"", translator.translate(Filters.eq("userName", "a\"b")));
        assertEquals("active eq true", translator.translate(Filters.eq("active", "true")));
        assertEquals("(userName sw \"j\" and not(title pr))",
                translator.translate(Filters.and(Filters.startsWith("userName", "j"), Filters.not(Filters.present("title")))));
        assertEquals("(emails.value ew \"@x.com\" or displayName co \"x\")",
                translator.translate(Filters.or(Filters.endsWith("emails.value", "@x.com"), Filters.contains("displayName", "x"))));
        assertEquals("meta.lastModified ge \"2024-01-01\"", translator.translate(Filters.ge("meta.lastModified", "2024-01-01")));
        ConnectorException e = assertThrows(ConnectorException.class, () -> translator.translate(Filters.approx("a", "b")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
    }

    @Test
    void rejectsNonStringFilterInjectionAndInvalidAttributes() {
        assertThrows(IllegalArgumentException.class,
                () -> translator.translate(Filters.eq("active", "true or userName pr")));
        assertThrows(IllegalArgumentException.class,
                () -> translator.translate(Filters.eq("userName\" or active eq true --", "x")));
        assertThrows(IllegalArgumentException.class,
                () -> translator.present("bad attr"));
        for (String path : List.of("urn:example:bad%2:department", "urn:example:x) or (active:department",
                "urn:example:x:bad.name.extra", "urn:example:x:bad%20name", "relative:department")) {
            assertThrows(IllegalArgumentException.class, () -> translator.present(path));
        }
        assertThrows(IllegalArgumentException.class,
                () -> translator.substring("userName", null, List.of(), null));
    }

    @Test
    void allowsUrnExtensionAttributePaths() throws ConnectorException {
        assertEquals("urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department eq \"Eng\"",
                translator.translate(Filters.eq(
                        "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department", "Eng")));
        assertEquals("urn:example:scim:schemas:HR+Data%20Team:2.0:User:department.name pr",
                translator.present("urn:example:scim:schemas:HR+Data%20Team:2.0:User:department.name"));
        assertEquals("https://example.com/schema%2Bv1:department eq \"Eng\"",
                translator.translate(Filters.eq("https://example.com/schema%2Bv1:department", "Eng")));
    }

    @Test
    void scimConnectorRejectsBlankEndpointMappingAndGuardsLifecycle() {
        ScimConnector connector = new ScimConnector();
        ConnectorException uninit = assertThrows(ConnectorException.class, connector::test);
        assertEquals(ErrorCode.CONFIGURATION, uninit.getErrorCode());

        var badConfig = solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration.builder()
                .connection(solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings.builder()
                        .url("http://localhost:1").build())
                .property(ScimConnector.PROP_ENDPOINTS, " = ")
                .build();
        ConnectorException bad = assertThrows(ConnectorException.class, () -> connector.init(
                solutions.dirx.identity.connector.sdk.api.config.ConnectorContext.of("scim-test", badConfig)));
        assertEquals(ErrorCode.CONFIGURATION, bad.getErrorCode());
    }

    @Test
    void scimConnectorPagesWithoutTotalResultsAndSkipsEmptyPatch() throws Exception {
        java.util.concurrent.atomic.AtomicInteger patchCount = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/Users", exchange -> {
            String method = exchange.getRequestMethod();
            if ("PATCH".equals(method)) {
                patchCount.incrementAndGet();
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
                return;
            }
            String query = exchange.getRequestURI().getQuery();
            String body;
            if (query != null && query.contains("startIndex=1")) {
                body = "{\"Resources\":[{\"id\":\"1\",\"userName\":\"u1\"},{\"id\":\"2\",\"userName\":\"u2\"}]}";
            } else if (query != null && query.contains("startIndex=3")) {
                body = "{\"Resources\":[{\"id\":\"3\",\"userName\":\"u3\"}]}";
            } else {
                body = "{\"Resources\":[]}";
            }
            byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/scim+json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try (ScimConnector connector = new ScimConnector()) {
            var config = solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration.builder()
                    .connection(solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings.builder()
                            .url("http://127.0.0.1:" + server.getAddress().getPort()).build())
                    .property(ScimConnector.PROP_PAGE_SIZE, "5")
                    .build();
            connector.init(solutions.dirx.identity.connector.sdk.api.config.ConnectorContext.of("scim-test", config));
            List<String> ids = new java.util.ArrayList<>();
            connector.search(solutions.dirx.identity.connector.sdk.api.SearchRequest.of("User", null),
                    obj -> {
                        ids.add(obj.identifier().value());
                        return true;
                    });
            assertEquals(List.of("1", "2", "3"), ids);

            ids.clear();
            var request = solutions.dirx.identity.connector.sdk.api.SearchRequest.of("User", null).withPage(5, null);
            var page = connector.search(request, obj -> {
                ids.add(obj.identifier().value());
                return true;
            });
            while (page.hasMorePages()) {
                page = connector.search(request.withPage(5, page.nextPageCookie()), obj -> {
                    ids.add(obj.identifier().value());
                    return true;
                });
            }
            assertEquals(List.of("1", "2", "3"), ids);

            connector.update(new solutions.dirx.identity.connector.sdk.api.UpdateRequest(
                    "User",
                    solutions.dirx.identity.connector.sdk.api.model.Identifier.of("1"),
                    List.of(Modification.add("emails"))));
            assertEquals(0, patchCount.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void buildsPatchOperations() {
        JsonNode body = ScimPatch.build(List.of(
                Modification.replace("displayName", "New"),
                Modification.replace("title"),
                Modification.add("emails", "{\"value\":\"a@x.com\",\"type\":\"work\"}"),
                Modification.delete("members", "1", "2"),
                Modification.delete("nickName", "x")), Set.of("emails", "members")::contains);

        assertEquals(ScimPatch.PATCH_OP_SCHEMA, body.path("schemas").get(0).asString());
        JsonNode ops = body.path("Operations");
        assertEquals(6, ops.size());
        assertEquals("replace", ops.get(0).path("op").asString());
        assertEquals("New", ops.get(0).path("value").asString());
        assertEquals("remove", ops.get(1).path("op").asString());
        assertEquals("title", ops.get(1).path("path").asString());
        assertTrue(ops.get(2).path("value").isArray());
        assertEquals("work", ops.get(2).path("value").get(0).path("type").asString());
        assertEquals("members[value eq \"1\"]", ops.get(3).path("path").asString());
        assertEquals("members[value eq \"2\"]", ops.get(4).path("path").asString());
        assertEquals("nickName", ops.get(5).path("path").asString());
        assertFalse(ops.get(5).has("value"));
    }

    @Test
    void mapsScimErrorTypes() {
        assertEquals(ErrorCode.ALREADY_EXISTS, map(409, "{\"scimType\":\"uniqueness\"}").getErrorCode());
        assertEquals(ErrorCode.SCHEMA_VIOLATION, map(400, "{\"scimType\":\"mutability\"}").getErrorCode());
        assertEquals(ErrorCode.NO_SUCH_ATTRIBUTE, map(400, "{\"scimType\":\"noTarget\"}").getErrorCode());
        assertEquals(ErrorCode.INVALID_REQUEST, map(400, "{\"scimType\":\"invalidFilter\"}").getErrorCode());
        assertEquals(ErrorCode.NOT_FOUND, map(404, "not json").getErrorCode());
        assertInstanceOf(RetryableConnectorException.class, map(503, "{\"scimType\":\"uniqueness\"}"));
    }

    private static ConnectorException map(int status, String body) {
        RestResponse response = new RestResponse(status, HttpHeaders.of(Map.of(), (a, b) -> true), body);
        return ScimErrorMapper.INSTANCE.map("POST", URI.create("http://localhost/Users"), response);
    }

    @Test
    void scimConnectorIsDiscoverableInJpmsModuleLayer() throws Exception {
        java.nio.file.Path[] modulePaths = {
                java.nio.file.Path.of(solutions.dirx.identity.connector.sdk.api.Connector.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                java.nio.file.Path.of(solutions.dirx.identity.connector.sdk.rest.RestClient.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                java.nio.file.Path.of(ScimConnector.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                java.nio.file.Path.of(tools.jackson.databind.ObjectMapper.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                java.nio.file.Path.of(tools.jackson.core.JsonParser.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                java.nio.file.Path.of(com.fasterxml.jackson.annotation.JsonProperty.class.getProtectionDomain().getCodeSource().getLocation().toURI())
        };
        java.lang.module.ModuleFinder finder = java.lang.module.ModuleFinder.of(modulePaths);
        java.lang.module.Configuration cf = ModuleLayer.boot().configuration().resolveAndBind(
                finder, java.lang.module.ModuleFinder.of(),
                java.util.Set.of("solutions.dirx.identity.connector.sdk.api",
                        "solutions.dirx.identity.connector.sdk.scim"));
        ModuleLayer layer = ModuleLayer.boot().defineModulesWithOneLoader(
                cf, ClassLoader.getPlatformClassLoader());
        Class<?> api = layer.findLoader("solutions.dirx.identity.connector.sdk.api")
                .loadClass(solutions.dirx.identity.connector.sdk.api.Connector.class.getName());
        List<String> providers = java.util.ServiceLoader.load(layer, api).stream()
                .map(p -> p.type().getName())
                .toList();
        assertTrue(providers.contains(ScimConnector.class.getName()));
    }
}
