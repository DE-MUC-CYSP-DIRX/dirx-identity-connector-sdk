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

package solutions.dirx.identity.connector.sdk.spml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static solutions.dirx.identity.connector.sdk.spml.FakeSpmlServer.DSML;
import static solutions.dirx.identity.connector.sdk.spml.FakeSpmlServer.DSML;
import static solutions.dirx.identity.connector.sdk.spml.FakeSpmlServer.SEARCH;
import static solutions.dirx.identity.connector.sdk.spml.FakeSpmlServer.V1;
import static solutions.dirx.identity.connector.sdk.spml.FakeSpmlServer.V2;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.SearchResult;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.OperationOptions;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.soap.Xml;
import solutions.dirx.identity.connector.sdk.test.ConnectorTestKit;
import solutions.dirx.identity.connector.sdk.test.TestConnectorContext;

class SpmlConnectorTest {

    private static final String NS2 = "xmlns:spml=\"" + V2 + "\" xmlns:dsml=\"" + DSML + "\"";
    private static final String SNS = "xmlns:search=\"" + SEARCH + "\" " + NS2;
    private static final String NS1 = "xmlns:spml=\"" + V1 + "\" xmlns:dsml=\"" + DSML + "\"";
    private static final String CLASSES = "user=inetOrgPerson|group=groupOfNames";

    private FakeSpmlServer server;
    private ConnectorTestKit kit;

    @BeforeEach
    void start() throws Exception {
        server = new FakeSpmlServer();
    }

    @AfterEach
    void stop() {
        if (kit != null) {
            kit.close();
        }
        server.close();
    }

    private ConnectorTestKit open(String... properties) throws ConnectorException {
        kit = ConnectorTestKit.open(new SpmlConnector(), server.config(properties));
        return kit;
    }

    @Test
    void createAddsObjectClassAndContainer() throws Exception {
        server.reply("<spml:addResponse " + NS2 + " status=\"success\"><spml:pso><spml:psoID ID=\"uid=jdoe,ou=p\"/>"
                + "</spml:pso></spml:addResponse>");
        open(SpmlConnector.PROP_OBJECT_CLASSES, CLASSES, SpmlConnector.PROP_CONTAINER_IDS, "user=ou=p",
                SpmlConnector.PROP_TARGET_ID, "t1");
        Identifier id = kit.create("user", Identifier.of("jdoe"), Attribute.of("cn", "J")).identifier();
        assertEquals("uid=jdoe,ou=p", id.value());
        Element add = server.lastPayload();
        assertEquals("ou=p", Xml.child(add, V2, "containerID").orElseThrow().getAttribute("ID"));
        assertEquals(Map.of("cn", List.of("J"), "objectclass", List.of("inetOrgPerson")), attrs(add));
    }

    @Test
    void createKeepsGivenObjectClasses() throws Exception {
        server.reply("<spml:addResponse " + NS2 + " status=\"success\"/>");
        open(SpmlConnector.PROP_OBJECT_CLASSES, CLASSES);
        kit.create("user", Identifier.of("a"), Attribute.of("objectClass", "top"));
        kit.create("user", Identifier.of("b"), Attribute.of("objectClass", "top", "INETORGPERSON"));
        assertEquals(List.of("top", "inetOrgPerson"), attrs(server.payload(0)).get("objectClass"));
        assertEquals(List.of("top", "INETORGPERSON"), attrs(server.payload(1)).get("objectClass"));
    }

