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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.databind.JsonNode;

/** Group membership from the group side ({@code members}) and the user side ({@code groups}). */
class ScimMembershipTest {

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

    private String createUser(String userName, Attribute... attributes) throws ConnectorException {
        List<Attribute> all = new ArrayList<>(List.of(attributes));
        all.add(Attribute.of("userName", userName));
        return connector.create(new CreateRequest("User", Identifier.of(userName), all)).identifier().value();
    }

    private void update(String type, String id, Modification... modifications) throws ConnectorException {
        connector.update(new UpdateRequest(type, Identifier.of(id), List.of(modifications)));
    }

    private List<JsonNode> groupPatches() {
        return server.requests.stream().filter(r -> r.method().equals("PATCH") && r.uri().contains("/Groups/"))
                .map(r -> Json.mapper().readTree(r.body())).toList();
    }

    private List<String> userWrites() {
        return server.requests.stream().filter(r -> r.uri().contains("/Users") && !r.method().equals("GET"))
                .map(r -> r.method() + " " + r.body()).toList();
    }

    private static ComplexValue member(String id) {
        return ComplexValue.of("value", id);
    }

    @Test
    void groupSideMembersAddRemoveAndReplace() throws Exception {
        connector();
        String u1 = createUser("u1");
        String u2 = createUser("u2");
        String u3 = createUser("u3");
        String g = connector.create(new CreateRequest("Group", Identifier.of("admins"),
                List.of(Attribute.of("displayName", "admins"), Attribute.of("members", member(u1))))).identifier().value();
        assertEquals(List.of(u1), server.memberIds(g));

        update("Group", g, Modification.add("members", member(u2), member(u3)));
        assertEquals(List.of(u1, u2, u3), server.memberIds(g));

        update("Group", g, Modification.removeValues("members", u2));
        assertEquals(List.of(u1, u3), server.memberIds(g));
        assertTrue(server.requests.getLast().body().contains("members[value eq \\\"" + u2 + "\\\"]"),
                server.requests.getLast().body());

        update("Group", g, Modification.replace("members", u2));
        assertEquals(List.of(u2), server.memberIds(g));
    }

    @Test
    void createAddsUserToGroupsAfterCreation() throws Exception {
        connector();
        String g1 = server.addGroup("g1");
        String g2 = server.addGroup("g2");

        String id = createUser("jdoe", Attribute.of("groups", g1, member(g2)));

        assertEquals(List.of(id), server.memberIds(g1));
        assertEquals(List.of(id), server.memberIds(g2));
        assertTrue(userWrites().stream().noneMatch(w -> w.contains("groups")), userWrites().toString());
        List<JsonNode> patches = groupPatches();
        assertEquals(2, patches.size());
        JsonNode op = patches.getFirst().path("Operations").get(0);
        assertEquals("add", op.path("op").asString());
        assertEquals("members", op.path("path").asString());
        assertEquals(id, op.path("value").get(0).path("value").asString());
        assertEquals(ScimPatch.PATCH_OP_SCHEMA, patches.getFirst().path("schemas").get(0).asString());
    }

    @Test
    void updateAddsAndRemovesMembershipWithGroupPatches() throws Exception {
        connector();
        String g1 = server.addGroup("g1");
        String g2 = server.addGroup("g2");
        String id = createUser("jdoe");

        update("User", id, Modification.add("groups", g1, member(g2)), Modification.replace("displayName", "John"));
        assertEquals(List.of(id), server.memberIds(g1));
        assertEquals(List.of(id), server.memberIds(g2));
        assertEquals("John", server.users().get(id).path("displayName").asString());

        server.requests.clear();
        update("User", id, Modification.removeValues("groups", g1));
        assertEquals(List.of(), server.memberIds(g1));
        assertEquals(List.of(id), server.memberIds(g2));
        assertEquals(List.of(), userWrites());
        JsonNode op = groupPatches().getFirst().path("Operations").get(0);
        assertEquals("remove", op.path("op").asString());
        assertEquals("members[value eq \"" + id + "\"]", op.path("path").asString());
    }

    @Test
    void addOnlyDoesNotReadTheUser() throws Exception {
        connector();
        String g1 = server.addGroup("g1");
        String id = createUser("jdoe");
        server.requests.clear();

        update("User", id, Modification.add("groups", g1));

        assertEquals(List.of(id), server.memberIds(g1));
        assertEquals(0, server.requests.stream().filter(r -> r.method().equals("GET")).count());
    }

