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

package solutions.dirx.identity.connector.sdk.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.text.MessageFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.ResourceBundle;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.rest.TestHttpServer.Reply;

class WireLogTest {

    private TestHttpServer server;
    private final CapturingLogger logger = new CapturingLogger(System.Logger.Level.TRACE);

    @BeforeEach
    void start() throws Exception {
        server = new TestHttpServer();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void debugLogsExchangeWithoutQueryValuesOrBodies() throws Exception {
        server.on("/api/Users", Reply.of(200, "{\"password\":\"p1\"}"));
        RestClient c = RestClient.builder(server.uri("/api/")).retryBackoff(Duration.ZERO).logger(logger).build();

        c.send(RestRequest.get("Users").query("filter", "userName eq \"secretUser\"").build());

        assertEquals(1, logger.records.size());
        String line = logger.records.getFirst();
        assertTrue(line.startsWith("DEBUG GET " + server.uri("/api/Users") + "?filter=*** -> 200 ("), line);
        assertFalse(line.contains("secretUser"), line);
        assertFalse(line.contains("p1"), line);
    }

    @Test
    void traceRedactsCredentialsAndSensitiveFields() throws Exception {
        server.on("/api/Users", Reply.of(201,
                "{\"id\":\"1\",\"Token\":\"t-resp\",\"nested\":[{\"client_secret\":\"cs\"}],\"pin\":\"1234\"}")
                .withHeader("Set-Cookie", "session=c00kie"));
        RestClient c = RestClient.builder(server.uri("/api/")).retryBackoff(Duration.ZERO).logger(logger)
                .authentication(HttpAuthentication.apiKey("X-Custom", SecretValue.of("k3y")))
                .defaultHeader("Authorization", "Bearer b3arer")
                .defaultHeader("X-Tenant", "t1")
                .logBodies(true).logRedactFields(List.of("pin")).build();

        c.postJson("Users", Json.object().put("userName", "joe").put("PassWord", "pw!")
                .set("emails", Json.mapper().createArrayNode().add(Json.object().put("secret", "s"))));

        String all = String.join("\n", logger.records);
        for (String secret : List.of("k3y", "b3arer", "pw!", "\"s\"", "t-resp", "cs", "1234", "c00kie")) {
            assertFalse(all.contains(secret), () -> secret + " leaked: " + all);
        }
        assertTrue(all.contains("joe"), all);
        assertTrue(all.contains("t1"), all);
        assertTrue(all.contains("\"PassWord\":\"***\""), all);
        assertTrue(all.contains("X-Custom: ***") || all.contains("x-custom: ***"), all);
        assertEquals(3, logger.records.size(), all);
    }

    @Test
    void traceRequiresLogBodies() throws Exception {
        server.on("/api/Users", Reply.of(200, "{}"));
        RestClient c = RestClient.builder(server.uri("/api/")).logger(logger).build();
        c.getJson("Users");
        assertEquals(1, logger.records.size());
        assertTrue(logger.records.getFirst().startsWith("DEBUG "));
    }

    @Test
    void redactsNonJsonBodiesAndTruncates() {
        WireLog log = new WireLog(logger, true, 4096, List.of());
        assertEquals("grant_type=x&client_secret=***&scope=a",
                log.body("grant_type=x&client_secret=abc&scope=a"));
        assertEquals("not json \"password\": \"***\"", log.body("not json \"password\": \"pw\""));
        WireLog small = new WireLog(logger, true, 20, List.of());
        assertEquals("{\"a\":\"01234567890123... (13 more bytes)", small.body("{\"a\":\"0123456789012345678901234\"}"));
        assertEquals("(empty)", log.body(""));
    }

    @Test
    void urlDropsUserInfoAndQueryValues() {
        assertEquals("https://h:8443/a%20b?x=***&flag",
                WireLog.url(java.net.URI.create("https://u:p@h:8443/a%20b?x=1&flag")));
    }

    @Test
    void configurationEnablesBodyLogging() throws Exception {
        server.on("/api/Users", Reply.of(200, "{\"pin\":\"9876\",\"name\":\"abcdefghijklmnop\"}"));
        MapConnectorConfiguration config = MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().url(server.uri("/api/").toString()).build())
                .property(RestClient.PROP_LOG_BODIES, "true")
                .property(RestClient.PROP_LOG_MAX_BODY_BYTES, "30")
                .property(RestClient.PROP_LOG_REDACT_FIELDS, "pin")
                .build();
        RestClient c = RestClient.fromConfiguration(config).logger(logger).build();
        c.getJson("Users");
        String all = String.join("\n", logger.records);
        assertFalse(all.contains("9876"), all);
        assertTrue(all.contains("more bytes)"), all);
    }

    /** A {@link System.Logger} that records formatted messages prefixed by the level. */
    static final class CapturingLogger implements System.Logger {
        final List<String> records = new ArrayList<>();
        private final Level threshold;

        CapturingLogger(Level threshold) {
            this.threshold = threshold;
        }

        @Override
        public String getName() {
            return "capture";
        }

        @Override
        public boolean isLoggable(Level level) {
            return level.getSeverity() >= threshold.getSeverity();
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String msg, Throwable thrown) {
            records.add(level + " " + msg);
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String format, Object... params) {
            records.add(level + " " + MessageFormat.format(format, params));
        }

        @Override
        public void log(Level level, Supplier<String> supplier) {
            records.add(level + " " + supplier.get());
        }
    }
}