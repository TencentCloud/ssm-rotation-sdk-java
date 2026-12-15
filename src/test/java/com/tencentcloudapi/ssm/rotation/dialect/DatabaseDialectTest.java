package com.tencentcloudapi.ssm.rotation.dialect;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.config.DatabaseConnectionConfig;
import com.tencentcloudapi.ssm.rotation.ssm.DbAccount;
import org.junit.Test;

import java.sql.SQLException;
import java.util.Collections;
import java.util.Properties;
import java.util.Set;

import static org.junit.Assert.*;

public class DatabaseDialectTest {

    @Test
    public void registryResolvesBuiltinsAliasesAndDefaults() throws Exception {
        DatabaseDialectRegistry registry = new DatabaseDialectRegistry();
        assertEquals(3306, registry.require("mysql").defaultPort());
        assertEquals(5432, registry.require("pg").defaultPort());
        assertEquals(1433, registry.require("mssql").defaultPort());
    }

    @Test
    public void postgresqlBuildsUrlPropertiesAndClassifiesAuthFailure() throws Exception {
        DatabaseDialect dialect = new DatabaseDialectRegistry().require("postgresql");
        DatabaseConnectionConfig config = DatabaseConnectionConfig.builder()
                .databaseType("postgresql").host("pg.internal").databaseName("orders")
                .connectTimeoutSeconds(4).socketTimeoutSeconds(9)
                .jdbcProperty("sslmode", "verify-full").build();
        Properties properties = dialect.buildConnectionProperties(config,
                new DbAccount("user_a", "pwd_a"));

        assertEquals("jdbc:postgresql://pg.internal:5432/orders", dialect.buildJdbcUrl(config));
        assertEquals("verify-full", properties.getProperty("sslmode"));
        assertEquals("4", properties.getProperty("connectTimeout"));
        assertEquals("9", properties.getProperty("socketTimeout"));
        assertTrue(dialect.isAuthenticationFailure(new SQLException("bad auth", "28P01", 0)));
        assertFalse(dialect.isAuthenticationFailure(new SQLException("network", "08001", 0)));
    }

    @Test
    public void sqlServerUsesSecureDefaultsAndVendorAuthCode() throws Exception {
        DatabaseDialect dialect = new DatabaseDialectRegistry().require("sqlserver");
        DatabaseConnectionConfig config = DatabaseConnectionConfig.builder()
                .databaseType("sqlserver").host("sql.internal").databaseName("reporting").build();
        Properties properties = dialect.buildConnectionProperties(config,
                new DbAccount("user_b", "pwd_b"));

        assertEquals("jdbc:sqlserver://sql.internal:1433", dialect.buildJdbcUrl(config));
        assertEquals("reporting", properties.getProperty("databaseName"));
        assertEquals("true", properties.getProperty("encrypt"));
        assertEquals("false", properties.getProperty("trustServerCertificate"));
        assertTrue(dialect.isAuthenticationFailure(new SQLException("login failed", "28000", 18456)));
    }

    @Test
    public void sqlServerSecurePropertiesAreMatchedCaseInsensitively() throws Exception {
        DatabaseDialect dialect = new DatabaseDialectRegistry().require("sqlserver");
        DatabaseConnectionConfig config = DatabaseConnectionConfig.builder()
                .databaseType("sqlserver").host("sql.internal")
                .jdbcProperty("Encrypt", "false")
                .jdbcProperty("TRUSTSERVERCERTIFICATE", "true")
                .build();
        Properties properties = dialect.buildConnectionProperties(config,
                new DbAccount("user_b", "pwd_b"));

        assertEquals("false", properties.getProperty("Encrypt"));
        assertEquals("true", properties.getProperty("TRUSTSERVERCERTIFICATE"));
        assertNull(properties.getProperty("encrypt"));
        assertNull(properties.getProperty("trustServerCertificate"));
    }

    @Test
    public void credentialsCannotBeOverriddenByJdbcProperties() throws Exception {
        DatabaseConnectionConfig config = DatabaseConnectionConfig.builder()
                .databaseType("postgresql").host("pg.internal")
                .jdbcProperty("password", "attacker").build();
        try {
            new DatabaseDialectRegistry().require("postgresql")
                    .buildConnectionProperties(config, new DbAccount("user", "actual"));
            fail("Expected protected property rejection");
        } catch (Exception expected) {
            assertTrue(expected.getMessage().contains("cannot override"));
        }
    }

