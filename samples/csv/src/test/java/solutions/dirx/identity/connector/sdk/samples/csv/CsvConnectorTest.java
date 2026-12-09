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

package solutions.dirx.identity.connector.sdk.samples.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.UpdateResult;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.test.ConnectorTestKit;

class CsvConnectorTest {

    @TempDir
    Path dir;

    @Test
    void formatRoundTripsSpecialCharacters() throws IOException {
        CsvFormat format = new CsvFormat(';');
        List<List<String>> records = List.of(
                List.of("plain", "with;separator", "with \"quotes\""),
                List.of("multi\r\nline", "", "x"));
        StringWriter out = new StringWriter();
        for (List<String> r : records) {
            format.write(out, r);
        }
        assertEquals(records, format.read(new java.io.BufferedReader(new StringReader(out.toString()))));
    }

    @Test
    void formatRejectsUnterminatedQuote() {
        CsvFormat format = new CsvFormat(',');
        assertThrows(IOException.class, () -> format.read(new java.io.BufferedReader(new StringReader("\"abc"))));
    }

    @Test
    void existingFileIsReadAndUpdated() throws Exception {
        Path file = dir.resolve("users.csv");
        Files.writeString(file, "ID;Mail;Roles\r\nalice;alice@example.com;admin|user\r\n", StandardCharsets.UTF_8);
        try (ConnectorTestKit kit = ConnectorTestKit.open(new CsvConnector(), MapConnectorConfiguration.builder()
                .property(CsvConnector.PROP_FILE, file.toString())
                .property(CsvConnector.PROP_SEPARATOR, ";")
                .property(CsvConnector.PROP_OBJECT_TYPE, "User")
                .build())) {
            ConnectorObject alice = kit.read("User", Identifier.of("ALICE")).orElseThrow();
            assertEquals(List.of("admin", "user"), alice.attribute("Roles").orElseThrow().strings());

            kit.update("User", Identifier.of("alice"), Modification.add("roles", "auditor"),
                    Modification.removeValues("roles", "admin"));
            assertEquals(List.of("user", "auditor"),
                    kit.read("User", Identifier.of("alice")).orElseThrow().attribute("Roles").orElseThrow().strings());

            UpdateResult renamed = kit.update("User", Identifier.of("alice"), Modification.replace("id", "alice2"));
            assertEquals(Identifier.of("alice2"), renamed.identifier());
            assertTrue(kit.read("User", Identifier.of("alice")).isEmpty());
        }
        assertTrue(Files.readString(file).startsWith("ID;Mail;Roles\r\nalice2;"));
    }

    @Test
    void errorsAreMapped() throws Exception {
        try (ConnectorTestKit kit = ConnectorTestKit.open(new CsvConnector(), MapConnectorConfiguration.builder()
                .property(CsvConnector.PROP_FILE, dir.resolve("a.csv").toString())
                .property(CsvConnector.PROP_COLUMNS, "id", "mail")
                .build())) {
            assertCode(ErrorCode.NO_SUCH_ATTRIBUTE, () -> kit.create(new CreateRequest("Account",
                    Identifier.of("x"), List.of(Attribute.of("unknown", "v")))));
            assertCode(ErrorCode.SCHEMA_VIOLATION, () -> kit.create(new CreateRequest("Account",
                    Identifier.of("x"), List.of(Attribute.of("mail", "a|b")))));
            assertCode(ErrorCode.INVALID_REQUEST, () -> kit.create(new CreateRequest("Group",
                    Identifier.of("x"), List.of())));
        }
    }

    @Test
    void missingFileWithoutColumnsIsAConfigurationError() {
        ConnectorException e = assertThrows(ConnectorException.class, () -> ConnectorTestKit.open(new CsvConnector(),
                MapConnectorConfiguration.builder().property(CsvConnector.PROP_FILE, dir.resolve("none.csv").toString())
                        .build()));
        assertEquals(ErrorCode.CONFIGURATION, e.getErrorCode());
    }

    @Test
    void plainColumnsAreMultiValuedStrings() throws Exception {
        Path file = dir.resolve("plain.csv");
        Files.writeString(file, "id,Last Name,mail\r\nbob,Smith,b@example.com\r\n", StandardCharsets.UTF_8);
        try (ConnectorTestKit kit = ConnectorTestKit.open(new CsvConnector(), MapConnectorConfiguration.builder()
                .property(CsvConnector.PROP_FILE, file.toString()).build())) {
            ObjectClassInfo oc = kit.schema().objectClass("Account").orElseThrow();
            assertEquals(List.of("id", "Last Name", "mail"), oc.attributes().stream().map(AttributeInfo::name).toList());
            assertTrue(oc.attribute("id").orElseThrow().required());
            assertFalse(oc.attribute("id").orElseThrow().multiValued());
            assertTrue(oc.attributes().stream().skip(1).allMatch(a -> a.multiValued() && !a.isComplex()));
            assertEquals(List.of("Smith"),
                    kit.read("Account", Identifier.of("bob")).orElseThrow().attribute("Last Name").orElseThrow().strings());
            kit.update("Account", Identifier.of("bob"), Modification.add("mail", "c@example.com"));
        }
        assertEquals("id,Last Name,mail\r\nbob,Smith,b@example.com|c@example.com\r\n", Files.readString(file));
    }

