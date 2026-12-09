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

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateOp;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.CreateResult;
import solutions.dirx.identity.connector.sdk.api.DeleteOp;
import solutions.dirx.identity.connector.sdk.api.DeleteRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.ResultHandler;
import solutions.dirx.identity.connector.sdk.api.SchemaOp;
import solutions.dirx.identity.connector.sdk.api.SearchOp;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.SearchResult;
import solutions.dirx.identity.connector.sdk.api.TestOp;
import solutions.dirx.identity.connector.sdk.api.UpdateOp;
import solutions.dirx.identity.connector.sdk.api.UpdateRequest;
import solutions.dirx.identity.connector.sdk.api.UpdateResult;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.AttributeProjection;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;
import solutions.dirx.identity.connector.sdk.api.spi.ConnectorInfo;

/**
 * A generic connector for relational databases that maps each object type to one table. It can
 * be used as is or subclassed, e.g. to obtain connections from a pool.
 *
 * <p>Each row is an object; its identifier is the value of the key column and every other column
 * is a single-valued attribute named like the column (names are matched ignoring case). Values are
 * converted to the column type (see {@link JdbcValues}). Filters are translated to parameterized
 * SQL with {@link SqlFilterTranslator}, and paging uses
 * {@code OFFSET ... ROWS FETCH NEXT ... ROWS ONLY} (SQL:2008) ordered by the key column.
 *
 * <p>Modifications follow the rules of {@link Modification}: {@code ADD} and {@code REPLACE} set
 * the column, {@code REMOVE} sets it to {@code NULL} unconditionally. A selector
 * ({@code attr[value eq "x"]}) is rejected for single-valued columns with
 * {@link ErrorCode#INVALID_REQUEST}. Replacing the key column renames the object. Generated
 * columns are read-only.
 *
 * <p><b>Structured attributes.</b> Two optional properties map complex and multi-valued
 * attributes:
 * <ul>
 * <li>{@value #PROP_ATTRIBUTE_COLUMNS}: {@code User.name.givenName=given_name} maps a column of the
 *     main table to a sub-attribute of the single-valued complex attribute {@code name};
 *     {@code User.displayName=display_name} renames a simple attribute and
 *     {@code User.emails.value=address} a column of a child table.</li>
 * <li>{@value #PROP_CHILD_TABLES}: {@code User.emails=user_email:user_id} maps the multi-valued
 *     complex attribute {@code emails} to the table {@code user_email} with the foreign key column
 *     {@code user_id}, one row per element; its other columns (except generated ones) are the
 *     sub-attributes. {@code User.roles=user_role:user_id:scalar} maps a multi-valued scalar
 *     attribute; such a table must have exactly one value column.</li>
 * </ul>
 * Filters on child attributes become {@code EXISTS} subqueries. Each create, update and delete
 * runs in one transaction; a modification with a selector that matches no element fails with
 * {@link ErrorCode#NO_SUCH_ATTRIBUTE} and rolls back the update. Setting {@code primary} to
 * {@code true} in an element of a child table with a boolean {@code primary} column sets it to
 * {@code false} in the other elements. Deleting an object deletes its child rows first. Renaming
 * an object with child rows requires a foreign key with {@code ON UPDATE CASCADE}.
 *
 * <p>Configuration (besides the connection URL, which is the JDBC URL, user and password):
 * <table>
 * <caption>Configuration properties</caption>
 * <tr><th>Property</th><th>Default</th><th>Meaning</th></tr>
 * <tr><td>{@value #PROP_TABLES}</td><td>(required)</td>
 *     <td>multi-valued {@code objectType=table} mappings; tables may be schema qualified</td></tr>
 * <tr><td>{@value #PROP_KEY_COLUMNS}</td><td>primary key</td>
 *     <td>multi-valued {@code objectType=column} mappings for tables without single-column primary key</td></tr>
 * <tr><td>{@value #PROP_ATTRIBUTE_COLUMNS}</td><td>(none)</td>
 *     <td>multi-valued {@code objectType.attribute[.sub]=column} mappings, see above</td></tr>
 * <tr><td>{@value #PROP_CHILD_TABLES}</td><td>(none)</td>
 *     <td>multi-valued {@code objectType.attribute=table:foreignKey[:scalar]} mappings, see above</td></tr>
 * <tr><td>{@value #PROP_DRIVER}</td><td>(none)</td>
 *     <td>JDBC driver class to load, only needed for drivers that do not register themselves</td></tr>
 * <tr><td>{@value #PROP_QUERY_TIMEOUT}</td><td>0</td><td>statement timeout in seconds, 0 for none</td></tr>
 * <tr><td>{@value #PROP_TEST_QUERY}</td><td>(none)</td>
 *     <td>SQL query run by the test operation; without it, {@link Connection#isValid} is used</td></tr>
 * <tr><td>{@value #PROP_PAGING}</td><td>{@code offset-fetch}</td>
 *     <td>{@code offset-fetch} for SQL:2008 paging or {@code limit-offset} (MySQL, MariaDB, SQLite)</td></tr>
 * </table>
 * Further properties starting with {@value #PROP_DRIVER_PROPERTY_PREFIX} are passed to the driver.
 */
@ConnectorInfo(name = "jdbc", displayName = "Database (JDBC)",
        description = "Generic table-based connector for relational databases")
public class JdbcConnector implements Connector, TestOp, SchemaOp, CreateOp, SearchOp, UpdateOp, DeleteOp {

    /** Property: object type to table mappings. */
    public static final String PROP_TABLES = "jdbc.tables";
    /** Property: object type to key column mappings. */
    public static final String PROP_KEY_COLUMNS = "jdbc.keyColumns";
    /** Property: attribute (or sub-attribute) to column mappings. */
    public static final String PROP_ATTRIBUTE_COLUMNS = "jdbc.attributeColumns";
    /** Property: multi-valued attribute to child table mappings. */
    public static final String PROP_CHILD_TABLES = "jdbc.childTables";
    /** Property: driver class name. */
    public static final String PROP_DRIVER = "jdbc.driver";
    /** Property: statement timeout in seconds. */
    public static final String PROP_QUERY_TIMEOUT = "jdbc.queryTimeout";
    /** Property: SQL query of the test operation. */
    public static final String PROP_TEST_QUERY = "jdbc.testQuery";
    /** Property: paging syntax. */
    public static final String PROP_PAGING = "jdbc.paging";
    /** Prefix of properties passed to the JDBC driver. */
    public static final String PROP_DRIVER_PROPERTY_PREFIX = "jdbc.property.";

