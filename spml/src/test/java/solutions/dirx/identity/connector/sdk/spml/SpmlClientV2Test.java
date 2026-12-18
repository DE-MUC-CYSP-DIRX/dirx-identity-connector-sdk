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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static solutions.dirx.identity.connector.sdk.spml.FakeSpmlServer.DSML;
import static solutions.dirx.identity.connector.sdk.spml.FakeSpmlServer.SEARCH;
import static solutions.dirx.identity.connector.sdk.spml.FakeSpmlServer.V2;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.RetryableConnectorException;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.IdentifierType;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.soap.Xml;

class SpmlClientV2Test {

    private static final String NS = "xmlns:spml=\"" + V2 + "\" xmlns:dsml=\"" + DSML + "\"";
    private static final String SNS = "xmlns:search=\"" + SEARCH + "\" " + NS;

    private FakeSpmlServer server;
    private SpmlClient client;

    @BeforeEach
    void start() throws Exception {
        server = new FakeSpmlServer();
        client = server.client(SpmlVersion.V2, "t1", null);
    }

    @AfterEach
    void stop() {
        client.close();
        server.close();
    }

    @Test
    void addSendsPsoIdContainerAndData() throws Exception {
        server.reply("<spml:addResponse " + NS + " status=\"success\"><spml:pso><spml:psoID ID=\"uid=jdoe\""
                + " targetID=\"t1\"/></spml:pso></spml:addResponse>");
        Identifier id = client.add(new Identifier("jdoe", IdentifierType.DN), "ou=people",
                List.of(Attribute.of("cn", "John")));
        assertEquals(new Identifier("uid=jdoe", IdentifierType.DN), id);
        Element add = server.lastPayload();
        assertTrue(Xml.is(add, V2, "addRequest"));
        assertEquals("synchronous", add.getAttribute("executionMode"));
        assertEquals("identifier", add.getAttribute("returnData"));
        assertEquals("t1", add.getAttribute("targetID"));
        Element psoId = Xml.child(add, V2, "psoID").orElseThrow();
        assertEquals("jdoe", psoId.getAttribute("ID"));
        assertEquals("t1", psoId.getAttribute("targetID"));
        assertEquals("ou=people", Xml.child(add, V2, "containerID").orElseThrow().getAttribute("ID"));
        Element attr = Xml.child(Xml.child(add, V2, "data").orElseThrow(), DSML, "attr").orElseThrow();
        assertEquals("cn", attr.getAttribute("name"));
    }

    @Test
    void addWithoutReturnedIdentifierKeepsTheGivenOne() throws Exception {
        server.reply("<spml:addResponse " + NS + " status=\"success\"/>");
        assertEquals(Identifier.of("jdoe"), client.add(Identifier.of("jdoe"), null, List.of()));
    }

    @Test
    void modifyWrapsDsmlModifications() throws Exception {
        server.reply("<spml:modifyResponse " + NS + " status=\"success\"/>");
        client.modify(Identifier.of("jdoe"), List.of(SpmlModification.replace("mail", "j@x"),
                SpmlModification.delete("phone", "1")));
        Element modify = server.lastPayload();
        assertEquals("identifier", modify.getAttribute("returnData"));
        assertEquals("jdoe", Xml.child(modify, V2, "psoID").orElseThrow().getAttribute("ID"));
        List<Element> mods = Xml.children(modify, V2, "modification");
        assertEquals(List.of("replace", "delete"), mods.stream().map(m -> m.getAttribute("modificationMode")).toList());
        Element dsml = Xml.child(mods.getFirst(), DSML, "modification").orElseThrow();
        assertEquals("mail", dsml.getAttribute("name"));
        assertEquals("replace", dsml.getAttribute("operation"));
        assertEquals("j@x", Xml.text(Xml.child(dsml, DSML, "value").orElseThrow()));
    }

    @Test
    void deleteAndLookup() throws Exception {
        server.reply("<spml:deleteResponse " + NS + " status=\"success\"/>",
                "<spml:lookupResponse " + NS + " status=\"success\"><spml:pso><spml:psoID ID=\"jdoe\"/><spml:data>"
                        + "<dsml:attr name=\"cn\"><dsml:value>J</dsml:value></dsml:attr>"
                        + "<dsml:attr name=\"mail\"><dsml:value>j@x</dsml:value></dsml:attr>"
                        + "</spml:data></spml:pso></spml:lookupResponse>");
        client.delete(Identifier.of("jdoe"));
        assertTrue(Xml.is(server.lastPayload(), V2, "deleteRequest"));
        ConnectorObject o = client.lookup(Identifier.of("jdoe"), Set.of("mail")).orElseThrow();
        assertEquals("jdoe", o.identifier().value());
        assertTrue(o.attribute("cn").isEmpty());
        Element lookup = server.lastPayload();
        assertTrue(Xml.is(lookup, V2, "lookupRequest"));
        assertEquals("everything", lookup.getAttribute("returnData"));
    }

    @Test
    void lookupOfUnknownPsoIsEmpty() throws Exception {
        server.reply("<spml:lookupResponse " + NS + " status=\"failure\" error=\"noSuchIdentifier\"/>");
        assertTrue(client.lookup(Identifier.of("x"), Set.of()).isEmpty());
    }

