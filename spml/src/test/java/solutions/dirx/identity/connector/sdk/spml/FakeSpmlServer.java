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

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.w3c.dom.Element;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.soap.SoapClient;
import solutions.dirx.identity.connector.sdk.soap.Xml;

/**
 * A fake SPML service: it records the payload of every SOAP 1.1 request and answers with queued
 * response payloads (the last one is repeated), wrapped into an envelope.
 */
final class FakeSpmlServer implements AutoCloseable {

    static final String SOAP11 = "http://schemas.xmlsoap.org/soap/envelope/";
    static final String V1 = "urn:oasis:names:tc:SPML:1:0";
    static final String V2 = "urn:oasis:names:tc:SPML:2:0";
    static final String DSML = "urn:oasis:names:tc:DSML:2:0:core";
    static final String SEARCH = "urn:oasis:names:tc:SPML:2:0:search";

    /** A recorded request. */
    record Request(Map<String, List<String>> headers, String body, Element payload) {
        String header(String name) {
            return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
                    .findFirst().map(e -> e.getValue().getFirst()).orElse(null);
        }
    }

    private final HttpServer http;
    private final Deque<String> replies = new ArrayDeque<>();
    private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());

    FakeSpmlServer() throws IOException {
        http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        http.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Element payload;
            try {
                Element env = Xml.parse(body).getDocumentElement();
                Element soapBody = Xml.child(env, SOAP11, "Body").orElseThrow();
                payload = Xml.children(soapBody).getFirst();
            } catch (ConnectorException e) {
                throw new IOException(e);
            }
            requests.add(new Request(Map.copyOf(ex.getRequestHeaders()), body, payload));
            String reply;
            synchronized (replies) {
                reply = replies.size() > 1 ? replies.poll() : replies.peek();
            }
            String envelope = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><soap:Envelope xmlns:soap=\"" + SOAP11
                    + "\"><soap:Body>" + (reply == null ? "" : reply) + "</soap:Body></soap:Envelope>";
            byte[] bytes = envelope.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/xml; charset=utf-8");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        http.start();
    }

    String url() {
        return "http://127.0.0.1:" + http.getAddress().getPort() + "/spml";
    }

    /** Queues response payloads. */
    FakeSpmlServer reply(String... payloads) {
        synchronized (replies) {
            replies.addAll(List.of(payloads));
        }
        return this;
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    Element payload(int index) {
        return requests().get(index).payload();
    }

    Element lastPayload() {
        return requests().getLast().payload();
    }

    /** A configuration for this server with the given properties (name, value pairs). */
    MapConnectorConfiguration config(String... properties) {
        MapConnectorConfiguration.Builder b = MapConnectorConfiguration.builder()
                .property("maxRetries", "0")
                .connection(ConnectionSettings.builder().url(url()).user("svc")
                        .password(SecretValue.of("pw")).build());
        for (int i = 0; i < properties.length; i += 2) {
            b.property(properties[i], properties[i + 1].split("\\|"));
        }
        return b.build();
    }

    SpmlClient client(SpmlVersion version, String targetId, String identifierType) throws ConnectorException {
        SoapClient soap = SoapClient.fromConfiguration(config()).build();
        return new SpmlClient(soap, version, targetId, identifierType, "urn:spml");
    }

    @Override
    public void close() {
        http.stop(0);
    }
}