    @Test
    void structuredAttributesRoundTripThroughFlatColumns() throws Exception {
        Path file = dir.resolve("users.csv");
        try (ConnectorTestKit kit = ConnectorTestKit.open(new CsvConnector(), MapConnectorConfiguration.builder()
                .property(CsvConnector.PROP_FILE, file.toString())
                .property(CsvConnector.PROP_COLUMNS, "id", "name.givenName", "emails@work", "emails@work.primary{b}",
                        "emails@home", "roles")
                .build())) {
            ObjectClassInfo oc = kit.schema().objectClass("Account").orElseThrow();
            assertFalse(oc.attribute("name").orElseThrow().multiValued());
            assertTrue(oc.attribute("emails").orElseThrow().isComplex());
            assertTrue(oc.attribute("emails").orElseThrow().multiValued());
            List<Attribute> structured = List.of(
                    Attribute.of("name", ComplexValue.of("givenName", "Barbara")),
                    new Attribute("emails", List.of(ComplexValue.of("value", "w@example.com", "type", "work",
                            "primary", true), ComplexValue.of("value", "h@example.com", "type", "home"))),
                    Attribute.of("roles", "admin", "user"));
            kit.create(new CreateRequest("Account", Identifier.of("u1"), structured));
            assertEquals("id,name.givenName,emails@work,emails@work.primary{b},emails@home,roles\r\n"
                    + "u1,Barbara,w@example.com,true,h@example.com,admin|user\r\n", Files.readString(file));

            ConnectorObject read = kit.read("Account", Identifier.of("u1")).orElseThrow();
            assertEquals(structured.get(0), read.attribute("name").orElseThrow());
            assertEquals(Set.copyOf(structured.get(1).values()), Set.copyOf(read.attribute("emails").orElseThrow().values()));
            assertEquals(1, kit.search("Account", new SearchFilter.ElementMatch("emails", new SearchFilter.And(List.of(
                    new SearchFilter.Equals("type", "work"), new SearchFilter.Equals("primary", true))))).size());
            assertEquals(1, kit.search("Account", new SearchFilter.Equals("name.givenName", "barbara")).size());

            kit.update("Account", Identifier.of("u1"), Modification.replace("emails[type eq \"home\"].value", "h2@example.com"),
                    Modification.remove("name.givenName"));
            assertEquals("id,name.givenName,emails@work,emails@work.primary{b},emails@home,roles\r\n"
                    + "u1,,w@example.com,true,h2@example.com,admin|user\r\n", Files.readString(file));
        }
    }

    @Test
    void jsonColumnsHoldElementsLosslessly() throws Exception {
        Path file = dir.resolve("json.csv");
        try (ConnectorTestKit kit = ConnectorTestKit.open(new CsvConnector(), MapConnectorConfiguration.builder()
                .property(CsvConnector.PROP_FILE, file.toString())
                .property(CsvConnector.PROP_COLUMNS, "id", "emails")
                .property(CsvConnector.PROP_JSON_COLUMNS, "emails")
                .build())) {
            List<Object> emails = List.of(ComplexValue.of("value", "w@example.com", "type", "work", "primary", true),
                    ComplexValue.of("value", "x@example.com", "display", "Mr. X"));
            kit.create(new CreateRequest("Account", Identifier.of("u1"), List.of(new Attribute("emails", emails))));
            assertEquals("id,emails\r\nu1,\"{\"\"value\"\":\"\"w@example.com\"\",\"\"type\"\":\"\"work\"\",\"\"primary\"\":true}"
                    + "|{\"\"value\"\":\"\"x@example.com\"\",\"\"display\"\":\"\"Mr. X\"\"}\"\r\n", Files.readString(file));
            assertEquals(emails, kit.read("Account", Identifier.of("u1")).orElseThrow().attribute("emails")
                    .orElseThrow().values());
        }
    }

    @Test
    void valuesTheColumnsCannotHoldAreRejected() throws Exception {
        Path file = dir.resolve("typed.csv");
        try (ConnectorTestKit kit = ConnectorTestKit.open(new CsvConnector(), MapConnectorConfiguration.builder()
                .property(CsvConnector.PROP_FILE, file.toString())
                .property(CsvConnector.PROP_COLUMNS, "id", "emails@work")
                .build())) {
            kit.create(new CreateRequest("Account", Identifier.of("u1"),
                    List.of(Attribute.of("emails", ComplexValue.of("value", "w@example.com", "type", "work")))));
            String before = Files.readString(file);
            assertViolation(() -> kit.update("Account", Identifier.of("u1"),
                    Modification.add("emails", ComplexValue.of("value", "w2@example.com", "type", "work"))));
            assertViolation(() -> kit.update("Account", Identifier.of("u1"),
                    Modification.add("emails[type eq \"work\"].primary", true)));
            assertViolation(() -> kit.create(new CreateRequest("Account", Identifier.of("u2"),
                    List.of(Attribute.of("emails", ComplexValue.of("value", "untyped@example.com"))))));
            assertEquals(before, Files.readString(file));
        }
    }

    @Test
    void conflictingColumnsAreAConfigurationError() {
        ConnectorException e = assertThrows(ConnectorException.class, () -> ConnectorTestKit.open(new CsvConnector(),
                MapConnectorConfiguration.builder().property(CsvConnector.PROP_FILE, dir.resolve("bad.csv").toString())
                        .property(CsvConnector.PROP_COLUMNS, "id", "name", "name.givenName").build()));
        assertEquals(ErrorCode.CONFIGURATION, e.getErrorCode());
    }

    private static void assertViolation(Call call) {
        ConnectorException e = assertThrows(ConnectorException.class, call::run);
        assertEquals(ErrorCode.SCHEMA_VIOLATION, e.getErrorCode());
        assertTrue(String.valueOf(e.getMessage()).contains("emails"), e.getMessage());
    }

    private static void assertCode(ErrorCode expected, Call call) {
        ConnectorException e = assertThrows(ConnectorException.class, call::run);
        assertEquals(expected, e.getErrorCode());
    }

    @FunctionalInterface
    private interface Call {
        void run() throws ConnectorException;
    }
}
