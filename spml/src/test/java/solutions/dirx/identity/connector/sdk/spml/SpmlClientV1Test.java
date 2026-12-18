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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static solutions.dirx.identity.connector.sdk.spml.FakeSpmlServer.DSML;
import static solutions.dirx.identity.connector.sdk.spml.FakeSpmlServer.V1;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.IdentifierType;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;
import solutions.dirx.identity.connector.sdk.soap.Xml;

class SpmlClientV1Test {

    private static final String NS = "xmlns:spml=\"" + V1 + "\" xmlns:dsml=\"" + DSML + "\"";
    private static final String SUCCESS = "result=\"urn:oasis:names:tc:SPML:1:0#success\"";

    private FakeSpmlServer server;
    private SpmlClient client;

    @BeforeEach
    void start() throws Exception {
        server = new FakeSpmlServer();
        client = server.client(SpmlVersion.V1, null, null);
    }

    @AfterEach
    void stop() {
        client.close();
        server.close();
    }

    @Test
    void addSendsIdentifierAndDsmlAttributes() throws Exception {
        server.reply("<spml:addResponse " + NS + " " + SUCCESS + "/>");
        Identifier id = client.add(Identifier.of("jdoe"), null,
                List.of(Attribute.of("cn", "John Doe"), Attribute.of("mail", "a@x", "b@x")));
        assertEquals("jdoe", id.value());
        Element add = server.lastPayload();
        assertTrue(Xml.is(add, V1, "addRequest"));
        assertFalse(add.getAttribute("requestID").isEmpty());
        assertFalse(add.hasAttribute("executionMode"));
        assertEquals("\"urn:spml\"", server.requests().getFirst().header("SOAPAction"));
        Element identifier = Xml.child(add, V1, "identifier").orElseThrow();
        assertEquals("urn:oasis:names:tc:SPML:1:0#GenericString", identifier.getAttribute("type"));
        assertEquals("jdoe", Xml.text(Xml.child(identifier, V1, "id").orElseThrow()));
        List<Element> attrs = Xml.children(Xml.child(add, V1, "attributes").orElseThrow(), V1, "attr");
        assertEquals(2, attrs.size());
        assertEquals("mail", attrs.get(1).getAttribute("name"));
        assertEquals(List.of("a@x", "b@x"), Xml.children(attrs.get(1), DSML, "value").stream().map(Xml::text).toList());
    }

    @Test
    void identifierTypeFollowsIdentifier() throws Exception {
        server.reply("<spml:deleteResponse " + NS + " " + SUCCESS + "/>");
        client.delete(Identifier.dn("cn=a,o=b"));
        client.delete(new Identifier("a@x", IdentifierType.EMAIL));
        client.delete(new Identifier("1234", IdentifierType.GUID));
        assertEquals(List.of("#DN", "#EMailAddress", "#GUID"), server.requests().stream()
                .map(r -> Xml.child(r.payload(), V1, "identifier").orElseThrow().getAttribute("type"))
                .map(t -> t.substring(t.indexOf('#'))).toList());
    }

    @Test
    void configuredIdentifierTypeWins() throws Exception {
        server.reply("<spml:deleteResponse " + NS + " " + SUCCESS + "/>");
        try (SpmlClient fragment = server.client(SpmlVersion.V1, null, "UserIDAndOrDomainName");
             SpmlClient uri = server.client(SpmlVersion.V1, null, "urn:x:type")) {
            fragment.delete(Identifier.dn("cn=a"));
            uri.delete(Identifier.dn("cn=a"));
        }
        assertEquals("urn:oasis:names:tc:SPML:1:0#UserIDAndOrDomainName",
                Xml.child(server.payload(0), V1, "identifier").orElseThrow().getAttribute("type"));
        assertEquals("urn:x:type", Xml.child(server.payload(1), V1, "identifier").orElseThrow().getAttribute("type"));
    }