    @Test
    void replaceComparesWithCurrentGroups() throws Exception {
        connector();
        String g1 = server.addGroup("g1");
        String g2 = server.addGroup("g2");
        String g3 = server.addGroup("g3");
        String id = createUser("jdoe");
        server.groups().get(g1).withArray("members").addObject().put("value", id);
        server.groups().get(g2).withArray("members").addObject().put("value", id);
        server.requests.clear();

        update("User", id, Modification.replace("groups", g2, member(g3)));

        assertEquals(List.of(), server.memberIds(g1));
        assertEquals(List.of(id), server.memberIds(g2));
        assertEquals(List.of(id), server.memberIds(g3));
        assertEquals(2, groupPatches().size(), "g2 is unchanged");
        assertTrue(server.requests.getFirst().uri().contains("attributes=groups"), server.requests.getFirst().uri());

        update("User", id, Modification.remove("groups"));
        assertEquals(List.of(), server.memberIds(g2));
        assertEquals(List.of(), server.memberIds(g3));
    }

    @Test
    void removeWithOrSelectorLeavesSeveralGroups() throws Exception {
        connector();
        String id = createUser("jdoe");
        String g1 = server.addGroup("g1", id);
        String g2 = server.addGroup("g2", id);
        String g3 = server.addGroup("g3", id);

        update("User", id, Modification.removeValues("groups", g1, g3, "not-a-member"));

        assertEquals(List.of(), server.memberIds(g1));
        assertEquals(List.of(id), server.memberIds(g2));
        assertEquals(List.of(), server.memberIds(g3));
        assertEquals(2, groupPatches().size());
    }

    @Test
    void putUpdateUsesCurrentGroupsAndOmitsThemFromTheUser() throws Exception {
        connector(ScimConnector.PROP_UPDATE_METHOD, "put");
        String g1 = server.addGroup("g1");
        String g2 = server.addGroup("g2");
        String id = createUser("jdoe", Attribute.of("groups", g1));

        server.requests.clear();
        update("User", id, Modification.replace("groups", g2), Modification.replace("displayName", "John"));

        assertEquals(List.of(), server.memberIds(g1));
        assertEquals(List.of(id), server.memberIds(g2));
        assertEquals("John", server.users().get(id).path("displayName").asString());
        assertEquals(1, server.requests.stream().filter(r -> r.method().equals("GET")).count());
        assertTrue(userWrites().stream().noneMatch(w -> w.contains("groups")), userWrites().toString());
    }

    @Test
    void readReturnsGroupsAsComplexValues() throws Exception {
        connector();
        String id = createUser("jdoe");
        String g1 = server.addGroup("g1", id);
        List<ConnectorObject> found = new ArrayList<>();
        connector.search(SearchRequest.read("User", Identifier.of(id)), found::add);
        ComplexValue group = (ComplexValue) found.getFirst().attribute("groups").orElseThrow().values().getFirst();
        assertEquals(g1, group.first("value").orElseThrow());
        assertEquals("g1", group.first("display").orElseThrow());
    }

    @Test
    void partialFailureReportsChangedAndUnchangedGroups() throws Exception {
        connector();
        String g1 = server.addGroup("g1");
        String id = createUser("jdoe");
        String missing = "y-missing";
        String g3 = "z-other";

        ConnectorException e = assertThrows(ConnectorException.class,
                () -> update("User", id, Modification.add("groups", g1, missing, g3)));

        assertEquals(ErrorCode.NOT_FOUND, e.getErrorCode());
        assertTrue(e.getMessage().contains("failed for group " + missing), e.getMessage());
        assertTrue(e.getMessage().contains("changed groups: [" + g1 + "]"), e.getMessage());
        assertTrue(e.getMessage().contains("unchanged groups: [" + g3 + "]"), e.getMessage());
        assertEquals(List.of(id), server.memberIds(g1));
    }

    @Test
    void rejectsUnsupportedMembershipModifications() throws Exception {
        connector();
        String id = createUser("jdoe");
        server.requests.clear();
        for (Modification m : List.of(Modification.add("groups.display", "x"),
                Modification.replace("groups[value eq \"1\"]", member("2")),
                Modification.remove("groups[display eq \"g1\"]"),
                Modification.add("groups", ComplexValue.of("display", "no value")))) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> update("User", id, m), m.toString());
            assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode(), m.toString());
        }
        assertEquals(List.of(), server.requests.stream().filter(r -> !r.method().equals("GET")).toList());
    }

    @Test
    void schemaKeepsGroupsReadOnly() throws Exception {
        connector();
        var groups = connector.schema().objectClass("User").orElseThrow().attribute("groups").orElseThrow();
        assertTrue(!groups.creatable() && !groups.updatable(), groups.toString());
    }
}