    @Test
    void unmappedObjectTypeIsUnsupported() throws Exception {
        open(SpmlConnector.PROP_OBJECT_CLASSES, CLASSES);
        assertEquals(ErrorCode.UNSUPPORTED_OPERATION, assertThrows(ConnectorException.class,
                () -> kit.delete("role", Identifier.of("x"))).getErrorCode());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void searchRestrictsToClassAndTypesResults() throws Exception {
        server.reply("<search:searchResponse " + SNS + " status=\"success\">"
                + pso("a", "inetOrgPerson") + pso("g", "groupOfNames") + "</search:searchResponse>");
        open(SpmlConnector.PROP_OBJECT_CLASSES, CLASSES);
        List<ConnectorObject> found = kit.searchAll(SearchRequest.of("user", new SearchFilter.Equals("cn", "a"))
                .withAttributesToGet(Set.of("cn")));
        assertEquals(List.of("user", "group"), found.stream().map(ConnectorObject::objectType).toList());
        assertEquals(List.of("cn"), found.getFirst().attributes().stream().map(Attribute::name).toList());
        Element filter = Xml.child(Xml.child(server.lastPayload(), SEARCH, "query").orElseThrow(), DSML, "filter")
                .orElseThrow();
        Element and = Xml.children(filter).getFirst();
        assertEquals("and", Xml.localName(and));
        Element byClass = Xml.children(and).getFirst();
        assertEquals("objectclass", byClass.getAttribute("name"));
        assertEquals("inetOrgPerson", Xml.text(Xml.children(byClass).getFirst()));
    }

    @Test
    void pagedSearchHandlesRepeatedIteratorIds() throws Exception {
        server.reply("<search:searchResponse " + SNS + " status=\"success\">" + pso("a", "x") + pso("b", "x")
                        + "<search:iterator ID=\"it:1\"/></search:searchResponse>",
                "<search:iterateResponse " + SNS + " status=\"success\">" + pso("c", "x")
                        + "<search:iterator ID=\"it:1\"/></search:iterateResponse>",
                "<search:iterateResponse " + SNS + " status=\"success\">" + pso("d", "x") + "</search:iterateResponse>");
        open();
        List<ConnectorObject> all = kit.searchAll(SearchRequest.of("user", null).withPage(2, null));
        assertEquals(List.of("a", "b", "c", "d"), all.stream().map(o -> o.identifier().value()).toList());
        assertEquals("2", server.payload(0).getAttribute("maxSelect"));
        assertTrue(Xml.is(server.payload(1), SEARCH, "iterateRequest"));
        assertEquals("it:1", Xml.child(server.payload(1), SEARCH, "iterator").orElseThrow().getAttribute("ID"));
        assertEquals("it:1", Xml.child(server.payload(2), SEARCH, "iterator").orElseThrow().getAttribute("ID"));
        assertEquals(3, server.requests().size());
    }

    @Test
    void firstPageReturnsCookie() throws Exception {
        server.reply("<search:searchResponse " + SNS + " status=\"success\">" + pso("a", "x")
                + "<search:iterator ID=\"it1\"/></search:searchResponse>");
        open();
        SearchResult result = ((SpmlConnector) kit.connector()).search(SearchRequest.of("user", null).withPage(1, null),
                o -> true);
        assertTrue(result.hasMorePages());
        assertEquals("1:it1", result.nextPageCookie());
    }

    @Test
    void unpagedSearchFollowsIterator() throws Exception {
        server.reply("<search:searchResponse " + SNS + " status=\"success\">" + pso("a", "x")
                        + "<search:iterator ID=\"it1\"/></search:searchResponse>",
                "<search:iterateResponse " + SNS + " status=\"success\">" + pso("b", "x")
                        + "<search:iterator ID=\"it1\"/></search:iterateResponse>",
                "<search:iterateResponse " + SNS + " status=\"success\">" + pso("c", "x") + "</search:iterateResponse>");
        open(SpmlConnector.PROP_PAGE_SIZE, "1");
        assertEquals(3, kit.search("user", null).size());
        assertEquals("1", server.payload(0).getAttribute("maxSelect"));
        assertEquals(3, server.requests().size());
    }

    @Test
    void stoppedSearchClosesIterator() throws Exception {
        server.reply("<search:searchResponse " + SNS + " status=\"success\">" + pso("a", "x") + pso("b", "x")
                        + "<search:iterator ID=\"it1\"/></search:searchResponse>",
                "<search:closeIteratorResponse " + SNS + " status=\"success\"/>");
        open();
        List<ConnectorObject> hits = new ArrayList<>();
        SearchResult result = ((SpmlConnector) kit.connector()).search(SearchRequest.of("user", null), o -> {
            hits.add(o);
            return false;
        });
        assertFalse(result.hasMorePages());
        assertEquals(1, hits.size());
        assertTrue(Xml.is(server.lastPayload(), SEARCH, "closeIteratorRequest"));
    }

    @Test
    void failedIterationClosesIterator() throws Exception {
        server.reply("<search:searchResponse " + SNS + " status=\"success\">" + pso("a", "x")
                        + "<search:iterator ID=\"it1\"/></search:searchResponse>",
                "<search:iterateResponse " + SNS + " status=\"failure\" error=\"customError\"/>",
                "<search:closeIteratorResponse " + SNS + " status=\"success\"/>");
        open(SpmlConnector.PROP_PAGE_SIZE, "1");
        assertThrows(ConnectorException.class, () -> kit.search("user", null));
        assertTrue(Xml.is(server.lastPayload(), SEARCH, "closeIteratorRequest"));
        assertEquals("it1", Xml.child(server.lastPayload(), SEARCH, "iterator").orElseThrow().getAttribute("ID"));
    }

    @Test
    void failedPagedContinuationClosesIterator() throws Exception {
        server.reply("<search:searchResponse " + SNS + " status=\"success\">"
                        + "<search:iterator ID=\"it:1\"/></search:searchResponse>",
                "<search:iterateResponse " + SNS + " status=\"failure\" error=\"customError\"/>",
                "<search:closeIteratorResponse " + SNS + " status=\"success\"/>");
        open();
        SpmlConnector connector = (SpmlConnector) kit.connector();
        SearchRequest request = SearchRequest.of("user", null).withPage(1, null);
        SearchResult first = connector.search(request, o -> true);
        assertThrows(ConnectorException.class,
                () -> connector.search(request.withPage(1, first.nextPageCookie()), o -> true));
        assertTrue(Xml.is(server.lastPayload(), SEARCH, "closeIteratorRequest"));
        assertEquals("it:1", Xml.child(server.lastPayload(), SEARCH, "iterator").orElseThrow().getAttribute("ID"));
    }

    @Test
    void malformedPageCookieIsRejected() throws Exception {
        open();
        ConnectorException error = assertThrows(ConnectorException.class, () -> ((SpmlConnector) kit.connector())
                .search(SearchRequest.of("user", null).withPage(1, "bad-cookie"), o -> true));
        assertEquals(ErrorCode.INVALID_REQUEST, error.getErrorCode());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void requestedTypeWinsWhenObjectHasSeveralMappedClasses() throws Exception {
        server.reply("<search:searchResponse " + SNS + " status=\"success\">"
                + pso("a", "person</dsml:value><dsml:value>inetOrgPerson") + "</search:searchResponse>");
        open(SpmlConnector.PROP_OBJECT_CLASSES, "account=person|user=inetOrgPerson");
        assertEquals("user", kit.search("user", null).getFirst().objectType());
    }

    @Test
    void objectScopeIsLookup() throws Exception {
        server.reply("<spml:lookupResponse " + NS2 + " status=\"success\">" + pso("a", "inetOrgPerson")
                + "</spml:lookupResponse>");
        open(SpmlConnector.PROP_OBJECT_CLASSES, CLASSES);
        assertEquals("user", kit.read("user", Identifier.of("a")).orElseThrow().objectType());
        assertTrue(Xml.is(server.lastPayload(), V2, "lookupRequest"));
        assertTrue(kit.read("group", Identifier.of("a")).isEmpty());
    }

    @Test
    void spml1SearchReturnsAllResultsAtOnce() throws Exception {
        String entry = "<spml:searchResultEntry><spml:identifier type=\"urn:oasis:names:tc:SPML:1:0#GenericString\">"
                + "<spml:id>%s</spml:id></spml:identifier></spml:searchResultEntry>";
        server.reply("<spml:searchResponse " + NS1 + " result=\"urn:oasis:names:tc:SPML:1:0#success\">"
                + entry.formatted("a") + entry.formatted("b") + entry.formatted("c") + "</spml:searchResponse>");
        open(SpmlConnector.PROP_VERSION, "1");
        SearchResult result = ((SpmlConnector) kit.connector()).search(
                new SearchRequest("user", Identifier.dn("o=x"), SearchScope.SUBTREE, null, Set.of(), 2, null,
                        OperationOptions.empty()), o -> true);
        assertFalse(result.hasMorePages());
        assertEquals(1, server.requests().size());
        assertTrue(Xml.is(server.lastPayload(), V1, "searchRequest"));
        assertFalse(server.lastPayload().hasAttribute("maxSelect"));
        assertEquals(3, kit.search("user", null).size());
    }

    @Test
    void updateMapsModifications() throws Exception {
        server.reply("<spml:modifyResponse " + NS2 + " status=\"success\"/>");
        open();
        kit.update("user", Identifier.of("a"), Modification.replace("mail", "a@x"), Modification.add("phone", "1"),
                Modification.removeValues("member", "x", "y"), Modification.remove("fax"));
        List<Element> mods = Xml.children(server.lastPayload(), V2, "modification").stream()
                .map(m -> Xml.child(m, DSML, "modification").orElseThrow()).toList();
        assertEquals(List.of("replace", "add", "delete", "delete"),
                mods.stream().map(m -> m.getAttribute("operation")).toList());
        assertEquals(List.of("x", "y"), Xml.children(mods.get(2)).stream().map(Xml::text).toList());
        assertTrue(Xml.children(mods.get(3)).isEmpty());
    }

    @Test
    void subAttributesAreSchemaViolations() throws Exception {
        open();
        assertEquals(ErrorCode.SCHEMA_VIOLATION, assertThrows(ConnectorException.class,
                () -> kit.update("user", Identifier.of("a"), Modification.replace("name.given", "J"))).getErrorCode());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void invalidConfigurationIsRejected() {
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class,
                () -> open(SpmlConnector.PROP_VERSION, "3")).getErrorCode());
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class,
                () -> open(SpmlConnector.PROP_VERSION, "1", SpmlConnector.PROP_CONTAINER_IDS, "user=x")).getErrorCode());
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class,
                () -> open(SpmlConnector.PROP_OBJECT_CLASSES, "user")).getErrorCode());
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class,
                () -> open(SpmlConnector.PROP_PAGE_SIZE, "0")).getErrorCode());
    }

    @Test
    void wireLogMasksPasswords() throws Exception {
        server.reply("<spml:addResponse " + NS2 + " status=\"success\"/>");
        open("soap.logBodies", "true");
        kit.create("user", Identifier.of("a"), Attribute.of("userPassword", SecretValue.of("Secret-1")),
                Attribute.of("password", "Secret-2"), Attribute.of("cn", "visible"));
        TestConnectorContext ctx = kit.context();
        assertTrue(ctx.logContains("visible"), ctx.logRecords().toString());
        assertFalse(ctx.logContains("Secret-1"));
        assertFalse(ctx.logContains("Secret-2"));
        assertTrue(server.requests().getFirst().body().contains("Secret-1"));
    }

    @Test
    void testOperationListsTargets() throws Exception {
        server.reply("<spml:listTargetsResponse " + NS2 + " status=\"success\"/>");
        open();
        kit.test();
        assertTrue(Xml.is(server.lastPayload(), V2, "listTargetsRequest"));
    }

    private static Map<String, List<String>> attrs(Element request) {
        Map<String, List<String>> result = new java.util.LinkedHashMap<>();
        for (Element attr : Xml.children(Xml.child(request, V2, "data").orElseThrow(), DSML, "attr")) {
            result.put(attr.getAttribute("name"), Xml.children(attr).stream().map(Xml::text).toList());
        }
        return result;
    }

    private static String pso(String id, String cls) {
        return "<spml:pso><spml:psoID ID=\"" + id + "\"/><spml:data><dsml:attr name=\"cn\"><dsml:value>" + id
                + "</dsml:value></dsml:attr><dsml:attr name=\"objectclass\"><dsml:value>" + cls
                + "</dsml:value></dsml:attr></spml:data></spml:pso>";
    }
}