    @Test
    void modifySendsDsmlModifications() throws Exception {
        server.reply("<spml:modifyResponse " + NS + " " + SUCCESS + "/>");
        client.modify(Identifier.of("jdoe"), List.of(SpmlModification.replace("mail", "j@x"),
                SpmlModification.add("phone", "1"), SpmlModification.delete("fax")));
        Element mods = Xml.child(server.lastPayload(), V1, "modifications").orElseThrow();
        List<Element> list = Xml.children(mods, V1, "modification");
        assertEquals(List.of("replace", "add", "delete"), list.stream().map(m -> m.getAttribute("operation")).toList());
        assertEquals("fax", list.get(2).getAttribute("name"));
        assertTrue(Xml.children(list.get(2)).isEmpty());
    }

    @Test
    void deleteSendsIdentifier() throws Exception {
        server.reply("<spml:deleteResponse " + NS + " " + SUCCESS + "/>");
        client.delete(Identifier.dn("cn=jdoe,o=x"));
        assertTrue(Xml.is(server.lastPayload(), V1, "deleteRequest"));
        Element identifier = Xml.child(server.lastPayload(), V1, "identifier").orElseThrow();
        assertEquals("urn:oasis:names:tc:SPML:1:0#DN", identifier.getAttribute("type"));
        assertEquals("cn=jdoe,o=x", Xml.text(Xml.child(identifier, V1, "id").orElseThrow()));
    }

