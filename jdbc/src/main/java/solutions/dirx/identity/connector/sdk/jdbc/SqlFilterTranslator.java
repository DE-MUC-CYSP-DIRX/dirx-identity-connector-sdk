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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.FilterTranslator;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;

/**
 * Translates search filters to parameterized SQL conditions. Attribute names are resolved to
 * columns of a {@link JdbcTable}, so only known columns appear in the SQL; values are always
 * passed as parameters, converted to the column type.
 *
 * <p>Substring filters become {@code LIKE} conditions with {@code \} as escape character.
 * Approximate filters are not supported.
 *
 * <p>A filter on a sub-attribute of a single-valued complex attribute ({@code name.givenName})
 * uses the column mapped to it; a filter on the complex attribute itself uses its {@code value}
 * sub-attribute. A leaf on an attribute held in a {@link JdbcChildTable} becomes
 * {@code EXISTS (SELECT 1 FROM child WHERE child.fk = main.key AND ...)}, one subquery per leaf;
 * an {@link SearchFilter.ElementMatch} becomes one subquery with the whole condition, so that all
 * of it must hold for the same element.
 */
public class SqlFilterTranslator implements FilterTranslator<SqlFragment> {

    private final JdbcTable table;
    private final Map<String, JdbcChildTable> children = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    /**
     * Creates a translator.
     *
     * @param table the table whose columns may be referenced
     */
    public SqlFilterTranslator(JdbcTable table) {
        this(table, List.of());
    }

    /**
     * Creates a translator for a table with child tables.
     *
     * @param table    the main table whose columns may be referenced
     * @param children the child tables of the main table
     */
    public SqlFilterTranslator(JdbcTable table, Collection<JdbcChildTable> children) {
        this.table = Objects.requireNonNull(table, "table");
        children.forEach(c -> this.children.put(c.attribute(), c));
    }

    @Override
    public SqlFragment and(List<SqlFragment> operands) {
        return SqlFragment.join(" AND ", operands);
    }

    @Override
    public SqlFragment or(List<SqlFragment> operands) {
        return SqlFragment.join(" OR ", operands);
    }

    @Override
    public SqlFragment not(SqlFragment operand) {
        return new SqlFragment("NOT (" + operand.sql() + ")", operand.parameters());
    }

    @Override
    public SqlFragment equalTo(String attribute, Object value) throws ConnectorException {
        return compare(attribute, "=", value);
    }

    @Override
    public SqlFragment notEqualTo(String attribute, Object value) throws ConnectorException {
        return compare(attribute, "<>", value);
    }

    @Override
    public SqlFragment greaterThan(String attribute, Object value) throws ConnectorException {
        return compare(attribute, ">", value);
    }

    @Override
    public SqlFragment lessThan(String attribute, Object value) throws ConnectorException {
        return compare(attribute, "<", value);
    }

    @Override
    public SqlFragment greaterOrEqual(String attribute, Object value) throws ConnectorException {
        return compare(attribute, ">=", value);
    }

    @Override
    public SqlFragment lessOrEqual(String attribute, Object value) throws ConnectorException {
        return compare(attribute, "<=", value);
    }

    @Override
    public SqlFragment present(String attribute) throws ConnectorException {
        JdbcChildTable child = child(attribute);
        if (child != null) {
            String sub = subAttribute(attribute);
            return exists(child, sub == null ? null
                    : SqlFragment.of(childColumn(child, sub).quotedName() + " IS NOT NULL"));
        }
        List<JdbcColumn> subColumns = subColumns(attribute);
        if (table.findColumn(attribute).isEmpty() && !subColumns.isEmpty()) {
            return SqlFragment.join(" OR ", subColumns.stream()
                    .map(c -> SqlFragment.of(c.quotedName() + " IS NOT NULL")).toList());
        }
        return SqlFragment.of(column(attribute).quotedName() + " IS NOT NULL");
    }

