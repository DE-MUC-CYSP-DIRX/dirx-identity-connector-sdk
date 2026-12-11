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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.RetryableConnectorException;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;

class JdbcConnectorBaseTest {

    @Test
    void subclassHooksAreUsed() throws Exception {
        String url = TestDatabase.create();
        HookConnector connector = new HookConnector();
        connector.init(ConnectorContext.of("hooks", MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().user("SA").password(SecretValue.of("")).build())
                .property("my.url", url.replace("jdbc:hsqldb:", RecordingDriver.PREFIX))
                .property(JdbcConnectorBase.PROP_DRIVER, RecordingDriver.class.getName())
                .property("drv_plain", "p1")
                .secret("drv_secret", "s1")
                .property(JdbcConnectorBase.PROP_DRIVER_PROPERTY_PREFIX + "ignored", "x")
                .build()));
        try {
            connector.test();
            assertEquals(1, connector.connects);
            Properties props = RecordingDriver.last;
            assertEquals("p1", props.getProperty("plain"));
            assertEquals("s1", props.getProperty("secret"));
            assertEquals("SA", props.getProperty("user"));
            assertFalse(props.containsKey("ignored"));
            ConnectorException e = assertThrows(ConnectorException.class, () -> connector.run("SELECT * FROM NOPE"));
            assertEquals(ErrorCode.NOT_FOUND, e.getErrorCode());
            assertTrue(e.getMessage().startsWith("run failed: "), e.getMessage());
        } finally {
            connector.close();
        }
        assertTrue(connector.disconnects >= 1);
    }

    @Test
    void disconnectHookRunsOnlyForDiscardedConnections() throws Exception {
        HookConnector connector = new HookConnector();
        ConnectorContext context = ConnectorContext.of("hooks",
                TestDatabase.configuration(TestDatabase.create()).build());
        connector.close();
        connector.init(context);
        connector.init(context);
        assertEquals(0, connector.disconnects);

        connector.test();
        assertEquals(1, connector.connects);
        connector.init(context);
        assertEquals(1, connector.disconnects);
        connector.close();
        assertEquals(1, connector.disconnects);

        connector.test();
        connector.close();
        connector.close();
        assertEquals(2, connector.connects);
        assertEquals(2, connector.disconnects);
    }

    @Test
    void failedConnectionSetupStillCallsDisconnectHook() throws Exception {
        int[] disconnects = {0};
        JdbcConnectorBase connector = new JdbcConnectorBase() {
            @Override
            protected void connected(Connection c) throws SQLException {
                throw new SQLException("setup failed");
            }

            @Override
            protected void disconnected() {
                disconnects[0]++;
            }
        };
        connector.init(ConnectorContext.of("hooks", TestDatabase.configuration(TestDatabase.create()).build()));
        assertThrows(ConnectorException.class, connector::test);
        assertEquals(1, disconnects[0]);
        connector.close();
        assertEquals(1, disconnects[0]);
    }

    @Test
    void driverMustAcceptTheUrl() throws ConnectorException {
        HookConnector connector = new HookConnector();
        connector.init(ConnectorContext.of("hooks", MapConnectorConfiguration.builder()
                .connection(ConnectionSettings.builder().url(TestDatabase.create()).build())
                .property(JdbcConnectorBase.PROP_DRIVER, RecordingDriver.class.getName())
                .build()));
        assertEquals(ErrorCode.CONFIGURATION, assertThrows(ConnectorException.class, connector::test).getErrorCode());
    }

    @Test
    void invalidDriverClassesAreConfigurationErrors() {
        for (String driver : List.of("no.such.Driver", String.class.getName())) {
            ConnectorException e = assertThrows(ConnectorException.class, () -> new HookConnector().init(
                    ConnectorContext.of("hooks", MapConnectorConfiguration.builder()
                            .property(JdbcConnectorBase.PROP_DRIVER, driver).build())));
            assertEquals(ErrorCode.CONFIGURATION, e.getErrorCode(), driver);
        }
    }

    @Test
    void uninitializedConnectorIsAConfigurationError() {
        assertEquals(ErrorCode.CONFIGURATION,
                assertThrows(ConnectorException.class, new HookConnector()::test).getErrorCode());
    }

    @Test
    void unreachableDatabaseIsARetryableConnectionFailure() throws ConnectorException {
        for (String url : List.of("jdbc:hsqldb:hsql://127.0.0.1:1/nodb", "jdbc:nosuchdriver:x")) {
            JdbcConnector connector = new JdbcConnector();
            connector.init(ConnectorContext.of("jdbc", TestDatabase.configuration(url).build()));
            ConnectorException e = assertThrows(ConnectorException.class, connector::test);
            assertEquals(ErrorCode.CONNECTION_FAILED, e.getErrorCode(), url);
            assertInstanceOf(RetryableConnectorException.class, e, url);
            assertTrue(e.getMessage().startsWith("connect failed: "), e.getMessage());
        }
    }

    @Test
    void wrongPasswordIsInvalidCredentials() throws ConnectorException {
        JdbcConnector connector = new JdbcConnector();
        connector.init(ConnectorContext.of("jdbc", TestDatabase.configuration(TestDatabase.create())
                .connection(ConnectionSettings.builder().url(TestDatabase.create()).user("SA")
                        .password(SecretValue.of("wrong-password")).build())
                .build()));
        ConnectorException e = assertThrows(ConnectorException.class, connector::test);
        assertEquals(ErrorCode.INVALID_CREDENTIALS, e.getErrorCode());
        assertFalse(e instanceof RetryableConnectorException);
        assertFalse(e.getMessage().contains("wrong-password"));
    }

    @Test
    void passwordAndSecretDriverPropertiesAreRedacted() throws Exception {
        String url = TestDatabase.create();
        try (Connection c = DriverManager.getConnection(url, "SA", ""); Statement st = c.createStatement()) {
            st.execute("CREATE USER APP PASSWORD 'HIDDENPW'");
            st.execute("GRANT DBA TO APP");
        }
        JdbcConnector connector = new JdbcConnector();
        connector.init(ConnectorContext.of("jdbc", TestDatabase.configuration(url)
                .connection(ConnectionSettings.builder().url(url).user("APP").password(SecretValue.of("HIDDENPW")).build())
                .secret(JdbcConnectorBase.PROP_DRIVER_PROPERTY_PREFIX + "custom", "HIDDENPROP")
                .property(JdbcConnectorBase.PROP_TEST_QUERY, "SELECT * FROM HIDDENPW_HIDDENPROP")
                .build()));
        try {
            ConnectorException e = assertThrows(ConnectorException.class, connector::test);
            assertTrue(e.getMessage().contains("***_***"), e.getMessage());
            for (Throwable t = e; t != null; t = t.getCause()) {
                assertFalse(String.valueOf(t.getMessage()).contains("HIDDEN"), t.toString());
                if (t instanceof SQLException sql) {
                    for (SQLException next = sql.getNextException(); next != null; next = next.getNextException()) {
                        assertFalse(String.valueOf(next.getMessage()).contains("HIDDEN"), next.toString());
                    }
                }
            }
        } finally {
            connector.close();
        }
    }

    /** A connector that overrides the hooks of the base class. */
    private static final class HookConnector extends JdbcConnectorBase {

        int connects;
        int disconnects;

        @Override
        protected String url(ConnectorConfiguration config) throws ConnectorException {
            Optional<String> url = config.get("my.url");
            return url.isPresent() ? url.get() : super.url(config);
        }

        @Override
        protected String driverPropertyName(String name) {
            return name.startsWith("drv_") ? name.substring(4) : null;
        }

        @Override
        protected void connected(Connection c) {
            connects++;
        }

        @Override
        protected void disconnected() {
            disconnects++;
        }

        @Override
        protected ConnectorException mapError(String context, SQLException e, Collection<String> secrets) {
            ConnectorException mapped = super.mapError(context, e, secrets);
            return SqlErrorMapper.sqlState(e).startsWith("42")
                    ? new ConnectorException(ErrorCode.NOT_FOUND, mapped.getMessage(), mapped.getCause()) : mapped;
        }

        void run(String sql) throws ConnectorException {
            try (PreparedStatement ps = prepare(sql, List.of())) {
                ps.execute();
            } catch (SQLException e) {
                throw failure("run", e);
            }
        }
    }

    /** A driver that records the connection properties and delegates to HSQLDB. */
    public static final class RecordingDriver implements Driver {

        static final String PREFIX = "jdbc:recording:";
        static volatile Properties last = new Properties();

        /** Creates the driver. */
        public RecordingDriver() {
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            if (!acceptsURL(url)) {
                return null;
            }
            last = (Properties) info.clone();
            return DriverManager.getConnection("jdbc:hsqldb:" + url.substring(PREFIX.length()), info);
        }

        @Override
        public boolean acceptsURL(String url) {
            return url.startsWith(PREFIX);
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }
    }
}
