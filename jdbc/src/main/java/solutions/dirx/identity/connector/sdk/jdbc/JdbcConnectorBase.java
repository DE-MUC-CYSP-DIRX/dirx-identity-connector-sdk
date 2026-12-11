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
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.RetryableConnectorException;
import solutions.dirx.identity.connector.sdk.api.TestOp;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;

/**
 * The shared runtime of JDBC connectors: configuration of the connection, driver loading, one
 * lazily opened connection, statement preparation with timeout, the test operation and the mapping
 * of {@link SQLException}s with redaction of secrets. Subclasses add the operations on the target,
 * as {@link JdbcConnector} does with its table mapping.
 *
 * <p>This class does not synchronize; subclasses that may be called concurrently synchronize their
 * operations. It has no {@code ConnectorInfo} and registers nothing: a connector built on it
 * registers itself.
 *
 * <p>Configuration (besides the connection URL, user and password, see {@link #url},
 * {@link #user} and {@link #password}):
 * <table>
 * <caption>Configuration properties</caption>
 * <tr><th>Property</th><th>Default</th><th>Meaning</th></tr>
 * <tr><td>{@value #PROP_DRIVER}</td><td>(none)</td>
 *     <td>JDBC driver class to instantiate; without it, a driver registered as {@link Driver} service
 *     that accepts the URL is used, else {@link DriverManager}</td></tr>
 * <tr><td>{@value #PROP_QUERY_TIMEOUT}</td><td>0</td><td>statement timeout in seconds, 0 for none</td></tr>
 * <tr><td>{@value #PROP_TEST_QUERY}</td><td>(none)</td>
 *     <td>SQL query run by the test operation; without it, {@link Connection#isValid} is used</td></tr>
 * </table>
 * Further properties starting with {@value #PROP_DRIVER_PROPERTY_PREFIX} are passed to the driver (see
 * {@link #driverPropertyName}); secret ones are revealed only for the driver.
 *
 * @since 2.4.0
 */
public abstract class JdbcConnectorBase implements Connector, TestOp {

    /** Property: driver class name. */
    public static final String PROP_DRIVER = "jdbc.driver";
    /** Property: statement timeout in seconds. */
    public static final String PROP_QUERY_TIMEOUT = "jdbc.queryTimeout";
    /** Property: SQL query of the test operation. */
    public static final String PROP_TEST_QUERY = "jdbc.testQuery";
    /** Prefix of properties passed to the JDBC driver. */
    public static final String PROP_DRIVER_PROPERTY_PREFIX = "jdbc.property.";

    private static final int MIN_VALID_TIMEOUT = 10;

    private @Nullable ConnectorConfiguration configuration;
    private @Nullable Connection connection;
    private @Nullable Driver driver;
    private int queryTimeout;
    private @Nullable String testQuery;
    private @Nullable String user;
    private @Nullable SecretValue password;
    private Map<String, String> driverProperties = Map.of();
    private Map<String, SecretValue> secretDriverProperties = Map.of();

    /** Creates the connector. */
    protected JdbcConnectorBase() {
    }

