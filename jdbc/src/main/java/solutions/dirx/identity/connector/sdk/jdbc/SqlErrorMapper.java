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

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLInvalidAuthorizationSpecException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.sql.SQLTransientException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.RetryableConnectorException;

/**
 * Maps {@link SQLException}s to {@link ConnectorException}s, mainly based on the SQLSTATE. The
 * SQLSTATE is the first one found in the chain of {@link SQLException#getNextException()}.
 *
 * <ul>
 *   <li>timeouts ({@link SQLTimeoutException}, SQLSTATE {@code HYT00} or {@code HYT01}) &rarr; retryable
 *       {@link ErrorCode#TIMEOUT}</li>
 *   <li>login failures ({@link SQLInvalidAuthorizationSpecException}, class {@code 28}, SQL Server error
 *       18456, Oracle error 1017 with {@code ORA-01017}) &rarr; {@link ErrorCode#INVALID_CREDENTIALS}</li>
 *   <li>unique constraint violations (SQLSTATE {@code 23505}; or, within class {@code 23} or for a
 *       {@link SQLIntegrityConstraintViolationException}, vendor codes of MySQL/MariaDB, Oracle, SQL Server and
 *       Db2; or, for a generic or missing SQLSTATE, a message mentioning "unique" or "duplicate")
 *       &rarr; {@link ErrorCode#ALREADY_EXISTS}</li>
 *   <li>other integrity constraint violations (class {@code 23}) and data exceptions (class {@code 22})
 *       &rarr; {@link ErrorCode#SCHEMA_VIOLATION}</li>
 *   <li>syntax or access rule violations (class {@code 42}) &rarr; {@link ErrorCode#PERMISSION_DENIED}
 *       for {@code 42501}, else {@link ErrorCode#INVALID_REQUEST}; dynamic SQL errors (class {@code 07})
 *       &rarr; {@link ErrorCode#INVALID_REQUEST}</li>
 *   <li>feature not supported (class {@code 0A}) &rarr; {@link ErrorCode#UNSUPPORTED_OPERATION}</li>
 *   <li>connection exceptions (class {@code 08}), recoverable and transient exceptions &rarr; retryable
 *       {@link ErrorCode#CONNECTION_FAILED}</li>
 *   <li>anything else &rarr; {@link ErrorCode#OTHER}</li>
 * </ul>
 * The message has the form {@code "<operation> failed: <database message> (SQLSTATE <state>)"}. Secret
 * values passed to {@link #map(String, SQLException, Collection)} are replaced with {@code ***} in the
 * message and in the cause.
 */
public final class SqlErrorMapper {

    private static final Set<Integer> DUPLICATE_CODES = Set.of(
            1,      // Oracle ORA-00001
            1062,   // MySQL/MariaDB duplicate entry
            1586,   // MySQL duplicate entry for key
            2601,   // SQL Server duplicate key row
            2627,   // SQL Server unique constraint
            -803);  // Db2
    private static final int SQLSERVER_LOGIN_FAILED = 18456;
    /** Oracle invalid username/password; the code alone is ambiguous (MySQL: file not found). */
    private static final int ORACLE_LOGIN_FAILED = 1017;
    private static final String ORACLE_LOGIN_FAILED_TEXT = "ORA-01017";
    private static final String REDACTED = "***";
    private static final int MAX_CHAIN = 64;

    private SqlErrorMapper() {
    }

    /**
     * Maps an exception.
     *
     * @param operation a short description of the failed operation, used in the message
     * @param e         the exception
     * @return the connector exception
     */
    public static ConnectorException map(String operation, SQLException e) {
        return map(operation, e, List.of());
    }

    /**
     * Maps an exception and removes secret values from the database message. If a secret appears in
     * a message of the exception or of its chained or suppressed exceptions, the cause of the result
     * is a sanitized copy instead of the original exception.
     *
     * @param operation a short description of the failed operation, used in the message
     * @param e         the exception
     * @param secrets   secret values, for example the password, to replace with {@code ***}
     * @return the connector exception
     * @since 2.4.0
     */
    public static ConnectorException map(String operation, SQLException e, Collection<String> secrets) {
        List<String> redact = secretsToRedact(secrets);
        String state = sqlState(e);
        String message = operation + " failed: " + redact(e.getMessage(), redact)
                + (state.isEmpty() ? "" : " (SQLSTATE " + state + ")");
        SQLException cause = sanitized(e, redact);
        ErrorCode code = code(e, state);
        if (code == ErrorCode.TIMEOUT || code == ErrorCode.CONNECTION_FAILED) {
            return new RetryableConnectorException(code, message, cause);
        }
        return new ConnectorException(code, message, cause);
    }

    /**
     * Tells whether the exception indicates that the connection is no longer usable.
     *
     * @param e the exception
     * @return {@code true} for connection failures
     */
    public static boolean isConnectionFailure(SQLException e) {
        return sqlState(e).startsWith("08") || e instanceof SQLNonTransientConnectionException
                || e instanceof SQLRecoverableException || e instanceof SQLTransientConnectionException;
    }

