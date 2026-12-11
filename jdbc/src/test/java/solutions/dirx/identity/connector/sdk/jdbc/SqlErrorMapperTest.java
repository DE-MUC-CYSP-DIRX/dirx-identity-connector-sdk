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

package solutions.dirx.identity.connector.sdk.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLInvalidAuthorizationSpecException;
import java.util.List;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.RetryableConnectorException;

class SqlErrorMapperTest {

    @Test
    void stateIsTakenFromTheExceptionChain() {
        SQLException top = new SQLException("batch failed");
        top.setNextException(new SQLException("duplicate key", "23505"));
        ConnectorException mapped = SqlErrorMapper.map("create", top);
        assertEquals(ErrorCode.ALREADY_EXISTS, mapped.getErrorCode());
        assertEquals("create failed: batch failed (SQLSTATE 23505)", mapped.getMessage());
        assertEquals("23505", SqlErrorMapper.sqlState(top));
        assertEquals("", SqlErrorMapper.sqlState(new SQLException("no state")));
    }

    @Test
    void timeoutStatesAreRetryableTimeouts() {
        for (String state : List.of("HYT00", "HYT01", "hyt00")) {
            ConnectorException mapped = SqlErrorMapper.map("search", new SQLException("timeout", state));
            assertEquals(ErrorCode.TIMEOUT, mapped.getErrorCode(), state);
            assertInstanceOf(RetryableConnectorException.class, mapped, state);
        }
    }

    @Test
    void loginFailuresAreInvalidCredentials() {
        assertEquals(ErrorCode.INVALID_CREDENTIALS,
                SqlErrorMapper.map("connect", new SQLInvalidAuthorizationSpecException("denied")).getErrorCode());
        assertEquals(ErrorCode.INVALID_CREDENTIALS, SqlErrorMapper.map("connect",
                new SQLException("Login failed for user 'sa'.", "S0001", 18456)).getErrorCode());
        assertEquals(ErrorCode.INVALID_CREDENTIALS, SqlErrorMapper.map("connect",
                new SQLException("ORA-01017: invalid username/password; logon denied", "72000", 1017)).getErrorCode());
        SQLException chained = new SQLException("connect failed");
        chained.setNextException(new SQLException("Login failed", null, 18456));
        assertEquals(ErrorCode.INVALID_CREDENTIALS, SqlErrorMapper.map("connect", chained).getErrorCode());
        // MySQL uses 1017 for "can't find file"
        assertEquals(ErrorCode.OTHER, SqlErrorMapper.map("connect",
                new SQLException("Can't find file: 'x'", "HY000", 1017)).getErrorCode());
    }

    @Test
    void integrityViolationsAreClassified() {
        assertEquals(ErrorCode.ALREADY_EXISTS, SqlErrorMapper.map("create",
                new SQLIntegrityConstraintViolationException("Duplicate entry 'a' for key 'PRIMARY'")).getErrorCode());
        assertEquals(ErrorCode.ALREADY_EXISTS, SqlErrorMapper.map("create",
                new SQLException("violates unique constraint", "23000")).getErrorCode());
        assertEquals(ErrorCode.ALREADY_EXISTS, SqlErrorMapper.map("create",
                new SQLException("Cannot insert duplicate key row", "23000", 2601)).getErrorCode());
        assertEquals(ErrorCode.SCHEMA_VIOLATION, SqlErrorMapper.map("create",
                new SQLException("foreign key violation", "23503")).getErrorCode());
        assertEquals(ErrorCode.SCHEMA_VIOLATION, SqlErrorMapper.map("create",
                new SQLException("null value in column \"unique_id\" violates not-null constraint", "23502"))
                .getErrorCode());
        assertEquals(ErrorCode.SCHEMA_VIOLATION, SqlErrorMapper.map("create",
                new SQLIntegrityConstraintViolationException("duplicate name in foreign key", "23503"))
                .getErrorCode());
        assertEquals(ErrorCode.ALREADY_EXISTS, SqlErrorMapper.map("create",
                new SQLIntegrityConstraintViolationException("duplicate key", "HY000")).getErrorCode());
        assertEquals(ErrorCode.ALREADY_EXISTS, SqlErrorMapper.map("create",
                new SQLException("constraint violation", "23000", 1062)).getErrorCode());
        assertEquals(ErrorCode.SCHEMA_VIOLATION, SqlErrorMapper.map("create",
                new SQLIntegrityConstraintViolationException("check constraint")).getErrorCode());
    }

