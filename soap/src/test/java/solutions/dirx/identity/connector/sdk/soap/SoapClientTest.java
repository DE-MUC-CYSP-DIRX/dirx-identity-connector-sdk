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

package solutions.dirx.identity.connector.sdk.soap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.rest.HttpAuthentication;
import solutions.dirx.identity.connector.sdk.rest.HttpErrorMapper;
import solutions.dirx.identity.connector.sdk.rest.RestClient;

class SoapClientTest {

    private static final String SOAP11 = "http://schemas.xmlsoap.org/soap/envelope/";
    private static final String SOAP12 = "http://www.w3.org/2003/05/soap-envelope";

    private Server server;

    @BeforeEach
    void start() throws IOException {
        server = new Server();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void soap11CallSendsActionHeaderAndReturnsFirstBodyChild() throws Exception {
        server.reply(200, envelope(SOAP11, "<r:pingResponse xmlns:r=\"urn:r\"><r:ok>yes</r:ok></r:pingResponse>"));
        try (SoapClient client = client(Map.of("soap.path", "/ws"))) {
            Element result = client.call("urn:a", payload("ping"));
            assertEquals("pingResponse", Xml.localName(result));
            assertEquals("yes", Xml.text(result));
        }
        Request r = server.requests.getFirst();
        assertEquals("/ws", r.path());
        assertEquals("text/xml; charset=utf-8", r.header("Content-Type"));
        assertEquals("\"urn:a\"", r.header("SOAPAction"));
        Element env = Xml.parse(r.body()).getDocumentElement();
        assertTrue(Xml.is(env, SOAP11, "Envelope"));
        Element body = Xml.child(env, SOAP11, "Body").orElseThrow();
        assertTrue(Xml.is(Xml.children(body).getFirst(), "urn:r", "ping"));
    }

    @Test
    void soap11EmptyActionIsQuoted() throws Exception {
        server.reply(200, envelope(SOAP11, "<x/>"));
        try (SoapClient client = client(Map.of())) {
            client.call("", payload("ping"));
        }
        assertEquals("\"\"", server.requests.getFirst().header("SOAPAction"));
    }

    @Test
    void soap12CallUsesActionParameter() throws Exception {
        server.reply(200, envelope(SOAP12, "<x/>"));
        try (SoapClient client = client(Map.of("soap.version", "1.2"))) {
            client.call("urn:a", payload("ping"));
        }
        Request r = server.requests.getFirst();
        assertEquals("application/soap+xml; charset=utf-8; action=\"urn:a\"", r.header("Content-Type"));
        assertNull(r.header("SOAPAction"));
        assertTrue(Xml.is(Xml.parse(r.body()).getDocumentElement(), SOAP12, "Envelope"));
    }

    @Test
    void soap11ClientFaultIsInvalidRequest() throws Exception {
        server.reply(500, envelope(SOAP11, "<soap:Fault><faultcode>soap:Client</faultcode>"
                + "<faultstring>bad input</faultstring><detail><d>x</d></detail></soap:Fault>"));
        try (SoapClient client = client(Map.of())) {
            SoapFaultException e = assertThrows(SoapFaultException.class,
                    () -> client.call("urn:a", payload("secretPayload")));
            assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
            assertEquals("soap:Client", e.faultCode());
            assertEquals("bad input", e.reason());
            assertEquals("detail", Xml.localName(e.detail()));
            assertTrue(e.getMessage().contains("soap:Client") && e.getMessage().contains("bad input"));
            assertFalse(e.getMessage().contains("secretPayload"));
        }
    }

    @Test
    void soap11ServerFaultIsOther() throws Exception {
        server.reply(500, envelope(SOAP11, "<soap:Fault><faultcode>soap:Server</faultcode>"
                + "<faultstring>boom</faultstring></soap:Fault>"));
        try (SoapClient client = client(Map.of())) {
            SoapFaultException e = assertThrows(SoapFaultException.class, () -> client.call("a", payload("p")));
            assertEquals(ErrorCode.OTHER, e.getErrorCode());
        }
    }

    @Test
    void soapFaultIsParsedForHttpStatusOutsidePreviouslyAcceptedStatuses() throws Exception {
        server.reply(403, envelope(SOAP11, "<soap:Fault><faultcode>soap:Client</faultcode>"
                + "<faultstring>missing object</faultstring></soap:Fault>"));
        RecordingLogger logger = new RecordingLogger();
        try (SoapClient client = SoapClient.fromConfiguration(config(Map.of("soap.logBodies", "true")))
                .logger(logger).build()) {
            SoapFaultException e = assertThrows(SoapFaultException.class, () -> client.call("a", payload("p")));
            assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
            assertEquals("missing object", e.reason());
        }
        assertTrue(logger.text().contains("SOAP response 403"), logger.text());
    }

    @Test
    void existingRestClientParsesFaultsAndRetainsItsErrorMapper() throws Exception {
        server.reply(403, envelope(SOAP11, "<soap:Fault><faultcode>soap:Client</faultcode>"
                + "<faultstring>forbidden item</faultstring></soap:Fault>"));
        server.reply(404, "<html>missing</html>");
        List<Integer> mapped = new ArrayList<>();
        RestClient rest = RestClient.builder(URI.create(server.url())).maxRetries(0)
                .errorMapper((method, uri, response) -> {
                    mapped.add(response.statusCode());
                    return new ConnectorException(ErrorCode.ALREADY_EXISTS, "custom REST mapping");
                }).build();
        try (SoapClient client = SoapClient.builder(rest).build()) {
            SoapFaultException fault = assertThrows(SoapFaultException.class,
                    () -> client.call("a", payload("p")));
            assertEquals("forbidden item", fault.reason());
            ConnectorException mappedError = assertThrows(ConnectorException.class,
                    () -> client.call("a", payload("p")));
            assertEquals(ErrorCode.ALREADY_EXISTS, mappedError.getErrorCode());
        }
        assertEquals(List.of(404), mapped);
    }

    @Test
    void soapFaultInterceptionRunsAfterAuthenticationRefreshAndRetry() throws Exception {
        server.reply(401, "");
        server.reply(429, "");
        server.reply(403, envelope(SOAP11, "<soap:Fault><faultcode>soap:Client</faultcode>"
                + "<faultstring>rejected</faultstring></soap:Fault>"));
        int[] refreshes = {0};
        HttpAuthentication authentication = new HttpAuthentication() {
            @Override
            public void apply(java.net.http.HttpRequest.Builder request) {
            }

            @Override
            public boolean refresh() {
                refreshes[0]++;
                return true;
            }
        };
        RestClient rest = RestClient.builder(URI.create(server.url())).maxRetries(1)
                .retryBackoff(Duration.ZERO).authentication(authentication).build();
        try (SoapClient client = SoapClient.builder(rest).build()) {
            SoapFaultException fault = assertThrows(SoapFaultException.class,
                    () -> client.call("a", payload("p")));
            assertEquals("rejected", fault.reason());
        }
        assertEquals(1, refreshes[0]);
        assertEquals(3, server.requests.size());
    }

    @Test
    void soap12SenderFaultIsInvalidRequest() throws Exception {
        server.reply(400, envelope(SOAP12, "<soap:Fault><soap:Code><soap:Value>soap:Sender</soap:Value>"
                + "<soap:Subcode><soap:Value>m:BadId</soap:Value></soap:Subcode></soap:Code>"
                + "<soap:Reason><soap:Text xml:lang=\"en\">no such id</soap:Text></soap:Reason></soap:Fault>"));
        try (SoapClient client = client(Map.of("soap.version", "1.2"))) {
            SoapFaultException e = assertThrows(SoapFaultException.class, () -> client.call("a", payload("p")));
            assertEquals(ErrorCode.INVALID_REQUEST, e.getErrorCode());
            assertEquals("m:BadId", e.subcode());
            assertEquals("no such id", e.reason());
        }
    }

    @Test
    void httpErrorsWithoutFaultAreMappedLikeRest() throws Exception {
        server.reply(401, "");
        server.reply(503, "busy");
        server.reply(500, "<html><body>Internal error</body></html>");
        try (SoapClient client = client(Map.of())) {
            assertEquals(ErrorCode.INVALID_CREDENTIALS,
                    assertThrows(ConnectorException.class, () -> client.call("a", payload("p"))).getErrorCode());
            ConnectorException busy = assertThrows(ConnectorException.class, () -> client.call("a", payload("p")));
            assertEquals(ErrorCode.CONNECTION_FAILED, busy.getErrorCode());
            assertTrue(busy.isRetryable());
            ConnectorException html = assertThrows(ConnectorException.class, () -> client.call("a", payload("p")));
            assertEquals(ErrorCode.OTHER, html.getErrorCode());
            assertFalse(html instanceof SoapFaultException);
        }
    }

    @Test
    void customErrorMapperMapsAllHttpErrorsWithoutFault() throws Exception {
        server.reply(400, "<html>user exists</html>");
        server.reply(500, "<error><password>pw1</password></error>");
        server.reply(401, "<x token=\"pw2\"/>");
        server.reply(404, "<html>not found</html>");
        List<Integer> mapped = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        HttpErrorMapper mapper = (method, uri, response) -> {
            mapped.add(response.statusCode());
            bodies.add(response.body());
            return new ConnectorException(ErrorCode.ALREADY_EXISTS, "mapped " + response.statusCode());
        };
        try (SoapClient client = SoapClient.fromConfiguration(config(Map.of())).errorMapper(mapper).build()) {
            for (int i = 0; i < 4; i++) {
                assertEquals(ErrorCode.ALREADY_EXISTS,
                        assertThrows(ConnectorException.class, () -> client.call("a", payload("p"))).getErrorCode());
            }
        }
        assertEquals(List.of(400, 500, 401, 404), mapped);
        assertEquals(List.of("<html>user exists</html>", "<error><password>***</password></error>",
                "<x token=\"***\"/>", "<html>not found</html>"), bodies);
    }

    @Test
    void nonFaultHttpStatusUsesMapperEvenWhenSoapEnvelopeHasNoBody() throws Exception {
        server.reply(500, "<soap:Envelope xmlns:soap=\"" + SOAP11 + "\"/>");
        HttpErrorMapper mapper = (method, uri, response) ->
                new ConnectorException(ErrorCode.ALREADY_EXISTS, "mapped " + response.statusCode());
        try (SoapClient client = SoapClient.fromConfiguration(config(Map.of())).errorMapper(mapper).build()) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> client.call("a", payload("p")));
            assertEquals(ErrorCode.ALREADY_EXISTS, e.getErrorCode());
            assertEquals("mapped 500", e.getMessage());
        }
    }

    @Test
    void errorBodiesAreRedactedBeforeMapping() throws Exception {
        server.reply(500, "<error><password>pw1</password></error>");
        server.reply(400, "<html><input secret=\"pw2\"><p");
        server.reply(403, "<denied token=\"pw3\"/>");
        try (SoapClient client = client(Map.of())) {
            for (String secret : List.of("pw1", "pw2", "pw3")) {
                String message = assertThrows(ConnectorException.class, () -> client.call("a", payload("p")))
                        .getMessage();
                assertFalse(message.contains(secret), message);
                assertTrue(message.contains("***"), message);
            }
        }
    }

    @Test
    void emptyBodyIsOther() throws Exception {
        server.reply(200, envelope(SOAP11, ""));
        try (SoapClient client = client(Map.of())) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> client.call("a", payload("p")));
            assertEquals(ErrorCode.OTHER, e.getErrorCode());
        }
    }

    @Test
    void wrongEnvelopeVersionIsOther() throws Exception {
        server.reply(200, envelope(SOAP12, "<x/>"));
        try (SoapClient client = client(Map.of())) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> client.call("a", payload("p")));
            assertEquals(ErrorCode.OTHER, e.getErrorCode());
        }
    }

    @Test
    void usernameTokenIsSentAndMaskedInTraceLog() throws Exception {
        server.reply(200, envelope(SOAP11, "<r><password>back</password></r>"));
        RecordingLogger logger = new RecordingLogger();
        MapConnectorConfiguration config = config(Map.of("soap.wsSecurity", "usernameToken", "authType", "none",
                "soap.logBodies", "true"));
        try (SoapClient client = SoapClient.fromConfiguration(config).logger(logger).build()) {
            client.call("a", payload("p"));
        }
        Request r = server.requests.getFirst();
        assertNull(r.header("Authorization"));
        Document doc = Xml.parse(r.body());
        Element header = Xml.child(doc.getDocumentElement(), SOAP11, "Header").orElseThrow();
        Element security = Xml.child(header, SoapClient.WSSE_NAMESPACE, "Security").orElseThrow();
        assertEquals("1", security.getAttributeNS(SOAP11, "mustUnderstand"));
        Element token = Xml.child(security, SoapClient.WSSE_NAMESPACE, "UsernameToken").orElseThrow();
        assertEquals("svc", Xml.text(Xml.child(token, SoapClient.WSSE_NAMESPACE, "Username").orElseThrow()));
        Element password = Xml.child(token, SoapClient.WSSE_NAMESPACE, "Password").orElseThrow();
        assertEquals("s3cret!", Xml.text(password));
        assertEquals(SoapClient.PASSWORD_TEXT, password.getAttribute("Type"));

        String log = logger.text();
        assertTrue(log.contains("SOAP request POST"), log);
        assertTrue(log.contains("SOAP response 200"), log);
        assertTrue(log.contains("***"), log);
        assertFalse(log.contains("s3cret!"), log);
        assertFalse(log.contains("back"), log);
    }

    @Test
    void traceLogMasksDsmlValuesOfRedactedAttributes() throws Exception {
        server.reply(200, envelope(SOAP11, "<x/>"));
        RecordingLogger logger = new RecordingLogger();
        Document doc = Xml.newDocument();
        Element add = Xml.element(doc, "urn:oasis:names:tc:SPML:2:0", "spml:addRequest");
        Element data = doc.createElementNS("urn:oasis:names:tc:SPML:2:0", "spml:data");
        add.appendChild(data);
        data.appendChild(attr(doc, "userPassword", "pw-value-1"));
        data.appendChild(attr(doc, "pin", "4711"));
        data.appendChild(attr(doc, "cn", "visible"));
        try (SoapClient client = SoapClient.fromConfiguration(config(Map.of("soap.logBodies", "true",
                "soap.logRedactElements", "pin"))).logger(logger).build()) {
            client.call("a", add);
        }
        String log = logger.text();
        assertFalse(log.contains("pw-value-1"), log);
        assertFalse(log.contains("4711"), log);
        assertTrue(log.contains("visible"), log);
        assertTrue(server.requests.getFirst().body().contains("pw-value-1"));
    }

    @Test
    void bodiesAreNotLoggedWithoutLogBodies() throws Exception {
        server.reply(200, envelope(SOAP11, "<x>content</x>"));
        RecordingLogger logger = new RecordingLogger();
        try (SoapClient client = SoapClient.fromConfiguration(config(Map.of())).logger(logger).build()) {
            client.call("a", payload("p"));
        }
        assertFalse(logger.text().contains("content"));
    }

    @Test
    void unparsableBodiesAreRedactedByPattern() {
        SoapWireLog log = new SoapWireLog(new RecordingLogger(), true, 4096, List.of());
        String redacted = log.redacted("<a><password>pw1</password><dsml:attr name=\"secret\"><dsml:value>pw2"
                + "</dsml:value></dsml:attr><b token=\"pw3\"/>");
        assertFalse(redacted.contains("pw1") || redacted.contains("pw2") || redacted.contains("pw3"), redacted);
    }

    @Test
    void longBodiesAreTruncated() {
        SoapWireLog log = new SoapWireLog(new RecordingLogger(), true, 10, List.of());
        assertEquals("0123456789... (5 more bytes)", log.truncate("012345678901234"));
    }

    @Test
    void loggedUrlsHideUserInfoAndQueryValues() {
        assertEquals("https://h:8443/spml?key=***&flag",
                SoapWireLog.url(URI.create("https://u:pw@h:8443/spml?key=secret&flag")));
    }

    @Test
    void sessionCookieIsSentWithNextRequest() throws Exception {
        server.reply(200, envelope(SOAP11, "<x/>"), Map.of("Set-Cookie", "JSESSIONID=abc123; Path=/; HttpOnly"));
        server.reply(200, envelope(SOAP11, "<x/>"), Map.of("Set-Cookie", "JSESSIONID=; Max-Age=0"));
        server.reply(200, envelope(SOAP11, "<x/>"));
        try (SoapClient client = client(Map.of())) {
            client.call("a", payload("p"));
            client.call("a", payload("p"));
            client.call("a", payload("p"));
        }
        assertNull(server.requests.get(0).header("Cookie"));
        assertEquals("JSESSIONID=abc123", server.requests.get(1).header("Cookie"));
        assertNull(server.requests.get(2).header("Cookie"));
    }

    @Test
    void sessionCookiesAreIgnoredWhenDisabled() throws Exception {
        server.reply(200, envelope(SOAP11, "<x/>"), Map.of("Set-Cookie", "JSESSIONID=abc123"));
        server.reply(200, envelope(SOAP11, "<x/>"));
        try (SoapClient client = client(Map.of("soap.maintainSession", "false"))) {
            client.call("a", payload("p"));
            client.call("a", payload("p"));
        }
        assertNull(server.requests.get(1).header("Cookie"));
    }

    @Test
    void sessionCookiesRespectUriScopeSecurityAndExpiration() throws Exception {
        server.reply(200, envelope(SOAP11, "<x/>"), Map.of("Set-Cookie", "base=one; Path=/api"));
        server.reply(200, envelope(SOAP11, "<x/>"),
                Map.of("Set-Cookie", "deep=two; Path=/api/private/more"));
        server.reply(200, envelope(SOAP11, "<x/>"), Map.of("Set-Cookie", "secure=three; Path=/api; Secure"));
        server.reply(200, envelope(SOAP11, "<x/>"),
                Map.of("Set-Cookie", "foreign=four; Domain=attacker.invalid; Path=/api"));
        server.reply(200, envelope(SOAP11, "<x/>"),
                Map.of("Set-Cookie", "expired=five; Path=/api; Expires=Wed, 21 Oct 2015 07:28:00 GMT"));
        server.reply(200, envelope(SOAP11, "<x/>"));
        try (SoapClient client = SoapClient.fromConfiguration(config(Map.of("soap.path", "/api/private/service")))
                .build()) {
            for (int i = 0; i < 6; i++) {
                client.call("a", payload("p"));
            }
        }
        assertNull(server.requests.get(0).header("Cookie"));
        for (int i = 1; i < 6; i++) {
            assertEquals("base=one", server.requests.get(i).header("Cookie"));
        }
    }

    @Test
    void positiveMaxAgeCookiesExpire() throws Exception {
        server.reply(200, envelope(SOAP11, "<x/>"),
                Map.of("Set-Cookie", "short-lived=value; Path=/; Max-Age=1"));
        server.reply(200, envelope(SOAP11, "<x/>"));
        server.reply(200, envelope(SOAP11, "<x/>"));
        SoapClient client = client(Map.of());
        try (client) {
            client.call("a", payload("p"));
            client.call("a", payload("p"));
            Thread.sleep(2_200);
            client.call("a", payload("p"));
        }
        assertNull(server.requests.get(0).header("Cookie"));
        assertTrue(server.requests.get(1).header("Cookie").contains("short-lived"));
        assertTrue(server.requests.get(1).header("Cookie").contains("value"));
        assertNull(server.requests.get(2).header("Cookie"));
    }

    @Test
    void doctypeIsRejected() throws Exception {
        server.reply(200, "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                + "<soap:Envelope xmlns:soap=\"" + SOAP11 + "\"><soap:Body><x>&e;</x></soap:Body></soap:Envelope>");
        try (SoapClient client = client(Map.of())) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> client.call("a", payload("p")));
            assertEquals(ErrorCode.OTHER, e.getErrorCode());
            assertTrue(e.getMessage().startsWith("invalid XML response"), e.getMessage());
        }
    }

    @Test
    void invalidConfigurationIsRejected() {
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class,
                () -> SoapClient.fromConfiguration(config(Map.of("soap.version", "1.3")))).getErrorCode());
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class,
                () -> SoapClient.fromConfiguration(config(Map.of("soap.wsSecurity", "x509")))).getErrorCode());
    }

    @Test
    void additionalHeadersAreCopiedIntoEnvelope() throws Exception {
        server.reply(200, envelope(SOAP11, "<x/>"));
        Element h = payload("tenant");
        h.setTextContent("t1");
        try (SoapClient client = client(Map.of())) {
            client.call("a", payload("p"), List.of(h));
        }
        Element env = Xml.parse(server.requests.getFirst().body()).getDocumentElement();
        Element header = Xml.child(env, SOAP11, "Header").orElseThrow();
        assertEquals("t1", Xml.text(Xml.child(header, "urn:r", "tenant").orElseThrow()));
    }

    @Test
    void faultCodeMapping() {
        assertEquals(ErrorCode.INVALID_REQUEST, SoapFaultException.errorCode("Client.Authentication"));
        assertEquals(ErrorCode.INVALID_REQUEST, SoapFaultException.errorCode("env:Sender"));
        assertEquals(ErrorCode.OTHER, SoapFaultException.errorCode("env:Receiver"));
        assertInstanceOf(ConnectorException.class, new SoapFaultException("Server", null, "x", null));
    }

    private SoapClient client(Map<String, String> properties) throws ConnectorException {
        return SoapClient.fromConfiguration(config(properties)).build();
    }

    private MapConnectorConfiguration config(Map<String, String> properties) {
        MapConnectorConfiguration.Builder b = MapConnectorConfiguration.builder()
                .property("maxRetries", "0")
                .connection(ConnectionSettings.builder().url(server.url()).user("svc")
                        .password(SecretValue.of("s3cret!")).build());
        properties.forEach(b::property);
        return b.build();
    }

    private static Element payload(String name) {
        Document doc = Xml.newDocument();
        Element e = Xml.element(doc, "urn:r", "r:" + name);
        doc.appendChild(e);
        return e;
    }

    private static Element attr(Document doc, String name, String value) {
        String ns = "urn:oasis:names:tc:DSML:2:0:core";
        Element attr = Xml.element(doc, ns, "dsml:attr");
        attr.setAttribute("name", name);
        Element v = doc.createElementNS(ns, "dsml:value");
        v.setTextContent(value);
        attr.appendChild(v);
        return attr;
    }

    private static String envelope(String ns, String body) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><soap:Envelope xmlns:soap=\"" + ns + "\">"
                + "<soap:Body>" + body + "</soap:Body></soap:Envelope>";
    }

    private record Request(String path, Map<String, List<String>> headers, String body) {
        String header(String name) {
            return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
                    .findFirst().map(e -> e.getValue().getFirst()).orElse(null);
        }
    }

    private record Reply(int status, String body, Map<String, String> headers) {
    }

    /** A scripted HTTP server answering requests in order. */
    private static final class Server implements AutoCloseable {

        private final HttpServer http;
        private final Deque<Reply> replies = new ArrayDeque<>();
        final List<Request> requests = Collections.synchronizedList(new ArrayList<>());

        Server() throws IOException {
            http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            http.createContext("/", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                requests.add(new Request(ex.getRequestURI().getPath(), Map.copyOf(ex.getRequestHeaders()), body));
                Reply reply;
                synchronized (replies) {
                    reply = replies.isEmpty() ? new Reply(404, "", Map.of()) : replies.poll();
                }
                reply.headers().forEach((k, v) -> ex.getResponseHeaders().add(k, v));
                if (reply.body().startsWith("<")) {
                    ex.getResponseHeaders().add("Content-Type", "text/xml; charset=utf-8");
                }
                byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(reply.status(), bytes.length == 0 ? -1 : bytes.length);
                if (bytes.length > 0) {
                    ex.getResponseBody().write(bytes);
                }
                ex.close();
            });
            http.start();
        }

        String url() {
            return "http://127.0.0.1:" + http.getAddress().getPort();
        }

        void reply(int status, String body) {
            reply(status, body, Map.of());
        }

        void reply(int status, String body, Map<String, String> headers) {
            synchronized (replies) {
                replies.add(new Reply(status, body, new LinkedHashMap<>(headers)));
            }
        }

        @Override
        public void close() {
            http.stop(0);
        }
    }

    /** Records all messages at all levels. */
    static final class RecordingLogger implements System.Logger {

        private final List<String> lines = Collections.synchronizedList(new ArrayList<>());

        String text() {
            return String.join("\n", lines);
        }

        @Override
        public String getName() {
            return "test";
        }

        @Override
        public boolean isLoggable(Level level) {
            return true;
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String msg, Throwable thrown) {
            lines.add(level + " " + msg);
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String format, Object... params) {
            lines.add(level + " " + (params == null || params.length == 0 ? format
                    : java.text.MessageFormat.format(format, params)));
        }

        @Override
        public void log(Level level, Supplier<String> supplier) {
            lines.add(level + " " + supplier.get());
        }
    }
}
