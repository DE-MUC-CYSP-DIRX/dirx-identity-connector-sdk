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

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.api.model.ValueConversion;

/**
 * Converts between attribute values and JDBC values.
 *
 * <p>Values written to a column are converted with {@link ValueConversion} to the column's
 * {@linkplain #attributeType(JdbcColumn) attribute type}, so for example {@code "42"} is accepted
 * for an integer column and {@code "true"} for a boolean column. {@link Instant}s are written to
 * {@code TIMESTAMP WITH TIME ZONE} columns as {@link OffsetDateTime} and to {@code TIMESTAMP}
 * columns as {@link LocalDateTime} in UTC. Values read from the database are {@link String},
 * {@code byte[]}, {@link Boolean}, {@link Integer}, {@link Long}, {@link BigDecimal} or
 * {@link Instant} (timestamps without time zone are read as UTC); other types (dates, times) are
 * returned as strings in their SQL literal form.
 */
public final class JdbcValues {

    private JdbcValues() {
    }

    /**
     * Returns the attribute type of a column: {@code BOOLEAN}, {@code BINARY}, {@code INTEGER}
     * (up to {@code INTEGER}), {@code LONG} ({@code BIGINT}), {@code DECIMAL} (decimal and floating
     * point types), {@code DATE_TIME} (timestamps) or {@code STRING}.
     *
     * @param column the column
     * @return the attribute type
     */
    public static AttributeType attributeType(JdbcColumn column) {
        if (column.isBoolean()) {
            return AttributeType.BOOLEAN;
        }
        if (column.isBinary()) {
            return AttributeType.BINARY;
        }
        if (column.isDecimal()) {
            return AttributeType.DECIMAL;
        }
        if (column.isTimestamp()) {
            return AttributeType.DATE_TIME;
        }
        return switch (column.sqlType()) {
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER -> AttributeType.INTEGER;
            case Types.BIGINT -> AttributeType.LONG;
            default -> AttributeType.STRING;
        };
    }

    /**
     * Converts an attribute value to a statement parameter for a column.
     *
     * @param value  the attribute value, may be {@code null}
     * @param column the target column
     * @return the parameter value
     * @throws ConnectorException {@link ErrorCode#SCHEMA_VIOLATION} if the value cannot be converted,
     *                            {@link ErrorCode#INVALID_REQUEST} for a {@link ComplexValue}
     */
    public static @Nullable Object toParameter(@Nullable Object value, JdbcColumn column) throws ConnectorException {
        if (value == null) {
            return null;
        }
        if (value instanceof ComplexValue) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST,
                    "attribute " + column.attributeName() + " does not take complex values");
        }
        if (value instanceof SecretValue secret) {
            return secret.reveal();
        }
        Object converted = ValueConversion.convert(column.attributeName(), value,
                AttributeInfo.of(column.attributeName(), attributeType(column)));
        if (converted instanceof Instant instant) {
            return column.sqlType() == Types.TIMESTAMP_WITH_TIMEZONE
                    ? OffsetDateTime.ofInstant(instant, ZoneOffset.UTC)
                    : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
        }
        if (converted instanceof Integer i && column.isIntegral()) {
            return i.longValue();
        }
        return converted;
    }

    /**
     * Reads a column of the current row as attribute value.
     *
     * @param rs     the result set
     * @param index  the column index (1-based)
     * @return the value, or {@code null} if the column is {@code NULL}
     * @throws SQLException if reading fails
     */
    public static @Nullable Object read(ResultSet rs, int index) throws SQLException {
        Object value = rs.getObject(index);
        if (value == null) {
            return null;
        }
        try {
            return switch (value) {
                case String s -> s;
                case Boolean b -> b;
                case Integer i -> i;
                case Long l -> l;
                case Short s -> (int) s;
                case Byte b -> (int) b;
                case byte[] bytes -> bytes;
                case BigInteger bi -> bi.bitLength() < 64 ? (Object) bi.longValue() : new BigDecimal(bi);
                case BigDecimal bd -> bd;
                case Double d -> Double.isFinite(d) ? new BigDecimal(d.toString()) : d.toString();
                case Float f -> Float.isFinite(f) ? new BigDecimal(f.toString()) : f.toString();
                case Timestamp ts -> ts.toLocalDateTime().toInstant(ZoneOffset.UTC);
                case LocalDateTime ldt -> ldt.toInstant(ZoneOffset.UTC);
                case OffsetDateTime odt -> odt.toInstant();
                case ZonedDateTime zdt -> zdt.toInstant();
                case Instant instant -> instant;
                case Clob clob -> readClob(clob);
                case Blob blob -> readBlob(blob);
                default -> Attribute.asString(value);
            };
        } catch (IOException e) {
            throw new SQLException("cannot read LOB value", e);
        }
    }

    private static String readClob(Clob clob) throws SQLException, IOException {
        try (Reader reader = clob.getCharacterStream()) {
            StringBuilder sb = new StringBuilder();
            char[] buffer = new char[4096];
            for (int n; (n = reader.read(buffer)) >= 0; ) {
                sb.append(buffer, 0, n);
            }
            return sb.toString();
        } finally {
            clob.free();
        }
    }

    private static byte[] readBlob(Blob blob) throws SQLException, IOException {
        try (InputStream in = blob.getBinaryStream()) {
            return in.readAllBytes();
        } finally {
            blob.free();
        }
    }
}