    @Test
    public void mysqlLegacyParamsAreValidatedAndReEncoded() throws Exception {
        DatabaseDialect dialect = new DatabaseDialectRegistry().require("mysql");
        DatabaseConnectionConfig config = DatabaseConnectionConfig.builder()
                .host("db.internal").databaseName("orders")
                .legacyParamStr("useSSL=false&serverTimezone=Asia/Shanghai&&characterEncoding=utf8").build();

        assertEquals("jdbc:mysql://db.internal:3306/orders"
                        + "?useSSL=false&serverTimezone=Asia%2FShanghai&characterEncoding=utf8",
                dialect.buildJdbcUrl(config));
    }

    @Test
    public void legacyParamsAcceptOptionalLeadingQuestionMark() throws Exception {
        DatabaseConnectionConfig mysql = DatabaseConnectionConfig.builder()
                .host("db.internal").databaseName("orders")
                .legacyParamStr("?useSSL=false&characterEncoding=utf8").build();
        assertEquals("jdbc:mysql://db.internal:3306/orders?useSSL=false&characterEncoding=utf8",
                new DatabaseDialectRegistry().require("mysql").buildJdbcUrl(mysql));

        DatabaseConnectionConfig postgres = DatabaseConnectionConfig.builder()
                .databaseType("postgresql").host("db.internal").legacyParamStr(" ?sslmode=disable").build();
        assertEquals("disable", new DatabaseDialectRegistry().require("postgresql")
                .buildConnectionProperties(postgres, new DbAccount("u", "p")).getProperty("sslmode"));
    }

    @Test
    public void legacyParamsCannotSmuggleDangerousOrIdentityProperties() {
        String[] attacks = {
                "autoDeserialize=true",
                "%61utoDeserialize=true",
                "useSSL=false&ALLOWLOADLOCALINFILE=true",
                "user=root",
                "pass%77ord=x",
                "a=1#fragment=x&b",
                "bad%zz=1",
        };
        for (String attack : attacks) {
            for (String type : new String[]{"mysql", "postgresql", "sqlserver"}) {
                DatabaseConnectionConfig config = DatabaseConnectionConfig.builder()
                        .databaseType(type).host("db.internal").legacyParamStr(attack).build();
                assertConfigRejected(type + " legacy " + attack, () -> {
                    DatabaseDialect dialect = new DatabaseDialectRegistry().require(type);
                    dialect.buildJdbcUrl(config);
                    dialect.buildConnectionProperties(config, new DbAccount("u", "p"));
                });
            }
        }
    }

    @Test
    public void jdbcPropertiesRejectDangerousAndSqlServerIdentityProperties() {
        String[][] cases = {
                {"mysql", "autoDeserialize"},
                {"mysql", "allowLoadLocalInfile"},
                {"postgresql", "PGHOST"},
                {"sqlserver", "serverName"},
                {"sqlserver", "portNumber"},
                {"sqlserver", "database"},
                {"sqlserver", "instanceName"},
                {"sqlserver", "integratedSecurity"},
                {"sqlserver", "authentication"},
        };
        for (String[] c : cases) {
            DatabaseConnectionConfig config = DatabaseConnectionConfig.builder()
                    .databaseType(c[0]).host("db.internal").jdbcProperty(c[1], "x").build();
            assertConfigRejected(c[0] + " property " + c[1], () -> new DatabaseDialectRegistry().require(c[0])
                    .buildConnectionProperties(config, new DbAccount("u", "p")));
        }
    }

    @Test
    public void endpointAcceptsHostNamesAndIpLiterals() throws Exception {
        DatabaseDialect dialect = new DatabaseDialectRegistry().require("sqlserver");
        assertEquals("jdbc:sqlserver://10.0.0.1:1433", dialect.buildJdbcUrl(host("10.0.0.1")));
        assertEquals("jdbc:sqlserver://db_1.internal-x:1433", dialect.buildJdbcUrl(host(" db_1.internal-x ")));
        assertEquals("jdbc:sqlserver://[::1]:1433", dialect.buildJdbcUrl(host("::1")));
        assertEquals("jdbc:sqlserver://[fe80::1:2]:1433", dialect.buildJdbcUrl(host("[fe80::1:2]")));
    }