    @Test
    void failureIsMappedWithErrorMessage() {
        server.reply("<spml:addResponse " + NS + " status=\"failure\" error=\"alreadyExists\">"
                + "<spml:errorMessage>jdoe exists</spml:errorMessage></spml:addResponse>");
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> client.add(Identifier.of("jdoe"), null, List.of()));
        assertEquals(ErrorCode.ALREADY_EXISTS, e.getErrorCode());
        assertTrue(e.getMessage().contains("jdoe exists"), e.getMessage());
    }

    @Test
    void temporaryFailureIsRetryable() {
        server.reply("<spml:deleteResponse " + NS + " status=\"failure\" error=\"customError\" customError=\"FAILED.TEMPORARY\"/>");
        ConnectorException e = assertThrows(ConnectorException.class, () -> client.delete(Identifier.of("x")));
        assertInstanceOf(RetryableConnectorException.class, e);
        assertEquals(ErrorCode.OTHER, e.getErrorCode());
    }

    @Test
    void pendingIsUnsupported() {
        server.reply("<spml:deleteResponse " + NS + " status=\"pending\"/>");
        assertEquals(ErrorCode.UNSUPPORTED_OPERATION,
                assertThrows(ConnectorException.class, () -> client.delete(Identifier.of("x"))).getErrorCode());
    }

    @Test
    void unexpectedResponseIsOther() {
        server.reply("<spml:addResponse " + NS + " status=\"success\"/>");
        assertEquals(ErrorCode.OTHER,
                assertThrows(ConnectorException.class, () -> client.delete(Identifier.of("x"))).getErrorCode());
    }

    @Test
    void searchUsesSearchCapabilityAndIterator() throws Exception {
        server.reply("<search:searchResponse " + SNS + " status=\"success\">" + pso("a") + pso("b")
                        + "<search:iterator ID=\"it1\"/></search:searchResponse>",
                "<search:iterateResponse " + SNS + " status=\"success\">" + pso("c") + "</search:iterateResponse>",
                "<search:closeIteratorResponse " + SNS + " status=\"success\"/>");
        SpmlPage first = client.search(Identifier.of("ou=x"), SearchScope.ONE_LEVEL,
                new SearchFilter.Equals("cn", "a"), Set.of(), 2);
        assertEquals("it1", first.iteratorId());
        assertEquals(2, first.objects().size());
        Element search = server.lastPayload();
        assertTrue(Xml.is(search, SEARCH, "searchRequest"));
        assertEquals("2", search.getAttribute("maxSelect"));
        assertEquals("everything", search.getAttribute("returnData"));
        assertEquals("synchronous", search.getAttribute("executionMode"));
        Element query = Xml.child(search, SEARCH, "query").orElseThrow();
        assertEquals("oneLevel", query.getAttribute("scope"));
        assertEquals("t1", query.getAttribute("targetID"));
        List<Element> parts = Xml.children(query);
        Element filter = parts.get(0);
        assertTrue(Xml.is(filter, DSML, "filter"));
        assertTrue(Xml.is(Xml.children(filter).getFirst(), DSML, "equalityMatch"));
        assertTrue(Xml.is(parts.get(1), SEARCH, "basePsoID"));
        assertEquals("ou=x", parts.get(1).getAttribute("ID"));
        assertEquals("t1", parts.get(1).getAttribute("targetID"));

        SpmlPage second = client.iterate("it1");
        assertFalse(second.hasMore());
        assertEquals("c", second.objects().getFirst().identifier().value());
        Element iterate = server.lastPayload();
        assertTrue(Xml.is(iterate, SEARCH, "iterateRequest"));
        assertEquals("it1", Xml.child(iterate, SEARCH, "iterator").orElseThrow().getAttribute("ID"));

        client.closeIterator("it1");
        assertTrue(Xml.is(server.lastPayload(), SEARCH, "closeIteratorRequest"));
    }

    @Test
    void searchWithoutBaseHasNoScope() throws Exception {
        server.reply("<search:searchResponse " + SNS + " status=\"success\"/>");
        client.search(null, SearchScope.SUBTREE, null, Set.of(), 0);
        Element search = server.lastPayload();
        assertFalse(search.hasAttribute("maxSelect"));
        Element query = Xml.child(search, SEARCH, "query").orElseThrow();
        assertFalse(query.hasAttribute("scope"));
        assertTrue(Xml.children(query).isEmpty());
    }

    @Test
    void unknownIteratorIsMapped() {
        server.reply("<search:iterateResponse " + SNS + " status=\"failure\" error=\"invalidIdentifier\"/>");
        assertEquals(ErrorCode.INVALID_REQUEST,
                assertThrows(ConnectorException.class, () -> client.iterate("gone")).getErrorCode());
    }

    @Test
    void typedValuesAreWrittenAndBinaryValuesRead() throws Exception {
        byte[] photo = {1, 2, 3, (byte) 0xff};
        server.reply("<spml:addResponse " + NS + " status=\"success\"/>",
                "<spml:lookupResponse " + NS + " status=\"success\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">"
                        + "<spml:pso><spml:psoID ID=\"x\"/><spml:data><dsml:attr name=\"photo\">"
                        + "<dsml:value xsi:type=\"xsd:base64Binary\">AQID/w==</dsml:value></dsml:attr>"
                        + "<dsml:attr name=\"cert\"><dsml:value type=\"base64Binary\">AQID/w==</dsml:value></dsml:attr>"
                        + "</spml:data></spml:pso></spml:lookupResponse>");
        client.add(Identifier.of("x"), null, List.of(Attribute.of("photo", (Object) photo),
                Attribute.of("active", true), Attribute.of("count", 42), Attribute.of("amount", new BigDecimal("1.50")),
                Attribute.of("since", Instant.parse("2026-01-02T03:04:05Z")), Attribute.of("pw", SecretValue.of("s"))));
        List<Element> attrs = Xml.children(Xml.child(server.lastPayload(), V2, "data").orElseThrow());
        Element binary = Xml.child(attrs.get(0), DSML, "value").orElseThrow();
        assertEquals("xsd:base64Binary", binary.getAttributeNS(Xml.XSI_NAMESPACE, "type"));
        assertEquals("AQID/w==", Xml.text(binary));
        assertEquals(List.of("true", "42", "1.50", "2026-01-02T03:04:05Z", "s"),
                attrs.subList(1, 6).stream().map(Xml::text).toList());

        ConnectorObject found = client.lookup(Identifier.of("x"), Set.of()).orElseThrow();
        assertArrayEquals(photo, (byte[]) found.attribute("photo").orElseThrow().values().getFirst());
        assertArrayEquals(photo, (byte[]) found.attribute("cert").orElseThrow().values().getFirst());
    }

    @Test
    void invalidBase64IsReportedWithAttributeContext() {
        server.reply("<spml:lookupResponse " + NS + " status=\"success\" xmlns:xsi=\""
                + Xml.XSI_NAMESPACE + "\"><spml:pso><spml:psoID ID=\"x\"/><spml:data>"
                + "<dsml:attr name=\"photo\"><dsml:value xsi:type=\"xsd:base64Binary\">AQ*D</dsml:value></dsml:attr>"
                + "</spml:data></spml:pso></spml:lookupResponse>");
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> client.lookup(Identifier.of("x"), Set.of()));
        assertEquals(ErrorCode.OTHER, e.getErrorCode());
        assertTrue(e.getMessage().contains("photo"), e.getMessage());
    }

    @Test
    void complexValuesAreSchemaViolations() {
        ConnectorException e = assertThrows(ConnectorException.class, () -> client.add(Identifier.of("x"), null,
                List.of(Attribute.of("name", ComplexValue.of("given", "J")))));
        assertEquals(ErrorCode.SCHEMA_VIOLATION, e.getErrorCode());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void filterTranslatorComposesMissingOperators() throws Exception {
        DsmlFilterTranslator t = new DsmlFilterTranslator(Xml.newDocument(), DSML);
        assertEquals(ErrorCode.UNSUPPORTED_OPERATION,
                assertThrows(ConnectorException.class, () -> t.translate(new SearchFilter.NotEquals("cn", "a")))
                        .getErrorCode());
        assertEquals(ErrorCode.UNSUPPORTED_OPERATION,
                assertThrows(ConnectorException.class, () -> t.translate(new SearchFilter.GreaterThan("n", 5)))
                        .getErrorCode());
        assertEquals(ErrorCode.UNSUPPORTED_OPERATION,
                assertThrows(ConnectorException.class, () -> t.translate(new SearchFilter.LessThan("n", 5)))
                        .getErrorCode());
        Element approx = t.translate(new SearchFilter.Approx("cn", "jon"));
        assertEquals("approxMatch", Xml.localName(approx));
        Element or = t.translate(new SearchFilter.Or(List.of(new SearchFilter.Present("mail"),
                new SearchFilter.LessOrEqual("n", 3))));
        assertEquals(List.of("present", "lessOrEqual"), Xml.children(or).stream().map(Xml::localName).toList());
        Element since = t.translate(new SearchFilter.Equals("since", Instant.parse("2026-01-02T03:04:05Z")));
        assertEquals("2026-01-02T03:04:05Z", Xml.text(Xml.child(since, DSML, "value").orElseThrow()));
    }

    @Test
    void requestNamespacesSurviveSerialization() throws Exception {
        server.reply("<spml:modifyResponse " + NS + " status=\"success\"/>");
        client.modify(Identifier.of("x"), List.of(SpmlModification.add("photo", (Object) "a".getBytes(StandardCharsets.UTF_8))));
        String body = server.requests().getFirst().body();
        assertTrue(body.contains("xmlns:dsml=\"" + DSML + "\""), body);
        assertTrue(body.contains("xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\""), body);
    }

    private static String pso(String id) {
        return "<spml:pso><spml:psoID ID=\"" + id + "\"/><spml:data><dsml:attr name=\"cn\"><dsml:value>" + id
                + "</dsml:value></dsml:attr></spml:data></spml:pso>";
    }
}
