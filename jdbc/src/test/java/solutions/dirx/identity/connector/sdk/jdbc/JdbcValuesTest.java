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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;

class JdbcValuesTest {

    @Test
    void readsNonfiniteFloatingPointValuesAsText() throws Exception {
        assertEquals("NaN", JdbcValues.read(resultSet(Double.NaN), 1));
        assertEquals("Infinity", JdbcValues.read(resultSet(Double.POSITIVE_INFINITY), 1));
        assertEquals("-Infinity", JdbcValues.read(resultSet(Float.NEGATIVE_INFINITY), 1));
    }

    @Test
    void readsFiniteFloatingPointValuesAsDecimal() throws Exception {
        Object value = JdbcValues.read(resultSet(1.25d), 1);
        assertInstanceOf(BigDecimal.class, value);
        assertEquals(new BigDecimal("1.25"), value);
    }

    private static ResultSet resultSet(Object value) {
        return (ResultSet) Proxy.newProxyInstance(JdbcValuesTest.class.getClassLoader(),
                new Class<?>[] {ResultSet.class},
                (proxy, method, args) -> method.getName().equals("getObject") ? value : null);
    }
}