    /**
     * Returns the SQLSTATE of an exception: the first non-empty one in the chain of
     * {@link SQLException#getNextException()}, in upper case.
     *
     * @param e the exception
     * @return the SQLSTATE, empty if there is none
     * @since 2.4.0
     */
    public static String sqlState(SQLException e) {
        int depth = 0;
        for (SQLException x = e; x != null && depth < MAX_CHAIN; x = x.getNextException(), depth++) {
            String state = x.getSQLState();
            if (state != null && !state.isBlank()) {
                return state.strip().toUpperCase(Locale.ROOT);
            }
        }
        return "";
    }

    private static ErrorCode code(SQLException e, String state) {
        if (e instanceof SQLTimeoutException || state.equals("HYT00") || state.equals("HYT01")) {
            return ErrorCode.TIMEOUT;
        }
        if (e instanceof SQLInvalidAuthorizationSpecException || state.startsWith("28") || isLoginFailure(e)) {
            return ErrorCode.INVALID_CREDENTIALS;
        }
        if (state.startsWith("23") || e instanceof SQLIntegrityConstraintViolationException) {
            return isDuplicate(e, state) ? ErrorCode.ALREADY_EXISTS : ErrorCode.SCHEMA_VIOLATION;
        }
        String cls = state.length() >= 2 ? state.substring(0, 2) : "";
        return switch (cls) {
            case "22" -> ErrorCode.SCHEMA_VIOLATION;
            case "42" -> "42501".equals(state) ? ErrorCode.PERMISSION_DENIED : ErrorCode.INVALID_REQUEST;
            case "07" -> ErrorCode.INVALID_REQUEST;
            case "08" -> ErrorCode.CONNECTION_FAILED;
            case "0A" -> ErrorCode.UNSUPPORTED_OPERATION;
            default -> e instanceof SQLNonTransientConnectionException || e instanceof SQLRecoverableException
                    || e instanceof SQLTransientException ? ErrorCode.CONNECTION_FAILED : ErrorCode.OTHER;
        };
    }

    private static boolean isLoginFailure(SQLException e) {
        int depth = 0;
        for (SQLException x = e; x != null && depth < MAX_CHAIN; x = x.getNextException(), depth++) {
            if (x.getErrorCode() == SQLSERVER_LOGIN_FAILED || (x.getErrorCode() == ORACLE_LOGIN_FAILED
                    && String.valueOf(x.getMessage()).contains(ORACLE_LOGIN_FAILED_TEXT))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDuplicate(SQLException e, String state) {
        if ("23505".equals(state)) {
            return true;
        }
        int depth = 0;
        for (SQLException x = e; x != null && depth < MAX_CHAIN; x = x.getNextException(), depth++) {
            if (DUPLICATE_CODES.contains(x.getErrorCode())) {
                return true;
            }
        }
        if (state.isEmpty() || state.equals("23") || state.equals("23000")
                || state.equals("HY000") || state.equals("S1000")) {
            String message = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            return message.contains("unique") || message.contains("duplicate");
        }
        return false;
    }

    /** The distinct non-empty secrets, longest first, so that a secret containing another is replaced whole. */
    private static List<String> secretsToRedact(Collection<String> secrets) {
        Set<String> distinct = new LinkedHashSet<>();
        for (String secret : secrets) {
            if (secret != null && !secret.isEmpty()) {
                distinct.add(secret);
            }
        }
        List<String> result = new ArrayList<>(distinct);
        result.sort(Comparator.comparingInt(String::length).reversed());
        return result;
    }

    private static String redact(@Nullable String message, List<String> secrets) {
        String result = message == null ? "" : message;
        for (String secret : secrets) {
            result = result.replace(secret, REDACTED);
        }
        return result;
    }

    /** The exception itself, or a copy without secrets if a message in its chains contains one. */
    private static SQLException sanitized(SQLException e, List<String> secrets) {
        if (secrets.isEmpty() || !containsSecret(e, secrets)) {
            return e;
        }
        SQLException copy = copy(e, secrets);
        SQLException last = copy;
        int depth = 0;
        for (SQLException x = e.getNextException(); x != null && depth < MAX_CHAIN;
                x = x.getNextException(), depth++) {
            SQLException next = copy(x, secrets);
            last.setNextException(next);
            last = next;
        }
        return copy;
    }

    private static SQLException copy(SQLException e, List<String> secrets) {
        SQLException copy = new SQLException(redact(e.getMessage(), secrets), e.getSQLState(), e.getErrorCode());
        copy.setStackTrace(e.getStackTrace());
        return copy;
    }

    private static boolean containsSecret(SQLException e, List<String> secrets) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Throwable> pending = new ArrayList<>(List.of(e));
        while (!pending.isEmpty() && seen.size() < MAX_CHAIN) {
            Throwable t = pending.removeLast();
            if (!seen.add(t)) {
                continue;
            }
            String message = t.getMessage();
            if (message != null && secrets.stream().anyMatch(message::contains)) {
                return true;
            }
            if (t.getCause() != null) {
                pending.add(t.getCause());
            }
            Collections.addAll(pending, t.getSuppressed());
            if (t instanceof SQLException sql && sql.getNextException() != null) {
                pending.add(sql.getNextException());
            }
        }
        // the limit stopped the walk: assume a secret in the unchecked rest
        return !pending.isEmpty();
    }
}
