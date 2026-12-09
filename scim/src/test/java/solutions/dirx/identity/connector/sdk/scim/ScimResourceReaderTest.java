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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.rest.Json;
import solutions.dirx.identity.connector.sdk.scim.ScimAttributeDefinition.Type;
import tools.jackson.databind.JsonNode;

/** Read path: resources as structured attributes, requested attributes and filters. */
class ScimResourceReaderTest {

    private static final String CORE = ScimConnector.USER_SCHEMA;
    private static final String ENTERPRISE = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";
    private static final String USER = """
            {'schemas':['%s','%s'],'id':'1','userName':'jdoe','active':true,
             'name':{'givenName':'John','familyName':'Doe'},
             'emails':[{'type':'work','value':'w@example.com','primary':true},{'value':'x@example.com'}],
             'x-tags':['a','b'],
             '%s':{'employeeNumber':'00042','manager':{'value':'m1','displayName':'Boss'}},
             'meta':{'resourceType':'User','lastModified':'2026-01-01T00:00:00Z'}}
            """.formatted(CORE, ENTERPRISE, ENTERPRISE);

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

    private static Map<String, List<Object>> read(ScimSchemaModel model, JsonNode resource, String objectType) {
        Map<String, List<Object>> result = new LinkedHashMap<>();
        new ScimResourceReader(model, objectType).toAttributes(resource).forEach(a -> result.put(a.name(), a.values()));
        return result;
    }

