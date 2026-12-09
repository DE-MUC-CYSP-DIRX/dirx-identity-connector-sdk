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

import java.util.List;
import java.util.Objects;

/**
 * Describes a child table that holds a multi-valued attribute, one row per value (property
 * {@value JdbcConnector#PROP_CHILD_TABLES}).
 *
 * <p>The {@linkplain JdbcTable#keyColumn() key column} of {@link #table()} is the foreign key
 * referring to the key column of the main table. The other columns, except generated ones, are
 * the {@linkplain #valueColumns() value columns}; their attribute names are the sub-attribute
 * names. A scalar child table has exactly one value column, named {@code value}.
 *
 * @param attribute the attribute name
 * @param table     the child table; its key column is the foreign key
 * @param scalar    {@code true} for a multi-valued scalar attribute, {@code false} for a
 *                  multi-valued complex attribute
 */
public record JdbcChildTable(String attribute, JdbcTable table, boolean scalar) {

    /** Validates the components. */
    public JdbcChildTable {
        Objects.requireNonNull(attribute, "attribute");
        Objects.requireNonNull(table, "table");
    }

    /** {@return the foreign key column} */
    public JdbcColumn foreignKey() {
        return table.keyColumn();
    }

    /** {@return the columns holding the value or the sub-attributes, in table order} */
    public List<JdbcColumn> valueColumns() {
        return table.columns().values().stream()
                .filter(c -> !c.equals(table.keyColumn()) && !c.generated())
                .toList();
    }
}