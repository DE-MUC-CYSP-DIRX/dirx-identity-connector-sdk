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
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.rest.RestResponse;
import tools.jackson.databind.JsonNode;

class ScimHelpersTest {

    private final ScimFilterTranslator translator = new ScimFilterTranslator(
            ScimSchemaModel.builtIn().toBuilder().nonStringAttributes(List.of("active")).build(), "User");
    private final ScimFilterTranslator typed = new ScimFilterTranslator(ScimSchemaModel.builtIn(), "User");

    @Test
    void translatesFilters() throws ConnectorException {
        assertEquals("userName eq \"a\\\"b\"", translator.translate(Filters.eq("userName", "a\"b")));
        assertEquals("active eq true", translator.translate(Filters.eq("active", "true")));
        assertEquals("(userName sw \"j\" and not(title pr))",
                translator.translate(Filters.and(Filters.startsWith("userName", "j"), Filters.not(Filters.present("title")))));
        assertEquals("(emails.value ew \"@x.com\" or displayName co \"x\")",
                translator.translate(Filters.or(Filters.endsWith("emails.value", "@x.com"), Filters.contains("displayName", "x"))));
        assertEquals("meta.lastModified ge \"2024-01-01T00:00:00Z\"",
                translator.translate(Filters.ge("meta.lastModified", "2024-01-01T00:00:00Z")));
        ConnectorException e = assertThrows(ConnectorException.class, () -> translator.translate(Filters.approx("a", "b")));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
    }