    /**
     * Reads the connection configuration and loads the driver class of {@value #PROP_DRIVER}. Closes
     * an open connection. Subclasses that override this method call it first.
     *
     * @param context the context
     * @throws ConnectorException {@link ErrorCode#CONFIGURATION} for invalid properties or a driver
     *                            class that cannot be loaded
     */
    @Override
    public void init(ConnectorContext context) throws ConnectorException {
        closeConnection();
        driver = null;
        ConnectorConfiguration config = context.configuration();
        configuration = config;
        int timeout;
        try {
            timeout = config.getInt(PROP_QUERY_TIMEOUT, 0);
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, e.getMessage(), e);
        }
        if (timeout < 0) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_QUERY_TIMEOUT + " must be >= 0");
        }
        queryTimeout = timeout;
        testQuery = config.get(PROP_TEST_QUERY).filter(s -> !s.isBlank()).orElse(null);
        user = user(config).orElse(null);
        password = password(config).orElse(null);
        Map<String, String> plain = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, SecretValue> secret = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String name : config.names()) {
            String key = driverPropertyName(name);
            if (key == null || key.isEmpty()) {
                continue;
            }
            Optional<String> value = config.get(name);
            if (value.isPresent()) {
                plain.put(key, value.get());
            } else {
                config.getSecret(name).ifPresent(v -> secret.put(key, v));
            }
        }
        driverProperties = plain;
        secretDriverProperties = secret;
        String driverClass = config.get(PROP_DRIVER).map(String::strip).filter(s -> !s.isEmpty()).orElse(null);
        driver = driverClass == null ? null : loadDriver(driverClass);
    }

    /** {@return the configuration passed to {@link #init}} */
    protected ConnectorConfiguration configuration() {
        return configuration;
    }

    /**
     * Returns the JDBC URL. The default implementation returns the connection URL.
     *
     * @param config the configuration
     * @return the URL
     * @throws ConnectorException {@link ErrorCode#CONFIGURATION} if there is no URL
     */
    protected String url(ConnectorConfiguration config) throws ConnectorException {
        return config.connection().urlValue().orElseThrow(
                () -> new ConnectorException(ErrorCode.CONFIGURATION, "the JDBC URL is required"));
    }

    /**
     * Returns the database user. The default implementation returns the user of the connection settings.
     *
     * @param config the configuration
     * @return the user, empty for none
     */
    protected Optional<String> user(ConnectorConfiguration config) {
        return config.connection().userValue();
    }

    /**
     * Returns the database password. The default implementation returns the password of the connection
     * settings.
     *
     * @param config the configuration
     * @return the password, empty for none
     */
    protected Optional<SecretValue> password(ConnectorConfiguration config) {
        return config.connection().passwordValue();
    }

    /**
     * Returns the name of the driver property that a configuration property sets. The default
     * implementation strips {@value #PROP_DRIVER_PROPERTY_PREFIX}.
     *
     * @param name the name of a configuration property
     * @return the driver property name, or {@code null} if the property is not passed to the driver
     */
    protected @Nullable String driverPropertyName(String name) {
        return name.startsWith(PROP_DRIVER_PROPERTY_PREFIX) ? name.substring(PROP_DRIVER_PROPERTY_PREFIX.length())
                : null;
    }

    /**
     * Opens a new database connection with the URL, user, password and driver properties. It uses the
     * driver of {@value #PROP_DRIVER} if set, else the first driver registered as {@link Driver} service
     * that accepts the URL, else {@link DriverManager}. Override it to use a {@code DataSource}.
     *
     * @return the connection
     * @throws SQLException       if connecting fails
     * @throws ConnectorException if the configuration is incomplete or the driver does not accept the URL
     */
    protected Connection openConnection() throws SQLException, ConnectorException {
        String url = url(initialized());
        Properties props = new Properties();
        driverProperties.forEach(props::setProperty);
        secretDriverProperties.forEach((k, v) -> props.setProperty(k, v.reveal()));
        if (user != null) {
            props.setProperty("user", user);
        }
        if (password != null) {
            props.setProperty("password", password.reveal());
        }
        Driver d = driver != null ? driver : serviceDriver(url);
        if (d == null) {
            return DriverManager.getConnection(url, props);
        }
        Connection c = d.connect(url, props);
        if (c == null) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    "the JDBC driver " + d.getClass().getName() + " does not accept the URL");
        }
        return c;
    }

    /**
     * Called after a new connection has been opened and set to auto-commit, before it is used. The
     * default implementation does nothing.
     *
     * @param c the connection
     * @throws SQLException       if preparing the connection fails; the connection is closed
     * @throws ConnectorException if preparing the connection fails; the connection is closed
     */
    protected void connected(Connection c) throws SQLException, ConnectorException {
    }

    /** Called when the connection has been closed or discarded. The default implementation does nothing. */
    protected void disconnected() {
    }

    /**
     * Returns the open connection, connecting if necessary. A failed login is reported as
     * {@link ErrorCode#INVALID_CREDENTIALS}, any other connection failure as retryable
     * {@link ErrorCode#CONNECTION_FAILED}.
     *
     * @return the connection
     * @throws ConnectorException if connecting fails
     */
    protected Connection connection() throws ConnectorException {
        Connection c = connection;
        if (c != null) {
            try {
                if (!c.isClosed()) {
                    return c;
                }
            } catch (SQLException e) {
                // reconnect below
            }
            closeConnection();
        }
        initialized();
        try {
            c = openConnection();
        } catch (SQLException e) {
            throw connectFailure(e);
        }
        try {
            c.setAutoCommit(true);
            connected(c);
        } catch (SQLException e) {
            discard(c);
            throw connectFailure(e);
        } catch (ConnectorException | RuntimeException e) {
            discard(c);
            throw e;
        }
        connection = c;
        return c;
    }

    /** Closes the connection, if any; the next operation opens a new one. */
    protected void closeConnection() {
        Connection c = connection;
        connection = null;
        if (c != null) {
            try {
                c.close();
            } catch (SQLException e) {
                // ignore, the connection is discarded anyway
            }
            disconnected();
        }
    }

    @Override
    public void close() {
        closeConnection();
    }

    /**
     * Runs {@value #PROP_TEST_QUERY}, or validates the connection with {@link Connection#isValid} if it is
     * not set.
     *
     * @throws ConnectorException retryable {@link ErrorCode#CONNECTION_FAILED} if the connection is not
     *                            valid, or the mapped failure of the test query
     */
    @Override
    public void test() throws ConnectorException {
        try {
            Connection c = connection();
            if (testQuery == null) {
                if (!c.isValid(Math.max(queryTimeout, MIN_VALID_TIMEOUT))) {
                    closeConnection();
                    throw new RetryableConnectorException(ErrorCode.CONNECTION_FAILED,
                            "the database connection is not valid");
                }
            } else {
                try (Statement st = c.createStatement()) {
                    timeout(st);
                    st.execute(testQuery);
                }
            }
        } catch (SQLException e) {
            throw failure("test", e);
        }
    }

    /** {@return the statement timeout in seconds, 0 for none} */
    protected int queryTimeout() {
        return queryTimeout;
    }

    /**
     * Prepares a statement on {@link #connection()}, sets the timeout and binds its parameters with
     * {@link #bind}.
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
            timeout(ps);
            for (int i = 0; i < params.size(); i++) {
                bind(ps, i + 1, params.get(i));
            }
            return ps;
        } catch (SQLException | ConnectorException | RuntimeException e) {
            ps.close();
            throw e;
        }
    }

    /**
     * Binds a parameter. The default implementation calls {@link PreparedStatement#setObject(int, Object)}.
     *
     * @param ps    the statement
     * @param index the parameter index, starting at 1
     * @param value the value
     * @throws SQLException       if binding fails
     * @throws ConnectorException if the value is invalid
     */
    protected void bind(PreparedStatement ps, int index, Object value) throws SQLException, ConnectorException {
        ps.setObject(index, value);
    }

    /**
     * Sets the statement timeout if one is configured.
     *
     * @param statement the statement
     * @throws SQLException if setting the timeout fails
     */
    protected void timeout(Statement statement) throws SQLException {
        if (queryTimeout > 0) {
            statement.setQueryTimeout(queryTimeout);
        }
    }

    /**
     * Returns the secret values of the configuration that must not appear in messages: the password
     * and the secret driver properties.
     *
     * @return the secrets
     */
    protected Collection<String> secrets() {
        List<String> result = new ArrayList<>();
        if (password != null) {
            result.add(password.reveal());
        }
        secretDriverProperties.values().forEach(v -> result.add(v.reveal()));
        return result;
    }

    /**
     * Maps an exception and closes the connection if it is broken.
     *
     * @param context a description of the operation
     * @param e       the exception
     * @return the connector exception
     */
    protected ConnectorException failure(String context, SQLException e) {
        return failure(context, e, List.of());
    }

    /**
     * Maps an exception with {@link #mapError}, redacting the {@link #secrets()} and further secrets,
     * for example secret values of the request, and closes the connection if it is broken.
     *
     * @param context      a description of the operation
     * @param e            the exception
     * @param extraSecrets further secret values to redact
     * @return the connector exception
     */
    protected ConnectorException failure(String context, SQLException e, Collection<String> extraSecrets) {
        List<String> all = new ArrayList<>(extraSecrets);
        all.addAll(secrets());
        ConnectorException mapped = mapError(context, e, all);
        if (SqlErrorMapper.isConnectionFailure(e)) {
            closeConnection();
        }
        return mapped;
    }

    /**
     * Maps an exception. The default implementation uses {@link SqlErrorMapper#map(String, SQLException,
     * Collection)}; override it to change the error codes of a target.
     *
     * @param context a description of the operation
     * @param e       the exception
     * @param secrets the secret values to redact
     * @return the connector exception
     */
    protected ConnectorException mapError(String context, SQLException e, Collection<String> secrets) {
        return SqlErrorMapper.map(context, e, secrets);
    }

    private ConnectorConfiguration initialized() throws ConnectorException {
        ConnectorConfiguration config = configuration;
        if (config == null) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, "the connector is not initialized");
        }
        return config;
    }

    private ConnectorException connectFailure(SQLException e) {
        ConnectorException mapped = mapError("connect", e, secrets());
        if (mapped.getErrorCode() == ErrorCode.INVALID_CREDENTIALS
                || (mapped.getErrorCode() == ErrorCode.CONNECTION_FAILED && mapped instanceof RetryableConnectorException)) {
            return mapped;
        }
        return new RetryableConnectorException(ErrorCode.CONNECTION_FAILED, mapped.getMessage(), mapped.getCause());
    }

    private void discard(Connection c) {
        try {
            c.close();
        } catch (SQLException e) {
            // the original failure is reported
        }
        disconnected();
    }

    private Driver loadDriver(String className) throws ConnectorException {
        try {
            Class<?> type = Class.forName(className, true, getClass().getClassLoader());
            return type.asSubclass(Driver.class).getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | ClassCastException | LinkageError e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, "cannot load the JDBC driver " + className, e);
        }
    }

    private @Nullable Driver serviceDriver(String url) throws SQLException {
        try {
            for (Driver d : ServiceLoader.load(Driver.class, getClass().getClassLoader())) {
                if (d.acceptsURL(url)) {
                    return d;
                }
            }
        } catch (ServiceConfigurationError e) {
            // a broken driver registration; fall back to DriverManager
        }
        return null;
    }
}
