package com.tencentcloudapi.ssm.rotation.dialect;

import com.tencentcloudapi.ssm.rotation.config.DatabaseConnectionConfig;
import com.tencentcloudapi.ssm.rotation.ssm.DbAccount;

import java.sql.SQLException;
import java.util.Collections;
import java.util.Properties;
import java.util.Set;

public class ServiceLoadedTestDialect implements DatabaseDialect {

    @Override
    public String id() {
        return "service-loaded-test";
    }

    @Override
    public Set<String> aliases() {
        return Collections.singleton("service-loaded-alias");
    }

    @Override
    public String driverClassName() {
        return "test.Driver";
    }

    @Override
    public int defaultPort() {
        return 15432;
    }

    @Override
    public String buildJdbcUrl(DatabaseConnectionConfig config) {
        return "jdbc:test";
    }

    @Override
    public Properties buildConnectionProperties(DatabaseConnectionConfig config, DbAccount account) {
        return new Properties();
    }

    @Override
    public String defaultValidationQuery() {
        return "SELECT 1";
    }

    @Override
    public boolean isAuthenticationFailure(SQLException exception) {
        return false;
    }
}
