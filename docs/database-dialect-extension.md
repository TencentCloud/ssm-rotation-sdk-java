# 数据库方言扩展指南

`1.1.0` 通过 `DatabaseDialect` 和 Java `ServiceLoader` 扩展数据库。数据库类型使用开放字符串标识，不使用封闭枚举，因此新增数据库不需要修改 SDK 核心。

## 扩展边界

方言负责：

- 稳定数据库标识和别名
- JDBC 驱动类名和默认端口
- 不包含账号密码的 JDBC URL
- 当前账号快照对应的 JDBC `Properties`
- 候选连接验证 SQL
- 认证失败分类

方言不负责 SSM 请求、轮询、连接池创建、原子切换、上一代排空或业务 SQL 重试。这些行为由 SDK 核心统一实现。

## 实现方言

推荐继承 `AbstractDatabaseDialect`，复用连接身份保护、IPv6 endpoint 和异常链遍历能力。以下示例只展示结构，驱动属性和错误码必须按目标数据库官方 JDBC 文档确认：

```java
package com.example.ssm.oracle;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.config.DatabaseConnectionConfig;
import com.tencentcloudapi.ssm.rotation.dialect.AbstractDatabaseDialect;
import com.tencentcloudapi.ssm.rotation.ssm.DbAccount;

import java.sql.SQLException;
import java.util.Collections;
import java.util.Properties;
import java.util.Set;

public final class OracleDatabaseDialect extends AbstractDatabaseDialect {
    @Override
    public String id() {
        return "oracle";
    }

    @Override
    public Set<String> aliases() {
        return Collections.singleton("oracle-thin");
    }

    @Override
    public String driverClassName() {
        return "oracle.jdbc.OracleDriver";
    }

    @Override
    public int defaultPort() {
        return 1521;
    }

    @Override
    public String buildJdbcUrl(DatabaseConnectionConfig config)
            throws SsmRotationException {
        String serviceName = databaseName(config);
        if (serviceName == null) {
            throw configError("Oracle service name is required");
        }
        return "jdbc:oracle:thin:@//" + endpoint(config) + "/" + serviceName;
    }

    @Override
    public Properties buildConnectionProperties(DatabaseConnectionConfig config,
                                                DbAccount account)
            throws SsmRotationException {
        Properties properties = baseProperties(config, account);
        properties.setProperty("oracle.net.CONNECT_TIMEOUT",
                String.valueOf(config.getConnectTimeoutSeconds() * 1000L));
        return properties;
    }

    @Override
    public String defaultValidationQuery() {
        return "SELECT 1 FROM DUAL";
    }

    @Override
    public boolean isAuthenticationFailure(SQLException exception) {
        return matches(exception,
                Collections.singleton("28000"),
                Collections.singleton(1017),
                "invalid username/password");
    }
}
```

实现要求：

1. 实现类必须是 `public`，并提供公开无参构造器。
2. `id()` 和别名使用稳定的小写 ASCII 字符串。
3. 实现必须无状态且线程安全。
4. JDBC URL 不能包含 username 或 password。
5. 属性必须从新的 `Properties` 返回，不能缓存账号对象。
6. 认证失败优先按 SQLState 和 vendor code 判断，消息只能作为保守兜底。
7. 不得把网络错误、TLS 错误或权限不足统一判定为密码错误。

## 注册 ServiceLoader

扩展 JAR 新建文件：

```text
src/main/resources/META-INF/services/com.tencentcloudapi.ssm.rotation.dialect.DatabaseDialect
```

内容为实现类全名：

```text
com.example.ssm.oracle.OracleDatabaseDialect
```

应用引入扩展 JAR 后使用：

```java
DatabaseConnectionConfig database = DatabaseConnectionConfig.builder()
        .databaseType("oracle")
        .host("oracle.internal")
        .databaseName("ORDERS")
        .build();
```

Spring Boot 使用：

```yaml
ssm:
  rotation:
    datasource:
      db:
        type: oracle
        ip: oracle.internal
        name: ORDERS
```

## 注册冲突

内置标识、内置别名、ServiceLoader 方言和显式方言共享同一 registry。任何不同实现之间的标识或别名重复都会在初始化时抛出 `IllegalStateException`，不会按 classpath 顺序静默覆盖。

扩展标识不得使用当前内置值：

- `mysql`、`cdb-mysql`
- `postgresql`、`postgres`、`pgsql`、`pg`
- `sqlserver`、`mssql`、`sql-server`

## 测试要求

扩展 JAR 至少应覆盖：

1. 标准标识和所有别名能被 `DatabaseDialectRegistry` 发现。
2. 默认端口、IPv4、IPv6 和显式端口 URL。
3. databaseName 的必填、转义和非法字符处理。
4. timeout 单位和厂商连接属性。
5. username/password 等连接身份字段不能被用户属性覆盖。
6. SQLState、vendor code、`nextException` 和 cause 链认证错误分类。
7. 非认证错误不会触发 SSM 刷新重试。
8. 驱动缺失时错误消息包含方言标识和驱动类名。
9. JDBC、HikariCP、Druid、DBCP2 四种模式的候选验证和 A/B/A 轮转。
10. 候选失败、排空超时和 SDK close 不泄漏连接或线程。

扩展只改变数据库厂商行为，不能绕过 SDK 只读取 `SSM_Current`、候选先验证、原子切换和上一连接代排空的不变量。