    private static Map<String, List<Object>> read(JsonNode resource, String objectType) {
        return read(ScimSchemaModel.builtIn(), resource, objectType);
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

    private static SearchRequest withFilter(SearchRequest r, SearchFilter filter) {
        return new SearchRequest(r.objectType(), r.base(), r.scope(), filter, r.attributesToGet(), r.pageSize(),
                r.pageCookie(), r.options());
    }

    private static Set<String> names(ConnectorObject object) {
        return object.attributes().stream().map(Attribute::name).collect(Collectors.toSet());
    }

    @Test
    void readsComplexValuesAndExtensionAttributes() {
        Map<String, List<Object>> expected = new LinkedHashMap<>();
        expected.put("userName", List.of("jdoe"));
        expected.put("active", List.of(true));
        expected.put("name", List.of(ComplexValue.of("givenName", "John", "familyName", "Doe")));
        expected.put("emails", List.of(ComplexValue.of("type", "work", "value", "w@example.com", "primary", true),
                ComplexValue.of("value", "x@example.com")));
        expected.put("x-tags", List.of("a", "b"));
        expected.put(ENTERPRISE + ":employeeNumber", List.of("00042"));
        expected.put(ENTERPRISE + ":manager", List.of(ComplexValue.of("value", "m1", "displayName", "Boss")));
        expected.put("meta", List.of(ComplexValue.of("resourceType", "User",
                "lastModified", Instant.parse("2026-01-01T00:00:00Z"))));
        assertEquals(expected, read(json(USER), "User"));

        Map<String, List<Object>> group = read(json("{'id':'g','displayName':'Admins',"
                + "'members':[{'value':'1','type':'User','display':'John'},{'value':'2','type':'Group'}]}"), "Group");
        assertEquals(List.of(ComplexValue.of("value", "1", "type", "User", "display", "John"),
                ComplexValue.of("value", "2", "type", "Group")), group.get("members"));
    }

    @Test
    void readsCoreSchemaContainersUnqualifiedAndConvertsByType() {
        assertEquals(Map.of("userName", List.of("jdoe")),
                read(json("{'id':'1','" + CORE + "':{'userName':'jdoe'}}"), "User"));

        ScimSchemaModel model = ScimSchemaModel.builtIn().toBuilder()
                .attributeType("x-score", Type.DECIMAL).attributeType("x-since", Type.DATE_TIME).build();
        Map<String, List<Object>> values = read(model, json("{'x-score':1.50,'x-since':'2024-01-01T00:00:00Z',"
                + "'x509Certificates':[{'value':'AQI='}],'x-bad':'not a date'}"), "User");
        assertTrue(values.get("x-score").getFirst() instanceof BigDecimal score && score.compareTo(new BigDecimal("1.5")) == 0,
                values.toString());
        assertEquals(Instant.parse("2024-01-01T00:00:00Z"), values.get("x-since").getFirst());
        assertArrayEquals(new byte[] {1, 2}, (byte[]) ((ComplexValue) values.get("x509Certificates").getFirst())
                .first("value").orElseThrow());
        assertEquals(List.of("not a date"), values.get("x-bad"));
    }

    @Test
    void readsWhatTheWriterWrites() throws ConnectorException {
        ScimSchemaModel model = ScimSchemaModel.builtIn();
        List<Attribute> written = List.of(
                Attribute.of("userName", "jdoe"),
                Attribute.of("active", "true"),
                Attribute.of("name", ComplexValue.of("givenName", "John")),
                Attribute.of("emails", ComplexValue.of("type", "work", "value", "w@example.com", "primary", "true"),
                        ComplexValue.of("value", "a@example.com")),
                Attribute.of(ENTERPRISE + ":employeeNumber", "00042"),
                Attribute.of(ENTERPRISE + ":manager", ComplexValue.of("value", "m1")));
        JsonNode resource = new ScimResourceWriter(model, "User", false, false).toResource(written, List.of(CORE));
        Map<String, List<Object>> expected = new LinkedHashMap<>();
        written.forEach(a -> expected.put(a.name(), a.values()));
        expected.put("active", List.of(true));
        expected.put("emails", List.of(ComplexValue.of("type", "work", "value", "w@example.com", "primary", true),
                ComplexValue.of("value", "a@example.com")));
        assertEquals(expected, read(resource, "User"));
    }

    @Test
    void searchesWithNativeFiltersAndRequestedAttributes() throws ConnectorException {
        connector();
        connector.create(new CreateRequest("User", Identifier.of("jdoe"), List.of(Attribute.of("userName", "jdoe"),
                Attribute.of("emails", ComplexValue.of("type", "work", "value", "w@example.com")),
                Attribute.of(ENTERPRISE + ":department", "R&D"), Attribute.of("title", "Dev"),
                Attribute.of("name", ComplexValue.of("givenName", "John", "familyName", "Doe")))));
        connector.create(new CreateRequest("User", Identifier.of("other"), List.of(Attribute.of("userName", "other"),
                Attribute.of("emails", ComplexValue.of("type", "home", "value", "w@example.com")))));

        List<ConnectorObject> found = new ArrayList<>();
        connector.search(SearchRequest.of("User", Filters.elementMatch("emails",
                        Filters.and(Filters.eq("type", "work"), Filters.eq("value", "W@example.com"))))
                .withAttributesToGet(Set.of("emails", ENTERPRISE + ":department", "name.givenName", "unknown attr")),
                found::add);
        assertEquals(1, found.size());
        ConnectorObject user = found.getFirst();
        assertEquals(Set.of("emails", ENTERPRISE + ":department", "name"), names(user));
        assertEquals(List.of(ComplexValue.of("givenName", "John")), user.attribute("name").orElseThrow().values());
        String uri = URLDecoder.decode(server.requests.getLast().uri(), StandardCharsets.UTF_8);
        assertTrue(uri.contains("filter=emails[(type eq \"work\" and value eq \"W@example.com\")]"), uri);
        assertTrue(uri.contains("attributes="), uri);
        for (String entry : List.of("emails", ENTERPRISE + ":department", "name.givenName")) {
            assertTrue(uri.contains(entry), uri);
        }

        found.clear();
        connector.search(SearchRequest.of("User", Filters.not(Filters.eq("userName", "jdoe"))), found::add);
        assertEquals(List.of("other"), found.stream().map(o -> o.attribute("userName").orElseThrow().values()
                .getFirst()).toList());
        uri = URLDecoder.decode(server.requests.getLast().uri(), StandardCharsets.UTF_8);
        assertTrue(uri.contains("filter=not(userName eq \"jdoe\")"), uri);
    }

    @Test
    void readsByIdAndEvaluatesTheFilterLocally() throws ConnectorException {
        connector();
        String id = connector.create(new CreateRequest("User", Identifier.of("jdoe"), List.of(
                Attribute.of("userName", "jdoe"), Attribute.of(ENTERPRISE + ":department", "R&D")))).identifier().value();
        List<ConnectorObject> found = new ArrayList<>();
        connector.search(SearchRequest.read("User", Identifier.of(id))
                .withAttributesToGet(Set.of(ENTERPRISE + ":department")), found::add);
        assertEquals(Set.of(ENTERPRISE + ":department"), names(found.getFirst()));
        assertTrue(URLDecoder.decode(server.requests.getLast().uri(), StandardCharsets.UTF_8)
                .contains("attributes=" + ENTERPRISE + ":department"), server.requests.getLast().uri());

        found.clear();
        connector.search(withFilter(SearchRequest.read("User", Identifier.of(id)), Filters.eq("userName", "other"))
                .withAttributesToGet(Set.of("title")), found::add);
        assertEquals(List.of(), found);
        assertTrue(!server.requests.getLast().uri().contains("attributes="), server.requests.getLast().uri());
        connector.search(withFilter(SearchRequest.read("User", Identifier.of(id)), Filters.eq("USERNAME", "JDOE"))
                .withAttributesToGet(Set.of("title")), found::add);
        assertEquals(1, found.size());
    }
}