    @Test
    void translatesNativeOperatorsWithTypedLiterals() throws ConnectorException {
        assertEquals("not(userName eq \"x\")", typed.translate(Filters.not(Filters.eq("userName", "x"))));
        assertEquals("userName ne \"x\"", typed.notEqualTo("userName", "x"));
        assertEquals("active eq true", typed.translate(Filters.eq("active", "TRUE")));
        assertEquals("meta.lastModified gt \"2024-01-01T00:00:00Z\"",
                typed.translate(Filters.gt("meta.lastModified", java.time.Instant.parse("2024-01-01T00:00:00Z"))));
        assertEquals("meta.created lt \"2024-01-01T00:00:00Z\"",
                typed.translate(Filters.lt("meta.created", "2024-01-01T00:00:00Z")));
        assertEquals("userName eq \"x\"",
                typed.translate(Filters.eq("urn:ietf:params:scim:schemas:core:2.0:User:userName", "x")));
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> typed.translate(Filters.eq("active", "maybe")));
        assertEquals(ErrorCode.SCHEMA_VIOLATION, e.getErrorCode());
    }

    @Test
    void rendersLiteralsOfUnknownAttributesByTheirJavaType() throws ConnectorException {
        assertEquals("x-flag eq true", typed.translate(Filters.eq("x-flag", Boolean.TRUE)));
        assertEquals("x-count gt 5", typed.translate(Filters.gt("x-count", 5)));
        assertEquals("x-name eq \"true\"", typed.translate(Filters.eq("x-name", "true")));
        assertEquals("x-flag eq false", translator.translate(Filters.eq("x-flag", Boolean.FALSE)));
    }

    @Test
    void translatesElementMatchAsValuePath() throws ConnectorException {
        assertEquals("emails[(type eq \"work\" and value co \"@x.com\")]", typed.translate(Filters.elementMatch("emails",
                Filters.and(Filters.eq("type", "work"), Filters.contains("value", "@x.com")))));
        assertEquals("emails[primary eq true]", typed.translate(Filters.elementMatch("emails",
                Filters.eq("primary", "true"))));
        ConnectorException e = assertThrows(ConnectorException.class, () -> typed.translate(Filters.elementMatch(
                "emails", Filters.elementMatch("x", Filters.present("y")))));
        assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
        assertEquals("emails[type eq \"work\"].value",
                typed.path(solutions.dirx.identity.connector.sdk.api.model.AttributePath.parse(
                        "emails[type eq \"work\"].value")));
    }

    @Test
    void rejectsNonStringFilterInjectionAndInvalidAttributes() {
        assertEquals(ErrorCode.SCHEMA_VIOLATION, assertThrows(ConnectorException.class,
                () -> translator.translate(Filters.eq("active", "true or userName pr"))).getErrorCode());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(ConnectorException.class,
                () -> translator.translate(Filters.eq("userName\" or active eq true --", "x"))).getErrorCode());
        assertThrows(ConnectorException.class, () -> translator.present("bad attr"));
        for (String path : List.of("urn:example:x) or (active:department",
                "urn:example:x:bad.name.extra", "urn:example:x:bad%20name", "relative:department")) {
            assertThrows(ConnectorException.class, () -> translator.present(path), path);
        }
        assertThrows(Exception.class, () -> translator.substring("userName", null, List.of(), null));
    }

    @Test
    void allowsUrnExtensionAttributePaths() throws ConnectorException {
        assertEquals("urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department eq \"Eng\"",
                translator.translate(Filters.eq(
                        "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department", "Eng")));
        assertEquals("urn:example:scim:schemas:HR+Data%20Team:2.0:User:department.name pr",
                translator.present("urn:example:scim:schemas:HR+Data%20Team:2.0:User:department.name"));
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(ConnectorException.class, () -> translator.translate(
                Filters.eq("https://example.com/schema%2Bv1:department", "Eng"))).getErrorCode());
    }

    @Test
    void scimConnectorRejectsBlankEndpointMappingAndGuardsLifecycle() throws ConnectorException {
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
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class, connector::test).getErrorCode());

        var config = solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration.builder()
                .connection(solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings.builder()
                        .url("http://localhost:1").build())
                .build();
        connector.init(solutions.dirx.identity.connector.sdk.api.config.ConnectorContext.of("scim-test", config));
        connector.close();
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class, connector::test).getErrorCode());
    }

    @Test
    void scimConnectorPagesWithoutTotalResultsAndSkipsEmptyUpdates() throws Exception {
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
                    List.of()));
            assertEquals(0, patchCount.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void buildsPatchOperations() throws ConnectorException {
        ScimSchemaModel model = ScimSchemaModel.builtIn();
        JsonNode body = ScimPatch.build(List.of(
                Modification.replace("displayName", "New"),
                Modification.remove("title"),
                Modification.add("emails", ComplexValue.of("value", "a@x.com", "type", "work")),
                Modification.replace("active", "true"),
                Modification.replace("name.givenName", "G"),
                Modification.replace("emails[type eq \"work\"].value", "b@x.com"),
                Modification.replace("emails[type eq \"home\"]", ComplexValue.of("value", "h@x.com")),
                Modification.remove("emails[type eq \"work\"]"),
                Modification.replace("urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:manager", "42"),
                Modification.add("x509Certificates", ComplexValue.of("value", new byte[] {1, 2}))), model, "User");

        assertEquals(ScimPatch.PATCH_OP_SCHEMA, body.path("schemas").get(0).asString());
        JsonNode ops = body.path("Operations");
        assertEquals(10, ops.size());
        assertEquals("{\"op\":\"replace\",\"path\":\"displayName\",\"value\":\"New\"}", ops.get(0).toString());
        assertEquals("{\"op\":\"remove\",\"path\":\"title\"}", ops.get(1).toString());
        assertEquals("{\"op\":\"add\",\"path\":\"emails\",\"value\":[{\"value\":\"a@x.com\",\"type\":\"work\"}]}",
                ops.get(2).toString());
        assertEquals("{\"op\":\"replace\",\"path\":\"active\",\"value\":true}", ops.get(3).toString());
        assertEquals("{\"op\":\"replace\",\"path\":\"name.givenName\",\"value\":\"G\"}", ops.get(4).toString());
        assertEquals("{\"op\":\"replace\",\"path\":\"emails[type eq \\\"work\\\"].value\",\"value\":\"b@x.com\"}",
                ops.get(5).toString());
        assertEquals("{\"op\":\"replace\",\"path\":\"emails[type eq \\\"home\\\"]\",\"value\":{\"value\":\"h@x.com\"}}",
                ops.get(6).toString());
        assertEquals("{\"op\":\"remove\",\"path\":\"emails[type eq \\\"work\\\"]\"}", ops.get(7).toString());
        assertEquals("{\"op\":\"replace\",\"path\":\"urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:manager\","
                + "\"value\":{\"value\":\"42\"}}", ops.get(8).toString());
        assertEquals("[{\"value\":\"AQI=\"}]", ops.get(9).path("value").toString());

        JsonNode group = ScimPatch.build(List.of(Modification.removeValues("members", "1", "2")), model, "Group");
        assertEquals("members[(value eq \"1\" or value eq \"2\")]",
                group.path("Operations").get(0).path("path").asString());

        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(ConnectorException.class, () -> ScimPatch.build(
                List.of(Modification.replace("displayName", "a", "b")), model, "User")).getErrorCode());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(ConnectorException.class, () -> ScimPatch.build(
                List.of(Modification.replace("emails[type eq \"work\"]", ComplexValue.of("value", "a"),
                        ComplexValue.of("value", "b"))), model, "User")).getErrorCode());
        assertEquals(ErrorCode.SCHEMA_VIOLATION, assertThrows(ConnectorException.class, () -> ScimPatch.build(
                List.of(Modification.replace("active", "maybe")), model, "User")).getErrorCode());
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