    @Test
    void otherClassesAreMapped() {
        assertEquals(ErrorCode.SCHEMA_VIOLATION, SqlErrorMapper.map("op", new SQLException("data", "22001")).getErrorCode());
        assertEquals(ErrorCode.INVALID_REQUEST, SqlErrorMapper.map("op", new SQLException("dyn", "07001")).getErrorCode());
        assertEquals(ErrorCode.INVALID_REQUEST, SqlErrorMapper.map("op", new SQLException("syntax", "42000")).getErrorCode());
        assertEquals(ErrorCode.UNSUPPORTED_OPERATION, SqlErrorMapper.map("op", new SQLException("fns", "0A000")).getErrorCode());
    }

    @Test
    void secretsAreRedactedInMessageAndCause() {
        SQLException e = new SQLException("bad value 'topsecret' near s3cr", "42000", 7);
        SQLException next = new SQLException("detail topsecret", "42000");
        e.setNextException(next);
        ConnectorException mapped = SqlErrorMapper.map("update", e, List.of("s3cr", "topsecret", ""));
        assertEquals("update failed: bad value '***' near *** (SQLSTATE 42000)", mapped.getMessage());
        SQLException cause = assertInstanceOf(SQLException.class, mapped.getCause());
        assertNotSame(e, cause);
        assertEquals("bad value '***' near ***", cause.getMessage());
        assertEquals("42000", cause.getSQLState());
        assertEquals(7, cause.getErrorCode());
        assertEquals("detail ***", cause.getNextException().getMessage());
        assertFalse(String.valueOf(cause.getCause()).contains("topsecret"));
    }

    @Test
    void longerSecretsAreRedactedFirst() {
        ConnectorException mapped = SqlErrorMapper.map("op", new SQLException("x abcdef y", "42000"), List.of("abc", "abcdef"));
        assertEquals("op failed: x *** y (SQLSTATE 42000)", mapped.getMessage());
    }

    @Test
    void causeIsKeptWithoutSecrets() {
        SQLException e = new SQLException("plain", "42000");
        assertSame(e, SqlErrorMapper.map("op", e, List.of("secret")).getCause());
    }

    @Test
    void secretInNestedCauseSanitizesTheCause() {
        SQLException e = new SQLException("failed", "08001", new IllegalStateException("password=secret"));
        ConnectorException mapped = SqlErrorMapper.map("connect", e, List.of("secret"));
        SQLException cause = assertInstanceOf(SQLException.class, mapped.getCause());
        assertNotSame(e, cause);
        assertNull(cause.getCause());
    }

    @Test
    void secretInSuppressedExceptionSanitizesTheCause() {
        SQLException e = new SQLException("execution failed", "42000");
        SQLException next = new SQLException("next");
        e.setNextException(next);
        IllegalStateException suppressed = new IllegalStateException("cleanup failed");
        suppressed.addSuppressed(new IllegalStateException("cleanup token=hidden-value"));
        next.addSuppressed(suppressed);
        ConnectorException mapped = SqlErrorMapper.map("update", e, List.of("hidden-value"));
        assertNotSame(e, mapped.getCause());
        StringWriter trace = new StringWriter();
        mapped.printStackTrace(new PrintWriter(trace));
        assertFalse(trace.toString().contains("hidden-value"));
    }

    @Test
    void suppressedExceptionsWithoutSecretsKeepTheCause() {
        SQLException e = new SQLException("execution failed");
        e.addSuppressed(new SQLException("cleanup failed"));
        assertSame(e, SqlErrorMapper.map("update", e, List.of("secret")).getCause());
    }

    @Test
    void suppressedExceptionsBeyondTheLimitSanitizeTheCause() {
        SQLException e = new SQLException("execution failed");
        for (int i = 0; i < 100; i++) {
            e.addSuppressed(new SQLException("cleanup " + i));
        }
        assertNotSame(e, SqlErrorMapper.map("update", e, List.of("secret")).getCause());
    }

    @Test
    void chainBeyondTheLimitSanitizesTheCause() {
        SQLException e = new SQLException("failed", "08001");
        SQLException last = e;
        for (int i = 0; i < 100; i++) {
            SQLException next = new SQLException(i == 99 ? "password=secret" : "next " + i);
            last.setNextException(next);
            last = next;
        }
        assertNotSame(e, SqlErrorMapper.map("connect", e, List.of("secret")).getCause());
    }
}