    @Test
    public void endpointRejectsInjectionAndMalformedHosts() {
        String[] hosts = {
                "evil@db.internal", "db1,db2", "db\\x", "db internal", "db\tx", "db\nx", "db\u0000x",
                "[::1", "::1]", "[]", "[db.internal]", "db.internal:3306", "db/x", "db?x", "db#x", "db;x",
                "address=(host=evil)", "fe80::1%eth0",
        };
        for (String host : hosts) {
            assertConfigRejected("host " + host,
                    () -> new DatabaseDialectRegistry().require("mysql").buildJdbcUrl(host(host)));
        }
    }

    private static DatabaseConnectionConfig host(String host) {
        return DatabaseConnectionConfig.builder().databaseType("sqlserver").host(host).build();
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void assertConfigRejected(String label, ThrowingRunnable action) {
        try {
            action.run();
            fail("Expected rejection: " + label);
        } catch (SsmRotationException expected) {
            assertEquals(label, SsmRotationException.ERROR_CONFIG, expected.getErrorCode());
        } catch (Exception unexpected) {
            throw new AssertionError(label + " failed with " + unexpected, unexpected);
        }
    }

    @Test
    public void authenticationClassificationHandlesNullAndSqlServerAccountStates() throws Exception {
        DatabaseDialectRegistry registry = new DatabaseDialectRegistry();
        assertFalse(registry.require("mysql").isAuthenticationFailure(null));
        DatabaseDialect sqlServer = registry.require("sqlserver");
        for (int code : new int[]{18456, 18470, 18487, 18488}) {
            assertTrue(String.valueOf(code), sqlServer.isAuthenticationFailure(new SQLException("x", "S0001", code)));
        }
        assertFalse(sqlServer.isAuthenticationFailure(new SQLException("x", "S0001", 4060)));
    }

    @Test
    public void registryToleratesNullAliasesAndRejectsNullDialect() throws Exception {
        DatabaseDialect noAliases = new ServiceLoadedTestDialect() {
            @Override public String id() { return "no-aliases"; }
            @Override public Set<String> aliases() { return null; }
        };
        assertSame(noAliases, new DatabaseDialectRegistry(Collections.singleton(noAliases)).require("no-aliases"));
        try {
            new DatabaseDialectRegistry(Collections.<DatabaseDialect>singleton(null));
            fail("Expected null dialect rejection");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("cannot be null"));
        }
    }

    @Test
    public void registryAcceptsAdditionalDialectsWithoutCoreChanges() throws Exception {
        DatabaseDialect custom = new DatabaseDialect() {
            @Override public String id() { return "oracle-compatible"; }
            @Override public Set<String> aliases() { return Collections.singleton("oracle-x"); }
            @Override public String driverClassName() { return "example.Driver"; }
            @Override public int defaultPort() { return 1521; }
            @Override public String buildJdbcUrl(DatabaseConnectionConfig config) {
                return "jdbc:example";
            }
            @Override public Properties buildConnectionProperties(DatabaseConnectionConfig config,
                                                                  DbAccount account) {
                return new Properties();
            }
            @Override public String defaultValidationQuery() { return "SELECT 1 FROM DUAL"; }
            @Override public boolean isAuthenticationFailure(SQLException exception) { return false; }
        };

        DatabaseDialect resolved = new DatabaseDialectRegistry(Collections.singleton(custom))
                .require("oracle-x");
        assertSame(custom, resolved);
        assertEquals(1521, resolved.defaultPort());
    }

    @Test
    public void registryDiscoversServiceLoaderDialectsAndAliases() throws Exception {
        DatabaseDialectRegistry registry = new DatabaseDialectRegistry();

        assertEquals(ServiceLoadedTestDialect.class,
                registry.require("service-loaded-test").getClass());
        assertEquals(ServiceLoadedTestDialect.class,
                registry.require("SERVICE-LOADED-ALIAS").getClass());
    }

    @Test
    public void registryRejectsDuplicateBuiltinIdentifiers() {
        DatabaseDialect duplicate = new ServiceLoadedTestDialect() {
            @Override public String id() { return "mysql"; }
        };

        try {
            new DatabaseDialectRegistry(Collections.singleton(duplicate));
            fail("Expected duplicate database type rejection");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Duplicate DatabaseDialect"));
        }
    }
}
