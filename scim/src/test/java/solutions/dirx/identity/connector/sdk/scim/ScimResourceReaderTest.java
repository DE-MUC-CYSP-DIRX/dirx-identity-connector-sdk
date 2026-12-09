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

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.UpdateRequest;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Read path: attribute names of resources, requested attributes and filters. */
class ScimResourceReaderTest {

    private static final String CORE = ScimConnector.USER_SCHEMA;
    private static final String ENTERPRISE = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";
    private static final String USER = """
            {'schemas':['%s','%s'],'id':'1','userName':'jdoe','active':true,
             'name':{'givenName':'John','familyName':'Doe'},
             'emails':[{'type':'work','value':'w@example.com','primary':true},{'type':'home','value':'h@example.com'},
                       {'value':'x@example.com'},{'type':'bad type','value':'y@example.com'}],
             'addresses':[{'type':'work','locality':'Munich','postalCode':'80331'}],
             'groups':[{'value':'g1','display':'Admins','type':'direct'}],
             'x-tags':['a','b'],
             '%s':{'employeeNumber':'00042','costCenter':4711,'manager':{'value':'m1','displayName':'Boss'}},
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

    private static Map<String, List<Object>> read(JsonNode resource, String objectType, String... requested) {
        ScimSchemaModel model = ScimSchemaModel.builtIn();
        ScimResourceReader reader = new ScimResourceReader(model, objectType, n -> model.resolve(objectType, n),
                List.of(requested));
        Map<String, List<Object>> result = new LinkedHashMap<>();
        reader.toAttributes(resource).forEach(a -> result.put(a.name(), a.values()));
        return result;
    }

    private ScimConnector connector(String... properties) throws ConnectorException {
        MapConnectorConfiguration.Builder config = MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().url(server.baseUri().toString()).build())
                .property("maxRetries", "0")
                .property(ScimConnector.PROP_DISCOVERY, "off");
        Map<String, List<String>> values = new LinkedHashMap<>();
        for (int i = 0; i < properties.length; i += 2) {
            values.computeIfAbsent(properties[i], k -> new ArrayList<>()).add(properties[i + 1]);
        }
        values.forEach((name, v) -> config.property(name, v.toArray(String[]::new)));
        connector = new ScimConnector();
        connector.init(ConnectorContext.of("test", config.build()));
        return connector;
    }

    @Test
    void readsTypedUntypedReferenceAndExtensionNames() {
        Map<String, List<Object>> attributes = read(json(USER), "User");
        Map<String, List<Object>> expected = new LinkedHashMap<>();
        expected.put("userName", List.of("jdoe"));
        expected.put("active", List.of(true));
        expected.put("name.givenName", List.of("John"));
        expected.put("name.familyName", List.of("Doe"));
        expected.put("emails@work", List.of("w@example.com"));
        expected.put("emails@work.primary", List.of(true));
        expected.put("emails@home", List.of("h@example.com"));
        expected.put("emails.value", List.of("x@example.com", "y@example.com"));
        expected.put("emails.type", List.of("bad type"));
        expected.put("addresses@work.locality", List.of("Munich"));
        expected.put("addresses@work.postalCode", List.of("80331"));
        expected.put("groups.value", List.of("g1"));
        expected.put("groups.display", List.of("Admins"));
        expected.put("groups.type", List.of("direct"));
        expected.put("x-tags", List.of("a", "b"));
        expected.put(ENTERPRISE + ":employeeNumber", List.of("00042"));
        expected.put(ENTERPRISE + ":costCenter", List.of(4711));
        expected.put(ENTERPRISE + ":manager.value", List.of("m1"));
        expected.put(ENTERPRISE + ":manager.displayName", List.of("Boss"));
        expected.put("meta.resourceType", List.of("User"));
        expected.put("meta.lastModified", List.of("2026-01-01T00:00:00Z"));
        assertEquals(expected, attributes);

        Map<String, List<Object>> group = read(json("{'id':'g','displayName':'Admins',"
                + "'members':[{'value':'1','type':'User','display':'John'},{'value':'2','type':'Group'}]}"), "Group");
        assertEquals(List.of("1", "2"), group.get("members.value"));
        assertEquals(List.of("User", "Group"), group.get("members.type"));
        assertEquals(Set.of("displayName", "members.value", "members.type", "members.display"), group.keySet());
    }

    @Test
    void readsCoreSchemaContainersUnqualified() {
        Map<String, List<Object>> attributes = read(json("{'id':'1','" + CORE + "':{'userName':'jdoe'}}"), "User");
        assertEquals(Map.of("userName", List.of("jdoe")), attributes);
    }

    @Test
    void returnsRequestedAttributesByCanonicalName() {
        JsonNode user = json(USER);
        assertEquals(Set.of("emails@work"), read(user, "User", "emails@work.value").keySet());
        assertEquals(Set.of("name.givenName", "name.familyName"), read(user, "User", "NAME").keySet());
        assertEquals(Set.of(ENTERPRISE + ":employeeNumber"),
                read(user, "User", ENTERPRISE + ".employeeNumber").keySet());
        assertEquals(Set.of(ENTERPRISE + ":manager.value", ENTERPRISE + ":manager.displayName"),
                read(user, "User", ENTERPRISE + "::manager").keySet());
        assertEquals(Set.of(), read(user, "User", "not a name").keySet());

        Map<String, List<Object>> whole = read(user, "User", "emails");
        assertEquals(4, whole.get("emails").size());
        assertEquals(json("{'type':'work','value':'w@example.com','primary':true}"),
                json((String) whole.get("emails").getFirst()));
        assertTrue(whole.containsKey("emails@work") && whole.containsKey("emails.value"));
        assertTrue(!read(user, "User").containsKey("emails"));
    }

    @Test
    void readsWhatTheWriterWrites() {
        ScimSchemaModel model = ScimSchemaModel.builtIn();
        List<Attribute> written = List.of(
                Attribute.of("userName", "jdoe"),
                Attribute.of("active", true),
                Attribute.of("name.givenName", "John"),
                Attribute.of("emails@work", "w@example.com"),
                Attribute.of("emails@work.primary", true),
                Attribute.of("emails@home", "h@example.com"),
                Attribute.of("emails.value", "a@example.com", "b@example.com"),
                Attribute.of("addresses@work.locality", "Munich"),
                Attribute.of(ENTERPRISE + ":employeeNumber", "00042"),
                Attribute.of(ENTERPRISE + ":manager.value", "m1"));
        JsonNode resource = new ScimResourceWriter(model, "User", n -> model.resolve("User", n), false, false,
                p -> model.isMultiValued("User", p)).toResource(written, List.of(CORE));
        Map<String, List<Object>> expected = new LinkedHashMap<>();
        written.forEach(a -> expected.put(a.name(), a.values()));
        assertEquals(expected, read(resource, "User"));
    }

    @Test
    void translatesTypedAndExtensionFilters() throws ConnectorException {
        connector(ScimConnector.PROP_ATTRIBUTE_TYPES, ENTERPRISE + ":costCenter=integer");
        ScimFilterTranslator user = connector.filterTranslator("User");
        assertEquals("emails[type eq \"work\" and value eq \"a@example.com\"]",
                user.translate(Filters.eq("emails@work", "a@example.com")));
        assertEquals("(addresses[type eq \"work\" and locality sw \"Mu\"] and emails[type eq \"home\" and value pr])",
                user.translate(Filters.and(Filters.startsWith("addresses@work.locality", "Mu"),
                        Filters.present("emails@home"))));
        assertEquals(ENTERPRISE + ":department eq \"R&D\"", user.translate(Filters.eq(ENTERPRISE + ".department", "R&D")));
        assertEquals(ENTERPRISE + ":costCenter eq 4711", user.translate(Filters.eq(ENTERPRISE + "::costCenter", "4711")));
        assertEquals("userName eq \"jdoe\"", user.translate(Filters.eq(CORE + ":userName", "jdoe")));
        assertEquals("x-level eq 3", user.translate(Filters.eq("x-level{n}", "3")));
        assertEquals("active eq true", user.translate(Filters.eq("active", "TRUE")));
        assertEquals("employeeNumber eq \"00042\"", user.translate(Filters.eq("employeeNumber{s}", "00042")));
        for (String name : List.of("emails@wo\"rk", "emails[type eq \"x\"]", "emails@work.value.x", "a b")) {
            assertThrows(IllegalArgumentException.class, () -> user.translate(Filters.eq(name, "x")), name);
        }
        assertThrows(IllegalArgumentException.class, () -> user.translate(Filters.eq("active", "true or userName pr")));
    }

    @Test
    void searchesWithTranslatedAttributesAndFilters() throws ConnectorException {
        connector();
        connector.create(new CreateRequest("User", Identifier.of("jdoe"), List.of(Attribute.of("userName", "jdoe"),
                Attribute.of("emails@work", "w@example.com"), Attribute.of("emails@home", "h@example.com"),
                Attribute.of(ENTERPRISE + ":department", "R&D"), Attribute.of("title", "Dev"))));
        connector.create(new CreateRequest("User", Identifier.of("other"), List.of(Attribute.of("userName", "other"),
                Attribute.of("emails@home", "w@example.com"))));
        List<ConnectorObject> found = new ArrayList<>();
        connector.search(SearchRequest.of("User", Filters.eq("emails@work", "W@example.com"))
                .withAttributesToGet(Set.of("emails@work", ENTERPRISE + ".department", "unknown attr")), found::add);
        assertEquals(1, found.size());
        ConnectorObject user = found.getFirst();
        assertEquals(Set.of("emails@work", ENTERPRISE + ":department"),
                user.attributes().stream().map(Attribute::name).collect(java.util.stream.Collectors.toSet()));
        String uri = URLDecoder.decode(server.requests.getLast().uri(), StandardCharsets.UTF_8);
        assertTrue(uri.contains("filter=emails[type eq \"work\" and value eq \"W@example.com\"]"), uri);
        assertTrue(uri.contains("attributes=emails," + ENTERPRISE + ":department&"), uri);

        found.clear();
        connector.search(SearchRequest.read("User", user.identifier())
                .withAttributesToGet(Set.of(ENTERPRISE + ":department")), found::add);
        assertEquals(List.of("R&D"), found.getFirst().attribute(ENTERPRISE + ":department").orElseThrow().values());
    }

    @Test
    void aliasesApplyOnWriteReadFilterAndRequestedAttributes() throws ConnectorException {
        connector(ScimConnector.PROP_ATTRIBUTE_ALIASES, "workMail=emails@work",
                ScimConnector.PROP_ATTRIBUTE_ALIASES, "dept=" + ENTERPRISE + ":department");
        connector.create(new CreateRequest("User", Identifier.of("jdoe"), List.of(Attribute.of("userName", "jdoe"),
                Attribute.of("workMail", "w@example.com"), Attribute.of("workMail.primary", "true"),
                Attribute.of("dept", "R&D"))));
        ObjectNode stored = server.users().values().iterator().next();
        assertEquals("[{\"type\":\"work\",\"value\":\"w@example.com\",\"primary\":true}]",
                stored.get("emails").toString());
        assertEquals("R&D", stored.path(ENTERPRISE).path("department").asString());

        List<ConnectorObject> found = new ArrayList<>();
        connector.search(SearchRequest.of("User", Filters.eq("dept", "R&D")), found::add);
        assertEquals(Set.of("userName", "workMail", "workMail.primary", "dept", "meta.resourceType"),
                found.getFirst().attributes().stream().map(Attribute::name)
                        .filter(n -> !n.startsWith("meta.") || n.equals("meta.resourceType"))
                        .collect(java.util.stream.Collectors.toSet()));
        String uri = URLDecoder.decode(server.requests.getLast().uri(), StandardCharsets.UTF_8);
        assertTrue(uri.contains("filter=" + ENTERPRISE + ":department eq \"R&D\""), uri);

        found.clear();
        connector.search(SearchRequest.read("User", Identifier.of(stored.path("id").asString()))
                .withAttributesToGet(Set.of("workMail", "dept")), found::add);
        assertEquals(Set.of("workMail", "dept"),
                found.getFirst().attributes().stream().map(Attribute::name).collect(java.util.stream.Collectors.toSet()));
        uri = URLDecoder.decode(server.requests.getLast().uri(), StandardCharsets.UTF_8);
        assertTrue(uri.contains("attributes=emails," + ENTERPRISE + ":department")
                || uri.contains("attributes=" + ENTERPRISE + ":department,emails"), uri);

        server.requests.clear();
        connector.update(new UpdateRequest("User", Identifier.of(stored.path("id").asString()),
                List.of(Modification.replace("workMail", "n@example.com"))));
        assertTrue(server.requests.getFirst().body().contains("emails[type eq \\\"work\\\"].value"),
                server.requests.getFirst().body());
        assertEquals("n@example.com", server.users().values().iterator().next().get("emails").get(0).path("value").asString());
    }
}