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

package solutions.dirx.identity.connector.sdk.api.model;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;

class ValueConversionTest {

    private static Object convert(Object value, AttributeType type) throws ConnectorException {
        return ValueConversion.convert("attr", value, AttributeInfo.of("attr", type));
    }

    private static void fails(Object value, AttributeType type) {
        ConnectorException e = assertThrows(ConnectorException.class, () -> convert(value, type));
        assertEquals(ErrorCode.SCHEMA_VIOLATION, e.getErrorCode());
        assertTrue(e.getMessage().contains("attr"));
        if (value instanceof String s) {
            assertFalse(e.getMessage().contains(s), e.getMessage());
        }
    }

    @Test
    void toStringType() throws ConnectorException {
        assertEquals("abc", convert("abc", AttributeType.STRING));
        assertEquals("true", convert(Boolean.TRUE, AttributeType.STRING));
        assertEquals("42", convert(42, AttributeType.STRING));
        assertEquals("9999999999", convert(9999999999L, AttributeType.STRING));
        assertEquals("100", convert(new BigDecimal("1E+2"), AttributeType.STRING));
        assertEquals("2026-01-02T03:04:05Z", convert(Instant.parse("2026-01-02T03:04:05Z"), AttributeType.STRING));
        assertEquals("AQID", convert(new byte[] {1, 2, 3}, AttributeType.STRING));
        assertInstanceOf(SecretValue.class, convert(SecretValue.of("s"), AttributeType.STRING));
        fails(ComplexValue.of("a", "b"), AttributeType.STRING);
    }

    @Test
    void toBoolean() throws ConnectorException {
        assertEquals(Boolean.TRUE, convert(Boolean.TRUE, AttributeType.BOOLEAN));
        assertEquals(Boolean.TRUE, convert(" TRUE ", AttributeType.BOOLEAN));
        assertEquals(Boolean.FALSE, convert("false", AttributeType.BOOLEAN));
        fails("yes", AttributeType.BOOLEAN);
        fails(1, AttributeType.BOOLEAN);
    }

    @Test
    void toIntegerAndLong() throws ConnectorException {
        assertEquals(42, convert(42, AttributeType.INTEGER));
        assertEquals(42, convert(42L, AttributeType.INTEGER));
        assertEquals(42, convert(new BigDecimal("42.0"), AttributeType.INTEGER));
        assertEquals(42, convert(" 42 ", AttributeType.INTEGER));
        assertEquals(9999999999L, convert("9999999999", AttributeType.LONG));
        assertEquals(7L, convert(7, AttributeType.LONG));
        fails("9999999999", AttributeType.INTEGER);
        fails("4.5", AttributeType.INTEGER);
        fails("abc", AttributeType.LONG);
        fails(Boolean.TRUE, AttributeType.LONG);
    }

    @Test
    void toDecimal() throws ConnectorException {
        assertEquals(new BigDecimal("1.5"), convert("1.5", AttributeType.DECIMAL));
        assertEquals(BigDecimal.valueOf(3), convert(3, AttributeType.DECIMAL));
        assertEquals(BigDecimal.valueOf(3L), convert(3L, AttributeType.DECIMAL));
        fails("1,5", AttributeType.DECIMAL);
    }

    @Test
    void toDateTime() throws ConnectorException {
        Instant i = Instant.parse("2026-01-02T03:04:05Z");
        assertEquals(i, convert(i, AttributeType.DATE_TIME));
        assertEquals(i, convert("2026-01-02T04:04:05+01:00", AttributeType.DATE_TIME));
        fails("2026-01-02T03:04:05", AttributeType.DATE_TIME);
        fails(5, AttributeType.DATE_TIME);
    }

    @Test
    void toBinaryAndSecret() throws ConnectorException {
        assertArrayEquals(new byte[] {1, 2, 3}, (byte[]) convert("AQID", AttributeType.BINARY));
        byte[] raw = "x".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(raw, (byte[]) convert(raw, AttributeType.BINARY));
        fails("not base64!", AttributeType.BINARY);
        assertEquals("pw", ((SecretValue) convert("pw", AttributeType.SECRET)).reveal());
        fails(5, AttributeType.SECRET);
    }

    @Test
    void toComplex() throws ConnectorException {
        AttributeInfo emails = AttributeInfo.complex("emails", AttributeInfo.of("value", AttributeType.STRING),
                AttributeInfo.of("primary", AttributeType.BOOLEAN)).asMultiValued();
        assertEquals(ComplexValue.of("value", "a@x", "primary", true),
                ValueConversion.convert("emails", ComplexValue.of("value", "a@x", "primary", "true"), emails));
        assertEquals(ComplexValue.of("value", "a@x"), ValueConversion.convert("emails", "a@x", emails));
        assertEquals(ComplexValue.of("other", "x"), ValueConversion.convert("emails", ComplexValue.of("other", "x"), emails));
        ConnectorException e = assertThrows(ConnectorException.class,
                () -> ValueConversion.convert("emails", ComplexValue.of("primary", "maybe"), emails));
        assertEquals(ErrorCode.SCHEMA_VIOLATION, e.getErrorCode());
        AttributeInfo name = AttributeInfo.complex("name", AttributeInfo.of("givenName", AttributeType.STRING));
        assertThrows(ConnectorException.class, () -> ValueConversion.convert("name", "Barbara", name));
        assertEquals(List.of(42, 7), ValueConversion.convertAll("n", List.of("42", 7L),
                AttributeInfo.of("n", AttributeType.INTEGER)));
    }

    @Test
    void toText() {
        assertEquals("AQID", ValueConversion.toText(new byte[] {1, 2, 3}));
        assertEquals("s", ValueConversion.toText(SecretValue.of("s")));
        assertEquals("0.00001", ValueConversion.toText(new BigDecimal("1E-5")));
        assertThrows(IllegalArgumentException.class, () -> ValueConversion.toText(ComplexValue.of("a", "b")));
    }
}