    @Test
    void failureIsMappedWithErrorMessage() {
        server.reply("<spml:modifyResponse " + NS + " result=\"urn:oasis:names:tc:SPML:1:0#failure\""
                + " error=\"urn:oasis:names:tc:SPML:1:0#noSuchIdentifier\"><spml:errorMessage>user jdoe unknown"
                + "</spml:errorMessage></spml:modifyResponse>");
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> client.modify(Identifier.of("jdoe"), List.of(SpmlModification.delete("fax"))));
        assertEquals(ErrorCode.NOT_FOUND, e.getErrorCode());
        assertEquals("modifyRequest failed: noSuchIdentifier: user jdoe unknown", e.getMessage());
    }

    @Test
    void pendingIsUnsupported() {
        server.reply("<spml:deleteResponse " + NS + " result=\"urn:oasis:names:tc:SPML:1:0#pending\"/>");
        ConnectorException e = assertThrows(ConnectorException.class, () -> client.delete(Identifier.of("x")));
        assertEquals(ErrorCode.UNSUPPORTED_OPERATION, e.getErrorCode());
        assertTrue(e.getMessage().contains("asynchronous"));
    }

    @Test
    void searchTranslatesFilterAndReadsEntries() throws Exception {
        server.reply("<spml:searchResponse " + NS + " " + SUCCESS + ">"
                + entry("a", "<spml:attr name=\"cn\"><dsml:value>A</dsml:value></spml:attr>")
                + entry("b", "<spml:attr name=\"cn\"><dsml:value>B</dsml:value></spml:attr>")
                + "</spml:searchResponse>");
        SearchFilter filter = new SearchFilter.And(List.of(new SearchFilter.Equals("objectclass", "user"),
                new SearchFilter.Substring("cn", "J", List.of("o"), "e")));
        SpmlPage page = client.search(Identifier.dn("o=x"), SearchScope.SUBTREE, filter, Set.of("cn"), 2);
        assertEquals(List.of("a", "b"), page.objects().stream().map(o -> o.identifier().value()).toList());
        assertEquals("B", page.objects().get(1).firstString("cn").orElseThrow());
        assertNull(page.iteratorId());

        Element search = server.lastPayload();
        assertEquals("urn:oasis:names:tc:SPML:1:0#DN",
                Xml.child(search, V1, "searchBase").orElseThrow().getAttribute("type"));
        Element and = Xml.children(Xml.child(search, V1, "filter").orElseThrow()).getFirst();
        assertTrue(Xml.is(and, DSML, "and"));
        Element eq = Xml.children(and).get(0);
        assertTrue(Xml.is(eq, DSML, "equalityMatch"));
        assertEquals("objectclass", eq.getAttribute("name"));
        Element sub = Xml.children(and).get(1);
        assertEquals(List.of("initial", "any", "final"), Xml.children(sub).stream().map(Xml::localName).toList());
        Element attribute = Xml.children(Xml.child(search, V1, "attributes").orElseThrow()).getFirst();
        assertTrue(Xml.is(attribute, DSML, "attribute"));
        assertEquals("cn", attribute.getAttribute("name"));
        assertFalse(search.hasAttribute("maxSelect"));
    }

    @Test
    void lookupSearchesWithBaseAndProjects() throws Exception {
        server.reply("<spml:searchResponse " + NS + " " + SUCCESS + ">"
                + entry("jdoe", "<spml:attr name=\"cn\"><dsml:value>J</dsml:value></spml:attr>"
                + "<spml:attr name=\"mail\"><dsml:value>j@x</dsml:value></spml:attr>")
                + "</spml:searchResponse>");
        Optional<ConnectorObject> found = client.lookup(Identifier.of("jdoe"), Set.of("mail"));
        assertEquals("jdoe", found.orElseThrow().identifier().value());
        assertTrue(found.get().attribute("cn").isEmpty());
        assertEquals("j@x", found.get().firstString("mail").orElseThrow());
        assertTrue(Xml.child(server.lastPayload(), V1, "searchBase").isPresent());
    }

    @Test
    void lookupDoesNotMatchIdentifierWithDifferentCase() throws Exception {
        server.reply("<spml:searchResponse " + NS + " " + SUCCESS + ">" + entry("JDOE", "")
                + "</spml:searchResponse>");
        assertTrue(client.lookup(Identifier.of("jdoe"), Set.of()).isEmpty());
    }

    @Test
    void lookupOfUnknownIdentifierIsEmpty() throws Exception {
        server.reply("<spml:searchResponse " + NS + " result=\"urn:oasis:names:tc:SPML:1:0#failure\""
                + " error=\"urn:oasis:names:tc:SPML:1:0#noSuchIdentifier\"/>");
        assertTrue(client.lookup(Identifier.of("x"), Set.of()).isEmpty());
    }

    @Test
    void lookupDoesNotReturnSingleMismatchedSearchResult() throws Exception {
        server.reply("<spml:searchResponse " + NS + " " + SUCCESS + ">" + entry("other", "")
                + "</spml:searchResponse>");
        assertTrue(client.lookup(Identifier.of("x"), Set.of()).isEmpty());
    }

    @Test
    void testSendsSchemaRequest() throws Exception {
        server.reply("<spml:schemaResponse " + NS + " " + SUCCESS + "/>");
        client.test();
        assertTrue(Xml.is(server.lastPayload(), V1, "schemaRequest"));
    }

    @Test
    void requestIdsAreUnique() throws Exception {
        server.reply("<spml:schemaResponse " + NS + " " + SUCCESS + "/>");
        client.test();
        client.test();
        assertNotEquals(server.payload(0).getAttribute("requestID"), server.payload(1).getAttribute("requestID"));
    }

    @Test
    void containersAndIteratorsAreUnsupported() {
        assertEquals(ErrorCode.UNSUPPORTED_OPERATION, assertThrows(ConnectorException.class,
                () -> client.add(Identifier.of("x"), "c", List.of())).getErrorCode());
        assertEquals(ErrorCode.UNSUPPORTED_OPERATION, assertThrows(ConnectorException.class,
                () -> client.iterate("i")).getErrorCode());
    }

    private static String entry(String id, String attrs) {
        return "<spml:searchResultEntry><spml:identifier type=\"urn:oasis:names:tc:SPML:1:0#GenericString\">"
                + "<spml:id>" + id + "</spml:id></spml:identifier><spml:attributes>" + attrs
                + "</spml:attributes></spml:searchResultEntry>";
    }
}