    @Override
    public SqlFragment substring(String attribute, @Nullable String initial, List<String> any, @Nullable String fin)
            throws ConnectorException {
        StringBuilder pattern = new StringBuilder();
        if (initial != null) {
            pattern.append(escapeLike(initial));
        }
        pattern.append('%');
        for (String part : any) {
            pattern.append(escapeLike(part)).append('%');
        }
        if (fin != null) {
            pattern.append(escapeLike(fin));
        }
        JdbcChildTable child = child(attribute);
        if (child != null) {
            JdbcColumn column = childColumn(child, valueSub(attribute));
            return exists(child, SqlFragment.of(column.quotedName() + " LIKE ? ESCAPE '\\'", pattern.toString()));
        }
        return SqlFragment.of(column(attribute).quotedName() + " LIKE ? ESCAPE '\\'", pattern.toString());
    }

    @Override
    public SqlFragment elementMatch(String attribute, SearchFilter condition) throws ConnectorException {
        JdbcChildTable child = child(attribute);
        if (child == null) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST,
                    "attribute " + attribute + " is not a multi-valued attribute of " + table.objectType());
        }
        return exists(child, new SqlFilterTranslator(child.table()).translate(condition));
    }

    /**
     * Resolves an attribute to a column of the main table. A complex attribute without column
     * resolves to its {@code value} sub-attribute.
     *
     * @param attribute the attribute name
     * @return the column
     * @throws ConnectorException if the attribute is unknown
     */
    protected JdbcColumn column(String attribute) throws ConnectorException {
        var found = table.findColumn(attribute);
        if (found.isEmpty() && !subColumns(attribute).isEmpty()) {
            found = table.findColumn(attribute + ".value");
        }
        if (found.isPresent()) {
            return found.get();
        }
        return table.column(attribute);
    }

    private SqlFragment compare(String attribute, String operator, Object value) throws ConnectorException {
        JdbcChildTable child = child(attribute);
        if (child != null) {
            JdbcColumn column = childColumn(child, valueSub(attribute));
            return exists(child, comparison(column, operator, value));
        }
        return comparison(column(attribute), operator, value);
    }

    private static SqlFragment comparison(JdbcColumn column, String operator, Object value) throws ConnectorException {
        List<Object> params = new ArrayList<>(1);
        params.add(JdbcValues.toParameter(value, column));
        return new SqlFragment(column.quotedName() + " " + operator + " ?", params);
    }

    private SqlFragment exists(JdbcChildTable child, @Nullable SqlFragment condition) {
        String sql = "EXISTS (SELECT 1 FROM " + child.table().quotedName() + " WHERE "
                + child.table().quotedName() + "." + child.foreignKey().quotedName() + " = "
                + table.quotedName() + "." + table.keyColumn().quotedName();
        if (condition == null) {
            return SqlFragment.of(sql + ")");
        }
        return new SqlFragment(sql + " AND (" + condition.sql() + "))", condition.parameters());
    }

    private @Nullable JdbcChildTable child(String attribute) {
        if (children.isEmpty()) {
            return null;
        }
        JdbcChildTable child = children.get(attribute);
        if (child != null) {
            return child;
        }
        String[] split = AttributePath.split(attribute);
        return split == null ? null : children.get(split[0]);
    }

    private @Nullable String subAttribute(String attribute) {
        if (children.containsKey(attribute)) {
            return null;
        }
        String[] split = AttributePath.split(attribute);
        return split == null ? null : split[1];
    }

    private String valueSub(String attribute) {
        String sub = subAttribute(attribute);
        return sub == null ? "value" : sub;
    }

    private static JdbcColumn childColumn(JdbcChildTable child, String sub) throws ConnectorException {
        return child.table().findColumn(sub).filter(c -> !c.equals(child.foreignKey()))
                .orElseThrow(() -> new ConnectorException(ErrorCode.NO_SUCH_ATTRIBUTE,
                        "attribute " + child.attribute() + " has no sub-attribute " + sub));
    }

    private List<JdbcColumn> subColumns(String attribute) {
        String prefix = attribute.toLowerCase(Locale.ROOT) + ".";
        return table.columns().entrySet().stream()
                .filter(e -> e.getKey().startsWith(prefix))
                .map(Map.Entry::getValue)
                .toList();
    }

    /**
     * Escapes the {@code LIKE} wildcards {@code %} and {@code _} and the escape character {@code \}.
     *
     * @param value the literal value
     * @return the escaped value
     */
    public static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}