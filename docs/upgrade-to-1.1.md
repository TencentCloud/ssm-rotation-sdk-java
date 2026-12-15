# 升级到 1.1.0

本文面向从 `1.0.x` 升级到 `1.1.0` 的 SDK 使用方。`1.1.0` 以 `1.0.2` 为源码、二进制和默认 MySQL 行为兼容基线。

## 升级结论

- 现有 MySQL 代码和 Spring 配置可以直接替换 SDK 版本，不要求增加数据库类型。
- `DbConfig`、`DynamicSecretRotationConfig`、QuickStart 和三个连接池包装类继续保留。
- 新接入推荐使用 `RotatingDataSource`、`DatabaseConnectionConfig`、`PoolConfig` 和 `RotationPolicy`。
- SDK 只读取 `SSM_Current`。双账号轮转表示当前账号版本切换和上一连接代排空，不读取或回退到 `SSM_Previous`。
- PostgreSQL 和 SQL Server 驱动由应用显式引入，不会随 SDK 传递。
- `1.1.1` 可显式选择 OIDC 认证；原有三种认证方式和默认配置保持不变。使用 OIDC 前需按 [OIDC 配置说明](../README.md#tke-pod-oidc-认证)准备身份和环境变量；无公网出口的 Pod 请同时配置 SSM 内网域名（`endpoint`）与 STS 内网域名（`stsEndpoint` / `ssm.rotation.credential.sts-endpoint` 或环境变量 `TKE_STS_ENDPOINT`）。
- 如果应用对 `CredentialType` 使用穷举判断，请为新增的 `OIDC` 类型增加处理分支。

## 依赖调整

SDK 坐标升级为：

```xml
<dependency>
    <groupId>com.tencentcloudapi</groupId>
    <artifactId>ssm-rotation-sdk-java</artifactId>
    <version>1.1.1</version>
</dependency>
```

按数据库类型增加一个 JDBC 驱动：

```xml
<!-- PostgreSQL -->
<dependency>
    <groupId>org.postgresql</groupId>
    <artifactId>postgresql</artifactId>
    <version>42.7.13</version>
</dependency>

<!-- SQL Server on Java 8 -->
<dependency>
    <groupId>com.microsoft.sqlserver</groupId>
    <artifactId>mssql-jdbc</artifactId>
    <version>13.4.0.jre8</version>
</dependency>
```

MySQL、HikariCP、Druid、DBCP2、Gson 和 SLF4J 仍按主 README 的运行时依赖表由应用管理版本。

> 若应用在自身 `pom.xml` 或 BOM 的 `<dependencyManagement>` 中锁定了 `tencentcloud-sdk-java-*` 版本，升级时请同步更新至 `>= 3.1.1510`（`tencentcloud-sdk-java-common >= 3.1.1505`），避免自定义 STS 域名的 OIDC 凭据刷新路径在旧版 `Credential` 上触发 `NoSuchMethodError`。

## 保持旧 API

以下 MySQL 代码无需迁移即可继续运行：

```java
DbConfig db = DbConfig.builder()
        .secretName("orders-secret")
        .ipAddress("mysql.internal")
        .port(3306)
        .dbName("orders")
        .build();
```

未配置 `databaseType` 时仍解析为 `mysql`。旧 QuickStart 的默认端口仍为 `3306`，显式配置的端口不会被覆盖。

## 迁移到推荐 API

```java
DatabaseConnectionConfig database = DatabaseConnectionConfig.builder()
        .databaseType(DatabaseTypes.POSTGRESQL)
        .host("pg.internal")
        .databaseName("orders")
        .jdbcProperty("sslmode", "verify-full")
        .build();

RotatingDataSource dataSource = RotatingDataSource.builder()
        .ssmAccount(SsmAccount.withCamRole("ssm-role", "ap-guangzhou"))
        .secretName("orders-secret")
        .database(database)
        .pool(PoolConfig.hikari().maximumPoolSize(20).build())
        .rotation(RotationPolicy.builder()
                .watchIntervalMs(10000)
                .validationTimeoutMs(5000)
                .drainTimeoutMs(120000)
                .build())
        .build();
```

应用关闭时必须调用 `dataSource.close()`。`RotatingDataSource#getConnection(user, password)` 不允许调用方绕过 SSM，固定抛出 `SQLFeatureNotSupportedException`。

## 行为变化

### 连接池轮转

`1.1.0` 不再原地修改已经初始化的连接池账号密码。每次检测到新的当前版本时执行：

1. 使用当前 SSM 账号快照创建候选连接池。
2. 借出候选连接并执行方言验证 SQL。
3. 验证成功后原子切换活跃连接代。
4. 上一连接代停止新借用，归还连接被关闭。
5. 排空超时后强制关闭上一代资源。

候选池创建或验证失败不会发布新代际，也不会读取 Previous 账号。

升级时需留意以下由连接代管理带来的行为差异：

- **启动期强校验**：连接池 `build()` 现在会立即借出连接并执行探活验证（`validateActive()`）。`1.0.x` 中依赖 `initialSize=0` 或 HikariCP `initializationFailTimeout=-1` 允许启动时数据库暂不可达的场景，在 `1.1.x` 会改为启动即快速失败。
- **代理连接包装**：连接池 `getConnection()` 返回受管 JDK 动态代理（`Connection`），请使用标准 `connection.unwrap(...)` 获取底层驱动或池连接，避免直接强转 `(DruidPooledConnection)` / `(DelegatingConnection)`。
- **HikariCP 池名后缀**：每个连接代的 HikariCP 池名会自动追加 generation 后缀（`<poolName>-<generationId>`）；若监控或告警按精确 `poolName` 聚合，请适配前缀匹配。
- **自定义连接池模板**：`customDruidDataSource` 会按代克隆（`cloneDruidDataSource()`）而非原地复用原始实例；`customBasicDataSource` 仅拷贝公开 JavaBean 属性，通过 `addConnectionProperty(...)` 或子类覆写注入的配置请改用 `customBasicDataSourceFactory(Supplier<BasicDataSource>)`。

### 事件与敏感信息

新代码使用 `RotationListener`。其 `RotationEvent` 不包含用户名和密码。`CredentialChangeListener` 为兼容 `1.0.x` 暂时保留并标记废弃，计划在 `2.0.0` 移除。

### JDBC 参数

`paramStr` 在 `1.x` 保留但已废弃，新代码使用 `jdbcProperties`。`user`、`username`、`password`、`host`、`port` 和 `databaseName` 不能通过 JDBC 属性覆盖。

## Spring Boot 配置变化

新增配置：

- `ssm.rotation.credential.sts-endpoint`
- `ssm.rotation.datasource.db.type`
- `ssm.rotation.datasource.db.jdbc-properties.*`
- `ssm.rotation.datasource.db.connect-timeout-seconds`
- `ssm.rotation.datasource.db.socket-timeout-seconds`
- `ssm.rotation.datasource.rotation.validation-timeout-ms`
- `ssm.rotation.datasource.rotation.drain-timeout-ms`

JAR 包含 `META-INF/spring-configuration-metadata.json`，IDE 可以提示以上配置。旧的顶层快捷配置和数据源级秒制超时字段继续保留。

## 发布前验证

```bash
mvn test
mvn -Pcompatibility -DskipTests package
./examples/build-demos.sh
```

业务侧至少验证：

1. A 为 Current 时能够正常连接。
2. Current 切换到 B 后，新借用连接使用 B。
3. A 的在途连接完成后归还并关闭。
4. B 无效时 A 代际保持活跃。
5. A -> B -> A 时按 SSM VersionId 形成不同连接代。
6. 日志、指标和事件不包含密码或 SecretString。

## 回滚约束

- `1.0.2` 只支持 MySQL，因此 PostgreSQL 或 SQL Server 接入不能直接回滚到 `1.0.2`。
- MySQL 回滚前应停止新版本实例并确认排空，不要让两个 SDK 版本同时争用不足的数据库连接预算。
- 回滚不改变 SSM Current。数据库侧仍需保证 A/B 账号重叠窗口覆盖实例切换时间。