    private static final int BATCH_SIZE = 500;

    private @Nullable ConnectorConfiguration configuration;
    private @Nullable Connection connection;
    private final Map<String, String> tableNames = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, String> keyColumns = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, Map<String, String>> attributeColumns = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, Map<String, ChildSpec>> childSpecs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, JdbcTable> tables = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, List<JdbcChildTable>> children = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private int queryTimeout;
    private boolean limitOffset;

    private record ChildSpec(String attribute, String table, String foreignKey, boolean scalar) { }

    @FunctionalInterface
    private interface ChildWork {
        void run(Object key) throws ConnectorException, SQLException;
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        @Nullable T run() throws ConnectorException, SQLException;
    }

    /** Creates the connector. */
    public JdbcConnector() {
    }

    @Override
    public void init(ConnectorContext context) throws ConnectorException {
        configuration = context.configuration();
        tableNames.putAll(mappings(PROP_TABLES));
        keyColumns.putAll(mappings(PROP_KEY_COLUMNS));
        if (tableNames.isEmpty()) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_TABLES + " is required");
        }
        parseStructuredMappings();
        try {
            queryTimeout = configuration.getInt(PROP_QUERY_TIMEOUT, 0);
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, e.getMessage(), e);
        }
        if (queryTimeout < 0) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_QUERY_TIMEOUT + " must be >= 0");
        }
        String paging = configuration.get(PROP_PAGING).orElse("offset-fetch");
        switch (paging) {
            case "offset-fetch" -> limitOffset = false;
            case "limit-offset" -> limitOffset = true;
            default -> throw new ConnectorException(ErrorCode.CONFIGURATION, "unsupported " + PROP_PAGING + ": " + paging);
        }
        String driver = configuration.get(PROP_DRIVER).orElse(null);
        if (driver != null) {
            try {
                Class.forName(driver, true, getClass().getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new ConnectorException(ErrorCode.CONFIGURATION, "JDBC driver " + driver + " not found", e);
            }
        }
    }

    @Override
    public void close() {
        closeConnection();
        tables.clear();
        children.clear();
    }

    /** {@return the configuration passed to {@link #init}} */
    protected ConnectorConfiguration configuration() {
        return configuration;
    }

    /**
     * Opens a new database connection. The default implementation uses {@link DriverManager} with
     * the connection URL, user, password and the driver properties of the configuration. Override it
     * to use a {@code DataSource}.
     *
     * @return the connection
     * @throws SQLException       if connecting fails
     * @throws ConnectorException if the configuration is incomplete
     */
    protected Connection openConnection() throws SQLException, ConnectorException {
        ConnectionSettings settings = configuration.connection();
        String url = settings.urlValue().orElseThrow(
                () -> new ConnectorException(ErrorCode.CONFIGURATION, "the JDBC URL is required"));
        Properties props = new Properties();
        for (String name : configuration.names()) {
            if (name.startsWith(PROP_DRIVER_PROPERTY_PREFIX)) {
                configuration.get(name).ifPresent(v -> props.setProperty(name.substring(PROP_DRIVER_PROPERTY_PREFIX.length()), v));
            }
        }
        settings.userValue().ifPresent(u -> props.setProperty("user", u));
        settings.passwordValue().ifPresent(p -> props.setProperty("password", p.reveal()));
        return DriverManager.getConnection(url, props);
    }

    /**
     * Returns the open connection, connecting if necessary.
     *
     * @return the connection
     * @throws ConnectorException if connecting fails
     */
    protected Connection connection() throws ConnectorException {
        try {
            if (connection == null || connection.isClosed()) {
                connection = openConnection();
                connection.setAutoCommit(true);
            }
            return connection;
        } catch (SQLException e) {
            closeConnection();
            throw SqlErrorMapper.map("connect", e);
        }
    }

    /**
     * Returns the description of the table of an object type.
     *
     * @param objectType the object type
     * @return the table description
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for unknown object types, or if
     *                            reading the metadata fails
     */
    protected JdbcTable table(@Nullable String objectType) throws ConnectorException {
        if (objectType == null || objectType.isBlank()) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "objectType is required");
        }
        JdbcTable table = tables.get(objectType);
        if (table == null) {
            String name = tableNames.get(objectType);
            if (name == null) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST, "unsupported object type " + objectType);
            }
            List<JdbcChildTable> childList = new ArrayList<>();
            try {
                table = renameColumns(JdbcTable.load(connection(), objectType, name, keyColumns.get(objectType)));
                for (ChildSpec spec : childSpecs.getOrDefault(objectType, Map.of()).values()) {
                    childList.add(loadChild(objectType, spec));
                }
            } catch (SQLException e) {
                throw failure("read metadata of " + name, e);
            }
            tables.put(objectType, table);
            children.put(objectType, List.copyOf(childList));
        }
        return table;
    }

    @Override
    public void test() throws ConnectorException {
        String query = configuration.get(PROP_TEST_QUERY).orElse(null);
        try {
            if (query == null) {
                if (!connection().isValid(Math.max(queryTimeout, 10))) {
                    closeConnection();
                    throw new ConnectorException(ErrorCode.CONNECTION_FAILED, "the database connection is not valid");
                }
            } else {
                try (Statement st = connection().createStatement()) {
                    st.setQueryTimeout(queryTimeout);
                    st.execute(query);
                }
            }
            for (String objectType : tableNames.keySet()) {
                table(objectType);
            }
        } catch (SQLException e) {
            throw failure("test", e);
        }
    }

    /**
     * Returns the child tables of an object type ({@value #PROP_CHILD_TABLES}).
     *
     * @param objectType the object type
     * @return the child tables, empty if there are none
     * @throws ConnectorException as {@link #table(String)}
     */
    protected List<JdbcChildTable> childTables(String objectType) throws ConnectorException {
        table(objectType);
        return children.getOrDefault(objectType, List.of());
    }

    @Override
    public Schema schema() throws ConnectorException {
        List<ObjectClassInfo> classes = new ArrayList<>();
        for (String objectType : tableNames.keySet()) {
            JdbcTable table = table(objectType);
            List<@Nullable AttributeInfo> attributes = new ArrayList<>();
            Map<String, List<AttributeInfo>> complex = new LinkedHashMap<>();
            Map<String, Integer> complexPositions = new HashMap<>();
            for (JdbcColumn column : table.columns().values()) {
                AttributeInfo info = AttributeInfo.of(column.attributeName(), attributeType(column));
                if (column.generated()) {
                    info = info.asReadOnly();
                } else if (column.equals(table.keyColumn()) || (!column.nullable() && !column.hasDefault())) {
                    info = info.asRequired();
                }
                String[] split = dotted(column.attributeName());
                if (split != null) {
                    String parent = split[0];
                    if (!complexPositions.containsKey(parent.toLowerCase(Locale.ROOT))) {
                        complexPositions.put(parent.toLowerCase(Locale.ROOT), attributes.size());
                        attributes.add(null);
                    }
                    complex.computeIfAbsent(parent, k -> new ArrayList<>()).add(info.withName(split[1]));
                } else {
                    attributes.add(info);
                }
            }
            complex.forEach((parent, subs) -> attributes.set(complexPositions.get(parent.toLowerCase(Locale.ROOT)),
                    AttributeInfo.complex(parent, subs.toArray(AttributeInfo[]::new))));
            List<AttributeInfo> result = new ArrayList<>();
            attributes.forEach(a -> result.add(java.util.Objects.requireNonNull(a)));
            for (JdbcChildTable child : childTables(objectType)) {
                List<JdbcColumn> valueColumns = child.valueColumns();
                if (child.scalar()) {
                    result.add(AttributeInfo.of(child.attribute(), attributeType(valueColumns.getFirst()))
                            .asMultiValued());
                } else {
                    result.add(AttributeInfo.complex(child.attribute(), valueColumns.stream()
                            .map(c -> AttributeInfo.of(c.attributeName(), attributeType(c)))
                            .toArray(AttributeInfo[]::new)).asMultiValued());
                }
            }
            classes.add(new ObjectClassInfo(objectType, result));
        }
        return new Schema(classes);
    }

    /**
     * Returns the attribute type of a column. The default implementation uses
     * {@link JdbcValues#attributeType(JdbcColumn)}.
     *
     * @param column the column
     * @return the attribute type
     */
    protected AttributeType attributeType(JdbcColumn column) {
        return JdbcValues.attributeType(column);
    }

    @Override
    public CreateResult create(CreateRequest request) throws ConnectorException {
        JdbcTable table = table(request.objectType());
        List<JdbcChildTable> kids = childTables(request.objectType());
        Map<JdbcColumn, Object> values = new LinkedHashMap<>();
        Object key = JdbcValues.toParameter(request.identifier().value(), table.keyColumn());
        values.put(table.keyColumn(), key);
        Map<JdbcChildTable, List<Map<JdbcColumn, @Nullable Object>>> childRows = new LinkedHashMap<>();
        for (Attribute attribute : request.attributes()) {
            JdbcChildTable child = child(kids, attribute.name());
            if (child != null) {
                childRows.computeIfAbsent(child, k -> new ArrayList<>()).addAll(rows(child, attribute.values()));
                continue;
            }
            if (isComplex(table, attribute.name())) {
                Object value = single(attribute.name(), attribute.values(), ErrorCode.SCHEMA_VIOLATION);
                for (Map.Entry<JdbcColumn, @Nullable Object> e : complexColumns(table, attribute.name(), value).entrySet()) {
                    if (e.getValue() != null) {
                        values.put(e.getKey(), e.getValue());
                    }
                }
                continue;
            }
            JdbcColumn column = table.column(attribute.name());
            if (column.equals(table.keyColumn())) {
                continue;
            }
            Object value = JdbcValues.toParameter(
                    single(attribute.name(), attribute.values(), ErrorCode.SCHEMA_VIOLATION), column);
            if (value != null) {
                values.put(column, value);
            }
        }
        StringBuilder sql = new StringBuilder("INSERT INTO ").append(table.quotedName()).append(" (");
        StringBuilder marks = new StringBuilder();
        List<Object> params = new ArrayList<>();
        for (Map.Entry<JdbcColumn, Object> e : values.entrySet()) {
            if (!params.isEmpty()) {
                sql.append(", ");
                marks.append(", ");
            }
            sql.append(e.getKey().quotedName());
            marks.append('?');
            params.add(e.getValue());
        }
        sql.append(") VALUES (").append(marks).append(')');
        String context = "create " + request.identifier().value();
        inTransaction(context, () -> {
            execute(context, new SqlFragment(sql.toString(), params));
            for (Map.Entry<JdbcChildTable, List<Map<JdbcColumn, @Nullable Object>>> e : childRows.entrySet()) {
                for (Map<JdbcColumn, @Nullable Object> row : new LinkedHashSet<>(e.getValue())) {
                    insert(e.getKey(), key, row);
                }
            }
            return null;
        });
        return CreateResult.of(request.identifier());
    }

    @Override
    public SearchResult search(SearchRequest request, ResultHandler handler) throws ConnectorException {
        JdbcTable table = table(request.objectType());
        List<JdbcChildTable> kids = childTables(request.objectType());
        List<JdbcColumn> selected = new ArrayList<>();
        selected.add(table.keyColumn());
        for (JdbcColumn column : table.columns().values()) {
            if (!column.equals(table.keyColumn()) && request.isRequested(topName(column.attributeName()))) {
                selected.add(column);
            }
        }
        List<JdbcChildTable> requestedKids = kids.stream().filter(k -> request.isRequested(k.attribute())).toList();
        List<SqlFragment> conditions = new ArrayList<>();
        if (request.base() != null && request.scope() == SearchScope.OBJECT) {
            conditions.add(SqlFragment.of(table.keyColumn().quotedName() + " = ?",
                    JdbcValues.toParameter(request.base().value(), table.keyColumn())));
        }
        if (request.filter() != null) {
            conditions.add(new SqlFilterTranslator(table, kids).translate(request.filter()));
        }
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < selected.size(); i++) {
            sql.append(i == 0 ? "" : ", ").append(selected.get(i).quotedName());
        }
        sql.append(" FROM ").append(table.quotedName());
        List<Object> params = new ArrayList<>();
        if (!conditions.isEmpty()) {
            SqlFragment where = SqlFragment.join(" AND ", conditions);
            sql.append(" WHERE ").append(where.sql());
            params.addAll(where.parameters());
        }
        sql.append(" ORDER BY ").append(table.keyColumn().quotedName());
        int pageSize = request.pageSize();
        long offset = offset(request.pageCookie());
        if (pageSize > 0) {
            sql.append(' ').append(pagingClause(offset, pageSize + 1L));
        }
        String context = "search " + request.objectType();
        try (PreparedStatement ps = prepare(sql.toString(), params)) {
            try (ResultSet rs = ps.executeQuery()) {
                int count = 0;
                List<ConnectorObject> batch = new ArrayList<>();
                while (rs.next()) {
                    if (pageSize > 0 && count == pageSize) {
                        return deliver(request, table, requestedKids, batch, handler)
                                ? SearchResult.nextPage(Long.toString(offset + pageSize)) : SearchResult.done();
                    }
                    count++;
                    batch.add(toObject(request, selected, rs));
                    if (pageSize <= 0 && batch.size() >= BATCH_SIZE) {
                        if (!deliver(request, table, requestedKids, batch, handler)) {
                            return SearchResult.done();
                        }
                        batch.clear();
                    }
                }
                deliver(request, table, requestedKids, batch, handler);
            }
        } catch (SQLException e) {
            throw failure(context, e);
        }
        return SearchResult.done();
    }

    /**
     * Returns the paging clause appended to search statements.
     *
     * @param offset the number of rows to skip
     * @param limit  the maximum number of rows to return
     * @return the SQL clause
     */
    protected String pagingClause(long offset, long limit) {
        return limitOffset ? "LIMIT " + limit + " OFFSET " + offset
                : "OFFSET " + offset + " ROWS FETCH NEXT " + limit + " ROWS ONLY";
    }

    /**
     * Converts the current row to an object. Columns mapped to sub-attributes
     * ({@value #PROP_ATTRIBUTE_COLUMNS}) become a {@link ComplexValue}; child tables are read
     * separately.
     *
     * @param request the search request
     * @param columns the selected columns; the first one is the key column
     * @param rs      the result set positioned on the row
     * @return the object
     * @throws SQLException if reading fails
     */
    protected ConnectorObject toObject(SearchRequest request, List<JdbcColumn> columns, ResultSet rs)
            throws SQLException {
        Object key = JdbcValues.read(rs, 1);
        if (key == null) {
            throw new SQLException("key column " + columns.getFirst().columnName() + " is null");
        }
        Identifier id = Identifier.of(Attribute.asString(key));
        ConnectorObject.Builder builder = ConnectorObject.builder(request.objectType(), id);
        Map<String, List<Attribute>> complex = new LinkedHashMap<>();
        for (int i = 0; i < columns.size(); i++) {
            JdbcColumn column = columns.get(i);
            if (i == 0 && !request.isRequested(column.attributeName())) {
                continue;
            }
            Object value = i == 0 ? key : JdbcValues.read(rs, i + 1);
            if (value == null) {
                continue;
            }
            String[] split = dotted(column.attributeName());
            if (split != null) {
                complex.computeIfAbsent(split[0], k -> new ArrayList<>()).add(Attribute.of(split[1], value));
            } else {
                builder.attribute(column.attributeName(), value);
            }
        }
        complex.forEach((name, subs) -> builder.attribute(name, new ComplexValue(subs)));
        return builder.build();
    }

    private boolean deliver(SearchRequest request, JdbcTable table, List<JdbcChildTable> kids,
                            List<ConnectorObject> batch, ResultHandler handler)
            throws ConnectorException, SQLException {
        if (batch.isEmpty()) {
            return true;
        }
        List<Map<String, List<Object>>> childValues = new ArrayList<>();
        for (JdbcChildTable child : kids) {
            childValues.add(readChildValues(table, child, batch));
        }
        for (ConnectorObject object : batch) {
            List<Attribute> attributes = new ArrayList<>(object.attributes());
            for (int i = 0; i < kids.size(); i++) {
                List<Object> values = childValues.get(i).get(object.identifier().value());
                if (values != null && !values.isEmpty()) {
                    attributes.add(new Attribute(kids.get(i).attribute(), values));
                }
            }
            ConnectorObject full = new ConnectorObject(object.objectType(), object.identifier(), attributes);
            if (!handler.handle(AttributeProjection.project(full, request.attributesToGet()))) {
                return false;
            }
        }
        return true;
    }

    private Map<String, List<Object>> readChildValues(JdbcTable table, JdbcChildTable child,
                                                      List<ConnectorObject> batch)
            throws ConnectorException, SQLException {
        List<JdbcColumn> valueColumns = child.valueColumns();
        StringBuilder sql = new StringBuilder("SELECT ").append(child.foreignKey().quotedName());
        valueColumns.forEach(c -> sql.append(", ").append(c.quotedName()));
        sql.append(" FROM ").append(child.table().quotedName()).append(" WHERE ")
                .append(child.foreignKey().quotedName()).append(" IN (");
        List<Object> params = new ArrayList<>();
        for (ConnectorObject object : batch) {
            sql.append(params.isEmpty() ? "?" : ", ?");
            params.add(JdbcValues.toParameter(object.identifier().value(), table.keyColumn()));
        }
        sql.append(')');
        Map<String, List<Object>> result = new HashMap<>();
        try (PreparedStatement ps = prepare(sql.toString(), params); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Object fk = JdbcValues.read(rs, 1);
                Object value;
                if (child.scalar()) {
                    value = JdbcValues.read(rs, 2);
                } else {
                    List<Attribute> subs = new ArrayList<>();
                    for (int i = 0; i < valueColumns.size(); i++) {
                        Object sub = JdbcValues.read(rs, i + 2);
                        if (sub != null) {
                            subs.add(Attribute.of(valueColumns.get(i).attributeName(), sub));
                        }
                    }
                    value = subs.isEmpty() ? null : new ComplexValue(subs);
                }
                if (fk != null && value != null) {
                    result.computeIfAbsent(Attribute.asString(fk), k -> new ArrayList<>()).add(value);
                }
            }
        }
        return result;
    }

    @Override
    public UpdateResult update(UpdateRequest request) throws ConnectorException {
        JdbcTable table = table(request.objectType());
        List<JdbcChildTable> kids = childTables(request.objectType());
        Map<JdbcColumn, @Nullable Object> updates = new LinkedHashMap<>();
        List<ChildWork> childWork = new ArrayList<>();
        for (Modification m : request.modifications()) {
            AttributePath path = m.path();
            JdbcChildTable child = child(kids, path.attribute());
            if (child != null) {
                childWork.add(childOperation(child, m));
                continue;
            }
            if (path.hasSelector()) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST, "attribute " + path.attribute()
                        + " is single-valued; a selector is not allowed in " + path);
            }
            if (isComplex(table, path.attribute())) {
                if (path.hasSubAttribute()) {
                    setColumn(table, updates, subColumn(table, path.attribute(), path.subAttribute()), m);
                } else if (m.operation() == Modification.Operation.REMOVE) {
                    for (JdbcColumn column : subColumns(table, path.attribute())) {
                        setColumn(table, updates, column, m);
                    }
                } else {
                    Object value = single(path.toString(), m.values(), ErrorCode.INVALID_REQUEST);
                    for (Map.Entry<JdbcColumn, @Nullable Object> e
                            : complexColumns(table, path.attribute(), value).entrySet()) {
                        checkWritable(e.getKey());
                        updates.put(e.getKey(), e.getValue());
                    }
                }
                continue;
            }
            if (path.hasSubAttribute()) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST,
                        "attribute " + path.attribute() + " has no sub-attributes: " + path);
            }
            setColumn(table, updates, table.column(path.attribute()), m);
        }
        Object key = JdbcValues.toParameter(request.identifier().value(), table.keyColumn());
        String context = "update " + request.identifier().value();
        inTransaction(context, () -> {
            if ((!childWork.isEmpty() || updates.isEmpty()) && !exists(table, key)) {
                throw notFound(request.identifier());
            }
            for (ChildWork work : childWork) {
                work.run(key);
            }
            if (!updates.isEmpty()) {
                StringBuilder sql = new StringBuilder("UPDATE ").append(table.quotedName()).append(" SET ");
                List<Object> params = new ArrayList<>();
                boolean first = true;
                for (Map.Entry<JdbcColumn, @Nullable Object> e : updates.entrySet()) {
                    sql.append(first ? "" : ", ").append(e.getKey().quotedName());
                    first = false;
                    if (e.getValue() == null) {
                        sql.append(" = NULL");
                    } else {
                        sql.append(" = ?");
                        params.add(e.getValue());
                    }
                }
                sql.append(" WHERE ").append(table.keyColumn().quotedName()).append(" = ?");
                params.add(key);
                if (execute(context, new SqlFragment(sql.toString(), params)) == 0) {
                    throw notFound(request.identifier());
                }
            }
            return null;
        });
        Object newKey = updates.get(table.keyColumn());
        if (newKey != null && !Attribute.asString(newKey).equals(request.identifier().value())) {
            return UpdateResult.renamed(Identifier.of(Attribute.asString(newKey)));
        }
        return UpdateResult.unchanged();
    }

    @Override
    public void delete(DeleteRequest request) throws ConnectorException {
        JdbcTable table = table(request.objectType());
        List<JdbcChildTable> kids = childTables(request.objectType());
        Object key = JdbcValues.toParameter(request.identifier().value(), table.keyColumn());
        String context = "delete " + request.identifier().value();
        inTransaction(context, () -> {
            for (JdbcChildTable child : kids) {
                execute(context, SqlFragment.of("DELETE FROM " + child.table().quotedName() + " WHERE "
                        + child.foreignKey().quotedName() + " = ?", key));
            }
            SqlFragment sql = SqlFragment.of("DELETE FROM " + table.quotedName() + " WHERE "
                    + table.keyColumn().quotedName() + " = ?", key);
            if (execute(context, sql) == 0) {
                throw notFound(request.identifier());
            }
            return null;
        });
    }

    /**
     * Executes an update statement.
     *
     * @param context a description of the operation, used in error messages
     * @param sql     the statement
     * @return the update count
     * @throws ConnectorException if execution fails
     */
    protected int execute(String context, SqlFragment sql) throws ConnectorException {
        try (PreparedStatement ps = prepare(sql.sql(), sql.parameters())) {
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw failure(context, e);
        }
    }

    /**
     * Prepares a statement and binds its parameters.
     *
     * @param sql    the SQL
     * @param params the parameters
     * @return the statement
     * @throws SQLException       if preparing fails
     * @throws ConnectorException if connecting fails
     */
    protected PreparedStatement prepare(String sql, List<Object> params) throws SQLException, ConnectorException {
        PreparedStatement ps = connection().prepareStatement(sql);
        try {
            ps.setQueryTimeout(queryTimeout);
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            return ps;
        } catch (SQLException e) {
            ps.close();
            throw e;
        }
    }

    /**
     * Maps an exception and closes the connection if it is broken.
     *
     * @param context a description of the operation
     * @param e       the exception
     * @return the connector exception
     */
    protected ConnectorException failure(String context, SQLException e) {
        if (SqlErrorMapper.isConnectionFailure(e)) {
            closeConnection();
        }
        return SqlErrorMapper.map(context, e);
    }

    private <T> @Nullable T inTransaction(String context, SqlWork<T> work) throws ConnectorException {
        Connection c = connection();
        try {
            c.setAutoCommit(false);
        } catch (SQLException e) {
            throw failure(context, e);
        }
        boolean committed = false;
        try {
            T result = work.run();
            c.commit();
            committed = true;
            return result;
        } catch (SQLException e) {
            throw failure(context, e);
        } finally {
            if (!committed) {
                try {
                    c.rollback();
                } catch (SQLException e) {
                    // the original failure is reported
                }
            }
            try {
                if (!c.isClosed()) {
                    c.setAutoCommit(true);
                }
            } catch (SQLException e) {
                closeConnection();
            }
        }
    }

    private boolean exists(JdbcTable table, Object key) throws ConnectorException, SQLException {
        SqlFragment exists = SqlFragment.of("SELECT 1 FROM " + table.quotedName() + " WHERE "
                + table.keyColumn().quotedName() + " = ?", key);
        try (PreparedStatement ps = prepare(exists.sql(), exists.parameters()); ResultSet rs = ps.executeQuery()) {
            return rs.next();
        }
    }

    private static void setColumn(JdbcTable table, Map<JdbcColumn, @Nullable Object> updates, JdbcColumn column,
                                  Modification m) throws ConnectorException {
        checkWritable(column);
        if (m.operation() == Modification.Operation.REMOVE) {
            if (column.equals(table.keyColumn())) {
                throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION, "the key column cannot be removed");
            }
            updates.put(column, null);
        } else {
            updates.put(column, JdbcValues.toParameter(
                    single(m.path().toString(), m.values(), ErrorCode.INVALID_REQUEST), column));
        }
    }

    private static void checkWritable(JdbcColumn column) throws ConnectorException {
        if (column.generated()) {
            throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION,
                    "attribute " + column.attributeName() + " is read-only");
        }
    }

    // ---- structured mapping

    private ChildWork childOperation(JdbcChildTable child, Modification m) throws ConnectorException {
        AttributePath path = m.path();
        String sub = path.subAttribute();
        SearchFilter selector = path.selector();
        if (sub != null && child.scalar()) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST,
                    "attribute " + child.attribute() + " has no sub-attributes: " + path);
        }
        if (sub != null && selector == null) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "a sub-attribute of the multi-valued attribute "
                    + child.attribute() + " needs a selector: " + path);
        }
        JdbcColumn subColumn = sub == null ? null : childColumn(child, sub);
        SqlFragment where = selector == null ? null : new SqlFilterTranslator(child.table()).translate(selector);
        if (m.operation() == Modification.Operation.REMOVE) {
            if (subColumn == null) {
                return key -> deleteRows(child, key, where);
            }
            Map<JdbcColumn, @Nullable Object> clear = new LinkedHashMap<>();
            clear.put(subColumn, null);
            SqlFragment empty = SqlFragment.join(" AND ", child.valueColumns().stream()
                    .map(c -> SqlFragment.of(c.quotedName() + " IS NULL")).toList());
            return key -> {
                update(child, key, clear, where);
                deleteRows(child, key, empty);
            };
        }
        if (where == null) {
            List<Map<JdbcColumn, @Nullable Object>> rows = rows(child, m.values());
            boolean replace = m.operation() == Modification.Operation.REPLACE;
            return key -> {
                if (replace) {
                    deleteRows(child, key, null);
                }
                List<Map<JdbcColumn, @Nullable Object>> added = new ArrayList<>();
                for (Map<JdbcColumn, @Nullable Object> row : new LinkedHashSet<>(rows)) {
                    if (replace || !contains(child, key, row)) {
                        added.add(row);
                    }
                }
                for (Map<JdbcColumn, @Nullable Object> row : added) {
                    if (!replace) {
                        resetPrimary(child, key, row, element(child, row));
                    }
                    insert(child, key, row);
                }
            };
        }
        if (child.scalar() && m.operation() == Modification.Operation.ADD) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST,
                    "ADD with a selector is not allowed for the multi-valued attribute " + child.attribute());
        }
        return setSelected(child, m, where, subColumn, m.operation() == Modification.Operation.REPLACE);
    }

    private ChildWork setSelected(JdbcChildTable child, Modification m, SqlFragment where,
                                  @Nullable JdbcColumn subColumn, boolean replaceAll) throws ConnectorException {
        Object value = single(m.path().toString(), m.values(), ErrorCode.INVALID_REQUEST);
        Map<JdbcColumn, @Nullable Object> set = new LinkedHashMap<>();
        if (subColumn != null) {
            set.put(subColumn, JdbcValues.toParameter(value, subColumn));
        } else {
            Map<JdbcColumn, @Nullable Object> row = rows(child, List.of(value)).getFirst();
            if (replaceAll) {
                for (JdbcColumn column : child.valueColumns()) {
                    set.put(column, row.get(column));
                }
            } else {
                set.putAll(row);
            }
        }
        return key -> {
            // reset first, so that updated elements no longer matching the selector keep primary=true;
            // a failing selector update rolls the reset back with the transaction
            resetPrimary(child, key, set, where);
            if (update(child, key, set, where) == 0) {
                throw new ConnectorException(ErrorCode.NO_SUCH_ATTRIBUTE,
                        "no value of " + child.attribute() + " matches " + m.path());
            }
        };
    }

    private int update(JdbcChildTable child, Object key, Map<JdbcColumn, @Nullable Object> set,
                       @Nullable SqlFragment where) throws ConnectorException {
        StringBuilder sql = new StringBuilder("UPDATE ").append(child.table().quotedName()).append(" SET ");
        List<Object> params = new ArrayList<>();
        boolean first = true;
        for (Map.Entry<JdbcColumn, @Nullable Object> e : set.entrySet()) {
            sql.append(first ? "" : ", ").append(e.getKey().quotedName());
            first = false;
            if (e.getValue() == null) {
                sql.append(" = NULL");
            } else {
                sql.append(" = ?");
                params.add(e.getValue());
            }
        }
        sql.append(" WHERE ").append(child.foreignKey().quotedName()).append(" = ?");
        params.add(key);
        if (where != null) {
            sql.append(" AND ").append(where.sql());
            params.addAll(where.parameters());
        }
        return execute("update " + child.attribute(), new SqlFragment(sql.toString(), params));
    }

    /**
     * Sets {@code primary=false} in the primary elements not matching {@code element} if {@code set} makes
     * {@code primary} true. The negation is null-safe: rows for which {@code element} is UNKNOWN are reset too.
     */
    private void resetPrimary(JdbcChildTable child, Object key, Map<JdbcColumn, @Nullable Object> set,
                              SqlFragment element) throws ConnectorException {
        JdbcColumn primary = child.scalar() ? null : child.valueColumns().stream()
                .filter(c -> c.attributeName().equalsIgnoreCase("primary") && c.isBoolean())
                .findFirst().orElse(null);
        if (primary != null && Boolean.TRUE.equals(set.get(primary))) {
            Map<JdbcColumn, @Nullable Object> reset = new LinkedHashMap<>();
            reset.put(primary, Boolean.FALSE);
            List<Object> params = new ArrayList<>();
            params.add(Boolean.TRUE);
            params.addAll(element.parameters());
            update(child, key, reset, new SqlFragment(
                    primary.quotedName() + " = ? AND CASE WHEN (" + element.sql() + ") THEN 1 ELSE 0 END = 0",
                    params));
        }
    }

    private void deleteRows(JdbcChildTable child, Object key, @Nullable SqlFragment where) throws ConnectorException {
        List<Object> params = new ArrayList<>();
        params.add(key);
        StringBuilder sql = new StringBuilder("DELETE FROM ").append(child.table().quotedName()).append(" WHERE ")
                .append(child.foreignKey().quotedName()).append(" = ?");
        if (where != null) {
            sql.append(" AND ").append(where.sql());
            params.addAll(where.parameters());
        }
        execute("update " + child.attribute(), new SqlFragment(sql.toString(), params));
    }

    /** Whether an element contains every non-null column of {@code row} (the subset match of ADD). */
    private boolean contains(JdbcChildTable child, Object key, Map<JdbcColumn, @Nullable Object> row)
            throws ConnectorException {
        List<Object> params = new ArrayList<>();
        params.add(key);
        StringBuilder sql = new StringBuilder("SELECT 1 FROM ").append(child.table().quotedName()).append(" WHERE ")
                .append(child.foreignKey().quotedName()).append(" = ?");
        for (Map.Entry<JdbcColumn, @Nullable Object> e : row.entrySet()) {
            if (e.getValue() != null) {
                sql.append(" AND ").append(e.getKey().quotedName()).append(" = ?");
                params.add(e.getValue());
            }
        }
        try (PreparedStatement ps = prepare(sql.toString(), params); ResultSet rs = ps.executeQuery()) {
            return rs.next();
        } catch (SQLException e) {
            throw failure("update " + child.attribute(), e);
        }
    }

    private void insert(JdbcChildTable child, Object key, Map<JdbcColumn, @Nullable Object> row)
            throws ConnectorException {
        StringBuilder sql = new StringBuilder("INSERT INTO ").append(child.table().quotedName()).append(" (")
                .append(child.foreignKey().quotedName());
        StringBuilder marks = new StringBuilder("?");
        List<Object> params = new ArrayList<>();
        params.add(key);
        for (Map.Entry<JdbcColumn, @Nullable Object> e : row.entrySet()) {
            if (e.getValue() != null) {
                sql.append(", ").append(e.getKey().quotedName());
                marks.append(", ?");
                params.add(e.getValue());
            }
        }
        sql.append(") VALUES (").append(marks).append(')');
        execute("update " + child.attribute(), new SqlFragment(sql.toString(), params));
    }

    /** The condition matching exactly one element; null-safe, so that it can be negated. */
    private static SqlFragment element(JdbcChildTable child, Map<JdbcColumn, @Nullable Object> row) {
        List<SqlFragment> parts = new ArrayList<>();
        for (JdbcColumn column : child.valueColumns()) {
            Object value = row.get(column);
            parts.add(value == null ? SqlFragment.of(column.quotedName() + " IS NULL")
                    : SqlFragment.of("(" + column.quotedName() + " IS NOT NULL AND " + column.quotedName() + " = ?)",
                            value));
        }
        return SqlFragment.join(" AND ", parts);
    }

    private List<Map<JdbcColumn, @Nullable Object>> rows(JdbcChildTable child, List<Object> values)
            throws ConnectorException {
        List<Map<JdbcColumn, @Nullable Object>> rows = new ArrayList<>();
        for (Object value : values) {
            Map<JdbcColumn, @Nullable Object> row = new LinkedHashMap<>();
            if (child.scalar()) {
                JdbcColumn column = child.valueColumns().getFirst();
                row.put(column, JdbcValues.toParameter(value, column));
            } else {
                ComplexValue element = value instanceof ComplexValue cv ? cv : ComplexValue.of("value", value);
                for (Attribute sub : element.attributes()) {
                    JdbcColumn column = childColumn(child, sub.name());
                    row.put(column, JdbcValues.toParameter(
                            single(child.attribute() + "." + sub.name(), sub.values(), ErrorCode.INVALID_REQUEST),
                            column));
                }
            }
            if (row.values().stream().anyMatch(java.util.Objects::nonNull)) {
                rows.add(row);
            }
        }
        return rows;
    }

    private static JdbcColumn childColumn(JdbcChildTable child, String sub) throws ConnectorException {
        return child.table().findColumn(sub).filter(c -> !c.equals(child.foreignKey()) && !c.generated())
                .orElseThrow(() -> new ConnectorException(ErrorCode.NO_SUCH_ATTRIBUTE,
                        "attribute " + child.attribute() + " has no sub-attribute " + sub));
    }

    private static @Nullable JdbcChildTable child(List<JdbcChildTable> kids, String attribute) {
        for (JdbcChildTable child : kids) {
            if (child.attribute().equalsIgnoreCase(attribute)) {
                return child;
            }
        }
        return null;
    }

    private static boolean isComplex(JdbcTable table, String attribute) {
        return table.findColumn(attribute).isEmpty() && !subColumns(table, attribute).isEmpty();
    }

    private static List<JdbcColumn> subColumns(JdbcTable table, String attribute) {
        String prefix = attribute.toLowerCase(Locale.ROOT) + ".";
        return table.columns().entrySet().stream()
                .filter(e -> e.getKey().startsWith(prefix))
                .map(Map.Entry::getValue)
                .toList();
    }

    private static JdbcColumn subColumn(JdbcTable table, String attribute, @Nullable String sub)
            throws ConnectorException {
        return table.findColumn(attribute + "." + sub).orElseThrow(() -> new ConnectorException(
                ErrorCode.NO_SUCH_ATTRIBUTE, "attribute " + attribute + " has no sub-attribute " + sub));
    }

    private static Map<JdbcColumn, @Nullable Object> complexColumns(JdbcTable table, String attribute,
                                                                     @Nullable Object value)
            throws ConnectorException {
        Map<JdbcColumn, @Nullable Object> result = new LinkedHashMap<>();
        if (value == null) {
            return result;
        }
        ComplexValue complex = value instanceof ComplexValue cv ? cv : ComplexValue.of("value", value);
        for (Attribute sub : complex.attributes()) {
            JdbcColumn column = subColumn(table, attribute, sub.name());
            result.put(column, JdbcValues.toParameter(
                    single(attribute + "." + sub.name(), sub.values(), ErrorCode.INVALID_REQUEST), column));
        }
        return result;
    }

    /** Splits {@code attr.sub}; {@code null} for names without sub-attribute. */
    private static String @Nullable [] dotted(String name) {
        String[] split = AttributePath.split(name);
        return split == null || split[1] == null ? null : split;
    }

    private static String topName(String attributeName) {
        String[] split = dotted(attributeName);
        return split == null ? attributeName : split[0];
    }

    // ---- configuration

    private void parseStructuredMappings() throws ConnectorException {
        for (Map.Entry<String, String> e : mappings(PROP_CHILD_TABLES).entrySet()) {
            String[] key = qualifiedKey(PROP_CHILD_TABLES, e.getKey());
            String[] parts = e.getValue().split(":", -1);
            boolean scalar = parts.length == 3 && parts[2].strip().equalsIgnoreCase("scalar");
            if (parts.length < 2 || parts.length > 3 || (parts.length == 3 && !scalar)
                    || parts[0].isBlank() || parts[1].isBlank() || key[1].contains(".")) {
                throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_CHILD_TABLES
                        + " entries must have the form objectType.attribute=table:foreignKey[:scalar]: " + e.getKey());
            }
            childSpecs.computeIfAbsent(key[0], k -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER))
                    .put(key[1], new ChildSpec(key[1], parts[0].strip(), parts[1].strip(), scalar));
        }
        for (Map.Entry<String, String> e : mappings(PROP_ATTRIBUTE_COLUMNS).entrySet()) {
            String[] key = qualifiedKey(PROP_ATTRIBUTE_COLUMNS, e.getKey());
            if (key[1].chars().filter(ch -> ch == '.').count() > 1) {
                throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_ATTRIBUTE_COLUMNS
                        + " entries must have the form objectType.attribute[.subAttribute]=column: " + e.getKey());
            }
            attributeColumns.computeIfAbsent(key[0], k -> new LinkedHashMap<>()).put(key[1], e.getValue());
        }
    }

    private String[] qualifiedKey(String property, String key) throws ConnectorException {
        int dot = key.indexOf('.');
        if (dot <= 0 || dot == key.length() - 1) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    property + " keys must have the form objectType.attribute: " + key);
        }
        String objectType = key.substring(0, dot);
        if (!tableNames.containsKey(objectType)) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    property + " refers to the unknown object type " + objectType);
        }
        return new String[] {objectType, key.substring(dot + 1)};
    }

    private JdbcTable renameColumns(JdbcTable table) throws ConnectorException {
        Map<String, String> renames = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, ChildSpec> specs = childSpecs.getOrDefault(table.objectType(), Map.of());
        for (Map.Entry<String, String> e : attributeColumns.getOrDefault(table.objectType(), Map.of()).entrySet()) {
            if (specs.containsKey(topName(e.getKey()))) {
                continue;
            }
            if (table.findColumn(e.getValue()).isEmpty()) {
                throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_ATTRIBUTE_COLUMNS + ": the table of "
                        + table.objectType() + " has no column " + e.getValue());
            }
            renames.put(e.getValue(), e.getKey());
        }
        if (renames.isEmpty()) {
            return table;
        }
        Map<String, JdbcColumn> columns = new LinkedHashMap<>();
        JdbcColumn key = table.keyColumn();
        for (JdbcColumn column : table.columns().values()) {
            String name = renames.get(column.columnName());
            JdbcColumn renamed = name == null ? column : column.withAttributeName(name);
            if (column.equals(table.keyColumn())) {
                if (dotted(renamed.attributeName()) != null) {
                    throw new ConnectorException(ErrorCode.CONFIGURATION,
                            "the key column of " + table.objectType() + " cannot be a sub-attribute");
                }
                key = renamed;
            }
            columns.put(renamed.attributeName().toLowerCase(Locale.ROOT), renamed);
        }
        return new JdbcTable(table.objectType(), table.quotedName(), key, columns);
    }

    private JdbcChildTable loadChild(String objectType, ChildSpec spec) throws SQLException, ConnectorException {
        JdbcTable raw = JdbcTable.load(connection(), objectType, spec.table(), spec.foreignKey());
        Map<String, String> renames = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        String prefix = spec.attribute().toLowerCase(Locale.ROOT) + ".";
        for (Map.Entry<String, String> e : attributeColumns.getOrDefault(objectType, Map.of()).entrySet()) {
            if (e.getKey().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                if (raw.findColumn(e.getValue()).isEmpty()) {
                    throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_ATTRIBUTE_COLUMNS + ": table "
                            + spec.table() + " has no column " + e.getValue());
                }
                renames.put(e.getValue(), e.getKey().substring(prefix.length()));
            }
        }
        List<JdbcColumn> valueColumns = new JdbcChildTable(spec.attribute(), raw, spec.scalar()).valueColumns();
        if (valueColumns.isEmpty() || (spec.scalar() && valueColumns.size() != 1)) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, "child table " + spec.table() + " of "
                    + objectType + "." + spec.attribute() + " must have "
                    + (spec.scalar() ? "exactly one value column" : "at least one value column")
                    + " besides the foreign key and generated columns, found " + valueColumns.size());
        }
        Map<String, JdbcColumn> columns = new LinkedHashMap<>();
        for (JdbcColumn column : raw.columns().values()) {
            String name = column.equals(raw.keyColumn()) || column.generated() ? null
                    : spec.scalar() ? "value" : renames.get(column.columnName());
            JdbcColumn renamed = name == null ? column : column.withAttributeName(name);
            columns.put(renamed.attributeName().toLowerCase(Locale.ROOT), renamed);
        }
        return new JdbcChildTable(spec.attribute(),
                new JdbcTable(objectType, raw.quotedName(), raw.keyColumn(), columns), spec.scalar());
    }

    private void closeConnection() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                // ignore, the connection is discarded anyway
            }
            connection = null;
        }
    }

    private Map<String, String> mappings(String property) throws ConnectorException {
        Map<String, String> result = new LinkedHashMap<>();
        for (String entry : configuration.getList(property)) {
            int eq = entry.indexOf('=');
            if (eq <= 0 || eq == entry.length() - 1) {
                throw new ConnectorException(ErrorCode.CONFIGURATION,
                        property + " entries must have the form objectType=name: " + entry);
            }
            String key = entry.substring(0, eq).strip();
            String value = entry.substring(eq + 1).strip();
            if (key.isEmpty() || value.isEmpty()) {
                throw new ConnectorException(ErrorCode.CONFIGURATION,
                        property + " entries must have the form objectType=name: " + entry);
            }
            result.put(key, value);
        }
        return result;
    }

    private static @Nullable Object single(String name, List<Object> values, ErrorCode code)
            throws ConnectorException {
        if (values.size() > 1) {
            throw new ConnectorException(code, "attribute " + name + " is single-valued");
        }
        return values.isEmpty() ? null : values.getFirst();
    }

    private static long offset(@Nullable String cookie) throws ConnectorException {
        if (cookie == null || cookie.isEmpty()) {
            return 0;
        }
        try {
            long offset = Long.parseLong(cookie);
            if (offset < 0) {
                throw new NumberFormatException();
            }
            return offset;
        } catch (NumberFormatException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "invalid page cookie " + cookie);
        }
    }

    private static ConnectorException notFound(Identifier identifier) {
        return new ConnectorException(ErrorCode.NOT_FOUND, "object " + identifier.value() + " not found");
    }
}
