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

package solutions.dirx.identity.connector.sdk.flat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.UpdateRequest;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.scim.FakeScimServer;
import solutions.dirx.identity.connector.sdk.scim.ScimConnector;
import solutions.dirx.identity.connector.sdk.test.ConnectorTestKit;

/**
 * Round trip flat → {@link FlatProjection} → {@link ScimConnector} → {@link FakeScimServer} → flat
 * for every row of the create/read table, with the schema the SCIM connector reports.
 */
class FlatScimRoundTripTest {

    private static final String ENTERPRISE = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";

    private static FakeScimServer server;
    private static ConnectorTestKit kit;
    private static FlatProjection p;
    private static int counter;

    @BeforeAll
    static void start() throws IOException, ConnectorException {
        server = new FakeScimServer();
        kit = ConnectorTestKit.open(new ScimConnector(), MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().url(server.baseUri().toString()).build())
                .build());
        p = FlatProjection.create(kit.schema(), MapConnectorConfiguration.of(Map.of()));
    }

    @AfterAll
    static void stop() {
        kit.close();
        server.close();
    }

    /**
     * Creates an object from flat attributes, finds it with a flat filter on {@code filterName} and
     * returns the flat names {@code readNames} read back.
     */
    private static List<Attribute> roundTrip(String type, String filterName, Object filterValue,
                                             List<String> readNames, Attribute... flat) throws ConnectorException {
        String name = type.toLowerCase(java.util.Locale.ROOT) + "-" + (++counter);
        List<Attribute> attributes = new ArrayList<>(List.of(flat));
        attributes.add(Attribute.of("User".equals(type) ? "userName" : "displayName", name));
        Identifier id = kit.create(new CreateRequest(type, Identifier.of(name), p.toStructured(type, attributes)))
                .identifier();
        SearchFilter filter = p.toStructured(type, new SearchFilter.Equals(filterName, filterValue));
        Set<String> toGet = p.toStructuredAttributesToGet(type, readNames);
        List<ConnectorObject> found = kit.searchAll(SearchRequest.of(type, filter).withAttributesToGet(toGet));
        assertEquals(List.of(id), found.stream().map(ConnectorObject::identifier).toList(), "filter " + filter);
        return p.toFlat(type, found.get(0).attributes(), readNames);
    }

    @Test
    void subAttributeOfSingleValuedComplex() throws ConnectorException {
        assertEquals(List.of(Attribute.of("name.givenName", "Barbara")), roundTrip("User", "name.givenName", "Barbara",
                List.of("name.givenName"), Attribute.of("name.givenName", "Barbara"), Attribute.of("name.familyName", "J")));
    }

    @Test
    void typedValue() throws ConnectorException {
        assertEquals(List.of(Attribute.of("emails@work", "w@example.com")), roundTrip("User", "emails@work",
                "w@example.com", List.of("emails@work"), Attribute.of("emails@work", "w@example.com"),
                Attribute.of("emails@home", "h@example.com")));
    }

    @Test
    void typedSubAttributes() throws ConnectorException {
        assertEquals(List.of(Attribute.of("addresses@work.locality", "Munich"),
                        Attribute.of("addresses@work.region", "Bavaria")),
                roundTrip("User", "addresses@work.locality", "Munich",
                        List.of("addresses@work.locality", "addresses@work.region"),
                        Attribute.of("addresses@work.locality", "Munich"), Attribute.of("addresses@work.region", "Bavaria")));
    }

    @Test
    void subAttributeOfMultiValuedComplex() throws ConnectorException {
        assertEquals(List.of(Attribute.of("members.value", "m1", "m2")), roundTrip("Group", "members.value", "m2",
                List.of("members.value"), Attribute.of("members.value", "m1", "m2")));
    }

    @Test
    void jsonObjectStrings() throws ConnectorException {
        List<Attribute> read = roundTrip("User", "emails@work", "j@example.com", List.of("emails"),
                Attribute.of("emails", "{\"type\":\"work\",\"value\":\"j@example.com\",\"primary\":true}"));
        assertEquals(p.toStructured("User", List.of(Attribute.of("emails",
                        "{\"value\":\"j@example.com\",\"type\":\"work\",\"primary\":true}"))),
                p.toStructured("User", read));
    }

    @Test
    void qualifiedNames() throws ConnectorException {
        assertEquals(List.of(Attribute.of(ENTERPRISE + "::department", "Sales"),
                        Attribute.of(ENTERPRISE + ".costCenter", "C1")),
                roundTrip("User", ENTERPRISE + ".department", "Sales",
                        List.of(ENTERPRISE + "::department", ENTERPRISE + ".costCenter"),
                        Attribute.of(ENTERPRISE + ".department", "Sales"), Attribute.of(ENTERPRISE + "::costCenter", "C1")),
                "requested names come back as given");
        List<Attribute> read = roundTrip("User", ENTERPRISE + ":department", "Marketing", List.of(),
                Attribute.of(ENTERPRISE + ".department", "Marketing"));
        assertEquals(List.of(Attribute.of(ENTERPRISE + ":department", "Marketing")),
                read.stream().filter(a -> a.name().startsWith(ENTERPRISE)).toList(), "default names are canonical");
    }

    @Test
    void valuesConvertedByTheConnector() throws ConnectorException {
        assertEquals(List.of(Attribute.of("active", "true")),
                roundTrip("User", "active", "true", List.of("active"), Attribute.of("active", "true")));
    }

    @Test
    void hints() throws ConnectorException {
        assertEquals(List.of(Attribute.of(ENTERPRISE + ":employeeNumber", "007")),
                roundTrip("User", ENTERPRISE + ":employeeNumber{s}", "007", List.of(ENTERPRISE + ":employeeNumber"),
                        Attribute.of(ENTERPRISE + ":employeeNumber{s}", "007")));
    }

    /** Host flow of {@link FlatMembership}: {@code memberOf} at the user becomes updates of the groups. */
    @Test
    void membershipAtTheUser() throws ConnectorException {
        var config = MapConnectorConfiguration.builder()
                .property(FlatMembership.MEMBERSHIPS, "memberOf=Group/members.value")
                .property(FlatProjection.ATTRIBUTE_ALIASES, "memberOf=groups.value").build();
        FlatMembership memberships = FlatMembership.create(config);
        FlatProjection aliased = FlatProjection.create(kit.schema(), config);
        String g1 = server.addGroup("member-g1");
        String g2 = server.addGroup("member-g2");
        String g3 = server.addGroup("member-g3");
        List<Attribute> created = List.of(Attribute.of("userName", "member-user"), Attribute.of("memberOf", g1, g2));

        Identifier id = kit.create(new CreateRequest("User", Identifier.of("member-user"), aliased.toStructured("User",
                created.stream().filter(a -> !memberships.isMembership(a.name())).toList()))).identifier();
        groupUpdates(aliased, memberships.forCreate(id, created));
        assertEquals(Set.of(g1, g2), memberOf(aliased));

        groupUpdates(aliased, memberships.forUpdate(id, List.of(FlatModification.add("memberOf", g3),
                FlatModification.delete("memberOf", g1)), List.of()));
        assertEquals(List.of(), server.memberIds(g1));
        assertEquals(Set.of(g2, g3), memberOf(aliased));

        List<FlatModification> replace = List.of(FlatModification.replace("memberOf", g1, g3));
        assertEquals(Set.of("memberOf"), memberships.requiredAttributes(replace));
        groupUpdates(aliased, memberships.forUpdate(id, replace,
                List.of(Attribute.of("memberOf", memberOf(aliased).toArray()))));
        assertEquals(Set.of(g1, g3), memberOf(aliased));
        assertEquals(List.of(), server.memberIds(g2));
    }

    private static void groupUpdates(FlatProjection p, List<FlatMembership.GroupUpdate> updates)
            throws ConnectorException {
        for (FlatMembership.GroupUpdate u : updates) {
            kit.update(new UpdateRequest(u.objectType(), u.group(),
                    p.toStructuredModifications(u.objectType(), u.modifications(), null)));
        }
    }

    private static Set<Object> memberOf(FlatProjection p) throws ConnectorException {
        List<ConnectorObject> found = kit.searchAll(SearchRequest.of("User",
                        new SearchFilter.Equals("userName", "member-user"))
                .withAttributesToGet(p.toStructuredAttributesToGet("User", List.of("memberOf"))));
        return Set.copyOf(p.toFlat("User", found.get(0).attributes(), List.of("memberOf")).stream()
                .flatMap(a -> a.values().stream()).toList());
    }
}