# SSM Java SDK 多数据库与双账号轮转设计方案

> 状态：代码已落地，待真实数据库集成验收  
> 目标版本：1.1.0  
> 基线版本：1.0.2  
> 更新时间：2026-08-28

## 0. 落地状态（2026-08-28）

- 已内置 MySQL、PostgreSQL、SQL Server 方言，并提供 `DatabaseDialect` + `ServiceLoader` 扩展点。
- 已实现 SSM `SSM_Current` 版本快照、候选连接池验证、原子切换和上一连接代排空。
- HikariCP、Druid、DBCP2 均已迁移到独立连接池代际，不再原地修改已初始化连接池的账号密码。
- DBCP2 默认配置在每个代际通过公开 API 重建并重放连接属性；复杂自定义使用 `customBasicDataSourceFactory(Supplier<BasicDataSource>)`，不访问私有字段。
- 已提供 `RotatingDataSource` 推荐 API，并兼容 1.0.2 构造器、默认 MySQL 行为、QuickStart 和 Spring Boot 配置。
- 实现中以 `PoolFactory`、`PoolLifecycle`、`PoolGenerationManager` 承担下文 `PoolAdapter` 的职责，边界和状态机不变。
- 已通过 114 个单元测试（JDK 8 / JDK 17）、三数据库示例构建和 `japicmp` 1.0.2 源码/二进制兼容检查。

发布前仍需在具备真实 MySQL、PostgreSQL、SQL Server 双账号 A/B 的集成环境执行轮转验收矩阵。

`1.1.0` 实际发布边界：方言通过内置实现和 `ServiceLoader` 加载，重复标识直接失败；排空超时固定执行强制关闭。Spring Bean 方言注入、方言覆盖开关、`KEEP_WAITING`、`maxDrainingGenerations`、独立健康状态枚举和 Micrometer 指标属于后续增强，不是当前版本已交付 API。

## 1. 结论摘要

本次升级采用以下方案：

1. SDK 对外仍提供标准 `javax.sql.DataSource`，现有 MySQL 接入方式保持可用。
2. 数据库类型使用开放字符串标识和 `DatabaseDialect` SPI，不使用封闭枚举。内置 MySQL、PostgreSQL、SQL Server，后续数据库通过扩展 JAR 接入。
3. 数据库方言和连接池是两个独立扩展维度，分别由 `DatabaseDialect` 和 `PoolAdapter` 负责。
4. SDK 只读取 `SSM_Current`，不读取、不回退到 `SSM_Previous`。
5. 双账号轮转不建模为“新旧凭据共存”，而是建模为“当前账号快照切换 + 上一连接代际排空”。
6. 连接池轮转采用新代际预创建、校验、原子切流、上一代连接排空，不再原地反射或修改已初始化连接池的用户名和密码。
7. 变更优先使用 SSM 响应中的实际 `VersionId` 识别；当服务未返回有效版本标识时，使用进程内不可逆指纹兜底。账号名不能作为代际标识。
8. 版本按向后兼容的新功能发布为 `1.1.0`。删除旧 API、旧配置或改变既有行为只能放到 `2.0.0`。

## 2. 背景与现状

### 2.1 当前能力

当前 `1.0.2` 已支持：

- 从 SSM 的 `SSM_Current` 获取 `UserName`、`Password`。
- 后台 watcher 轮询账号变化。
- 认证失败时刷新账号并重试一次。
- JDBC 直连，以及 HikariCP、Druid、DBCP2 封装。
- Spring Boot 单数据源、多数据源自动装配。
- Java 8/11/17/21 运行基线。

### 2.2 当前限制

代码事实如下：

- `DynamicSecretRotationDb` 固定加载 MySQL 驱动、固定使用 `jdbc:mysql://`，认证错误码也只有 MySQL。
- `DbConfig` 没有数据库类型和结构化 JDBC 属性。
- QuickStart 和 Spring 配置默认端口固定为 `3306`。
- `SsmRequester` 只返回账号，丢弃了 SSM 响应中的实际 `VersionId`。
- HikariCP 通过分别修改 password、username 后软淘汰连接，存在短暂的账号组合不一致窗口。
- Druid 在初始化后通过反射修改 username，依赖内部字段，不适合作为稳定 SDK 实现。
- DBCP2 初始化后修改 username/password 不会可靠影响已创建连接池，当前轮转逻辑不能作为正确性保证。
- `CredentialChangeListener` 暴露切换前后的完整 `DbAccount`，与新的最小敏感信息原则不一致。

## 3. 目标与非目标

### 3.1 目标

- 支持 MySQL、PostgreSQL、SQL Server 的 SQL 用户名密码认证。
- 支持双账号 A/B 交替轮转，账号名和密码都可能变化。
- 保证切换成功后，新借出的连接只来自新的当前账号代际。
- 上一代空闲连接被回收，活跃连接完成请求后关闭，不再进入可借用池。
- 为 Oracle、MariaDB、TiDB 等后续数据库保留标准扩展机制。
- 保持 `1.0.2` 的源码、二进制、配置和默认 MySQL 行为兼容。
- 提供可观测、可降级、可回滚的发布方案。

### 3.2 非目标

- 不读取或使用 `SSM_Previous` 建立连接。
- 不在 SDK 内实现数据库账号创建、禁用或密码修改；这些由 SSM 轮转服务和数据库侧完成。
- 不自动重放业务 SQL、事务或存储过程。只允许在“建立连接失败且确认是认证错误”时刷新并重试一次。
- SQL Server 第一阶段不支持 Windows Authentication、Kerberos、Microsoft Entra ID，只支持 SQL Authentication。
- 不在 `1.1.0` 同时升级 Java 最低版本、Spring Boot 主版本或连接池主版本。
- 不在 `1.1.0` 拆分现有 Maven 坐标，避免破坏现有依赖方式。

### 3.3 行业标准与最佳实践对齐

本方案符合 Java SDK 的常见工程约束：

- 对外使用 JDBC 标准 `DataSource`，业务和框架无需依赖 SDK 私有连接类型。
- 扩展发现使用 Java 标准 `ServiceLoader`，同时保留 Spring Bean 和显式注入方式。
- 数据库厂商差异放入 dialect，连接池生命周期差异放入 adapter，避免核心代码形成数据库类型与连接池类型的笛卡尔条件分支。
- JDBC 驱动和连接池依赖不强制传递，由业务控制版本，降低 classpath 冲突。
- 配置优先使用结构化字段和 `Properties`，用户名、密码不进入 URL。
- 轮转使用“prepare、validate、atomic switch、drain”模式，不在已初始化对象上做非原子账号修改。
- 只依赖连接池公开 API，不通过反射访问内部字段。
- 公共 API 采用弃用周期和语义化版本，兼容性由自动化工具检查，而不是只靠人工评审。
- 不重放业务事务，只在认证类建连失败时做一次有界重试，避免 SDK 改变业务幂等语义。

## 4. 术语和业务模型

| 术语 | 定义 |
|---|---|
| 当前账号快照 | 某次读取 `SSM_Current` 得到的实际版本标识、用户名和密码，仅用于当前建连 |
| 连接代际 | 使用同一个当前账号快照创建的一组物理连接，以 `generationId` 标识 |
| 活跃代际 | 当前允许业务借用和创建物理连接的唯一代际 |
| 排空代际 | 已停止接收新借用，等待已借出连接归还并关闭的上一连接代际 |
| 候选代际 | 已根据新当前账号创建、正在校验、尚未对业务开放的连接代际 |
| 轮转触发 | watcher 检测或建立连接时的认证失败触发 |

设计中不使用“旧凭据回退”概念。切换后只存在新的当前账号快照，以及尚未归还的上一代连接。

## 5. 必须满足的不变量

1. 任一时刻最多有一个活跃连接代际。
2. SDK 永远只请求 `SSM_Current`。
3. 候选代际校验成功前不能承接业务流量。
4. 原子切流后，上一代际不能再接受新借用，也不能再创建使用切换前账号的物理连接。
5. 上一代空闲连接应立即销毁；已借出的连接归还时应物理关闭。
6. 账号名可以 A、B、A 循环，因此账号名不能作为代际唯一标识。
7. 密码不能出现在日志、异常消息、指标标签或新事件对象中。
8. 候选代际创建或校验失败时，活跃代际保持不变，SDK 进入降级状态并重试。
9. 认证失败刷新后，如果 `SSM_Current` 未变化，应抛出原始数据库异常，不循环重试。
10. SDK 关闭后不能继续轮询、创建候选池或接受连接借用。

## 6. 总体架构

```mermaid
flowchart LR
    APP[业务应用] --> DS[RotatingDataSource]
    DS --> RC[RotationCoordinator]
    RC --> AR[Atomic Active Generation]
    RC --> SP[CurrentAccountProvider]
    SP --> SSM[SSM GetSecretValue\nSSM_Current only]
    RC --> DR[DatabaseDialectRegistry]
    RC --> PR[PoolAdapterRegistry]
    DR --> MYSQL[MySQL Dialect]
    DR --> PG[PostgreSQL Dialect]
    DR --> MSSQL[SQL Server Dialect]
    PR --> HIKARI[Hikari Adapter]
    PR --> DRUID[Druid Adapter]
    PR --> DBCP[DBCP2 Adapter]
    AR --> ACTIVE[Active Generation]
    AR -. retire .-> DRAINING[Draining Generations]
```

### 6.1 分层职责

| 层 | 职责 | 不负责 |
|---|---|---|
| `CurrentAccountProvider` | 读取 `SSM_Current`、解析账号、保留版本标识 | JDBC URL、连接池操作 |
| `DatabaseDialect` | 驱动、URL、属性、超时映射、认证错误识别、校验 SQL | SSM 轮询、连接排空 |
| `RotationCoordinator` | 单飞刷新、状态机、候选代际校验、原子切流、失败恢复 | 厂商 SQL 拼接细节 |
| `PoolAdapter` | 创建池、借还连接、停止新建、空闲回收、活跃连接归还关闭 | SSM 取密、方言判断 |
| `RotatingDataSource` | 标准 DataSource API、委托、关闭、健康状态 | 保存历史账号 |

### 6.2 建议包结构

```text
com.tencentcloudapi.ssm.rotation
├── config
│   ├── DatabaseConnectionConfig
│   ├── RotationPolicy
│   └── PoolConfig
├── dialect
│   ├── DatabaseDialect
│   ├── DatabaseDialectRegistry
│   ├── DatabaseTypes
│   └── builtin
│       ├── MySqlDialect
│       ├── PostgreSqlDialect
│       └── SqlServerDialect
├── db
│   ├── RotatingDataSource
│   ├── RotationCoordinator
│   ├── RotationEvent
│   └── pool
│       ├── PoolAdapter
│       ├── ManagedPool
│       ├── hikari
│       ├── druid
│       └── dbcp
└── ssm
    ├── CurrentAccountProvider
    ├── AccountSnapshot
    └── SsmRequester
```

内部状态对象应保持包私有，避免未来实现调整被公共 API 锁死。

## 7. 数据库方言 SPI

### 7.1 数据库类型标识

不使用 `enum DatabaseType`。枚举会让第三方扩展必须修改 SDK 核心，并在新增数据库时造成公共 API 变化。

```java
public final class DatabaseTypes {
    public static final String MYSQL = "mysql";
    public static final String POSTGRESQL = "postgresql";
    public static final String SQLSERVER = "sqlserver";

    private DatabaseTypes() {
    }
}
```

类型标识统一转为小写，内置别名如下：

| 标准标识 | 兼容别名 |
|---|---|
| `mysql` | `cdb-mysql` |
| `postgresql` | `postgres`, `pgsql`, `pg` |
| `sqlserver` | `mssql`, `sql-server` |

### 7.2 SPI 接口

```java
public interface DatabaseDialect {
    String id();

    Set<String> aliases();

    String driverClassName();

    int defaultPort();

    String buildJdbcUrl(DatabaseConnectionConfig config)
            throws SsmRotationException;

    Properties buildConnectionProperties(DatabaseConnectionConfig config,
                                         DbAccount account)
            throws SsmRotationException;

    String defaultValidationQuery();

    boolean isAuthenticationFailure(SQLException exception);
}
```

方言实现必须：

- 使用结构化配置构造 JDBC URL，不拼接用户名和密码。
- 对 host、port、databaseName 和属性键值做厂商规则校验或转义。
- 遍历 `SQLException` 的 `nextException` 和 cause 链判断认证错误。
- 不依赖异常消息做主要判断；消息匹配只能作为驱动缺少错误码时的保守兜底。
- 拒绝 `user`、`username`、`password` 等属性覆盖当前账号。

### 7.3 注册与发现

`1.1.0` 加载来源：

1. SDK 内置方言。
2. Java `ServiceLoader<DatabaseDialect>` 扩展方言。
3. `DatabaseDialectRegistry(Collection)` 显式提供的方言，主要用于直接集成和测试。

扩展 JAR 示例：

```text
META-INF/services/com.tencentcloudapi.ssm.rotation.dialect.DatabaseDialect
```

内容：

```text
com.example.ssm.oracle.OracleDatabaseDialect
```

注册规则：

- 标准标识或别名重复时启动失败，不能静默覆盖。
- registry 是实例级不可变对象，不提供全局可变静态注册表。
- 当前 `RotatingDataSource` 不提供方言覆盖开关，Spring Bean 自动发现留待后续版本评估。

## 8. 内置方言定义

| 能力 | MySQL | PostgreSQL | SQL Server |
|---|---|---|---|
| 类型 | `mysql` | `postgresql` | `sqlserver` |
| 驱动 | `com.mysql.cj.jdbc.Driver` | `org.postgresql.Driver` | `com.microsoft.sqlserver.jdbc.SQLServerDriver` |
| 默认端口 | 3306 | 5432 | 1433 |
| URL 前缀 | `jdbc:mysql://` | `jdbc:postgresql://` | `jdbc:sqlserver://` |
| 默认校验 SQL | `SELECT 1` | `SELECT 1` | `SELECT 1` |
| 连接超时 | `connectTimeout`，毫秒 | `connectTimeout`，秒 | `loginTimeout`，秒 |
| 读写超时 | `socketTimeout`，毫秒 | `socketTimeout`，秒 | `socketTimeout`，毫秒 |
| 认证 SQLState | `28000` | `28P01`、`28000` | `28000` |
| 认证厂商码 | 1044、1045、1698 | 以 SQLState 为主 | 18456 |

SQL Server URL 只包含服务器和端口，`databaseName`、`user`、`password` 等通过 `Properties` 传入，避免分号和特殊字符破坏 URL。

第一阶段的安全默认值：

- MySQL 保持 `1.0.2` 驱动默认行为，避免改变现有用户的 TLS 行为。
- PostgreSQL 不擅自覆盖 `sslmode`，由业务按环境配置。
- SQL Server 新接入默认 `encrypt=true`、`trustServerCertificate=false`。测试环境如使用自签证书必须显式配置，生产环境不建议关闭校验。

未来 Oracle 方言可以把校验 SQL 改为 `SELECT 1 FROM DUAL`，无需修改核心代码。

## 9. 配置模型

### 9.1 新推荐配置

```java
@Builder
public final class DatabaseConnectionConfig {
    private final String databaseType;
    private final String host;
    private final Integer port;
    private final String databaseName;
    private final int connectTimeoutSeconds;
    private final int socketTimeoutSeconds;
    private final Map<String, String> jdbcProperties;
}
```

规则：

- `databaseType` 为空时默认为 `mysql`。
- `port` 为空时由方言提供默认端口；显式配置的任意合法端口都必须保留。
- `jdbcProperties` 只接受字符串键值，复制为不可变 Map。
- host 支持域名、IPv4 和 IPv6；IPv6 由方言正确添加方括号。
- databaseName 的合法性由方言负责，不再用 MySQL 单一正则限制所有数据库。

### 9.2 属性优先级

从高到低：

1. 当前账号的 username/password，禁止用户覆盖。
2. host、port、databaseName 等结构化字段。
3. typed timeout 字段。
4. `jdbcProperties`。
5. 兼容字段 `paramStr`。
6. JDBC 驱动默认值。

敏感属性冲突直接启动失败；普通重复属性由高优先级覆盖，并只记录属性名，不记录值。

### 9.3 `paramStr` 兼容

- `paramStr` 在 `1.x` 保留，不在 `1.1.0` 删除。
- 标记 `@Deprecated`，README 引导迁移到 `jdbcProperties`。
- 解析时使用规范 query parser，不能直接按 `&`、`=` 做不受控字符串拆分。
- 保留现有 MySQL 危险参数拦截，并把安全校验下沉到对应方言。
- `2.0.0` 才允许移除。

## 10. SSM 当前账号模型

### 10.1 SSM 请求

```text
GetSecretValue(
  SecretName = configured secretName,
  VersionId  = "SSM_Current"
)
```

响应应一次性解析为：

```java
final class AccountSnapshot {
    private final String versionId;
    private final DbAccount account;
    private final long fetchedAtEpochMillis;
}
```

`SsmRequester` 新增 `getCurrentAccountSnapshot()`；现有 `getCurrentAccount()` 保留，并委托新方法后只返回 `DbAccount`。
进程内 HMAC 指纹由轮转核心计算和保存，不属于公共 `AccountSnapshot` 字段。

### 10.2 变化识别

判断顺序：

1. 两次响应都存在有效的实际 `VersionId` 时，以 `VersionId` 变化为准。
2. `VersionId` 缺失、为空或仅返回 `SSM_Current` 别名时，比较进程内账号指纹。
3. `VersionId` 未变化但账号指纹变化时仍触发切换，同时记录 `version_content_mismatch` 告警。
4. `VersionId` 变化但账号内容相同，也创建新连接代际，保证服务端版本语义可追踪。

指纹使用进程启动时随机密钥计算 HMAC-SHA-256，不写日志、不暴露给公共 API，避免低熵密码摘要被离线猜测。

### 10.3 Secret 格式

保持现有格式：

```json
{
  "UserName": "account_b",
  "Password": "******"
}
```

字段名和大小写不变，避免影响现有 SSM 数据。

## 11. 双账号轮转状态机

### 11.1 状态

```mermaid
stateDiagram-v2
    [*] --> STARTING
    STARTING --> ACTIVE_A: 读取并校验 SSM_Current=A
    ACTIVE_A --> PREPARING_B: 检测到新 VersionId
    PREPARING_B --> VALIDATING_B: 创建候选代际
    VALIDATING_B --> ACTIVE_B: 校验成功并原子切流
    ACTIVE_B --> DRAINING_A: A 代际停止借用
    DRAINING_A --> RETIRED_A: 活跃连接全部归还或超时关闭
    PREPARING_B --> DEGRADED_A: 创建失败
    VALIDATING_B --> DEGRADED_A: 校验失败
    DEGRADED_A --> PREPARING_B: 退避后重试
    DEGRADED_A --> ACTIVE_A: SSM_Current 恢复且无变化
```

状态名中的 A/B 只用于说明，真实实现使用 `generationId`，因为后续可能再次切换为同名账号 A。

### 11.2 正常轮转流程

```mermaid
sequenceDiagram
    participant W as Watcher
    participant S as SSM
    participant C as RotationCoordinator
    participant B as Candidate Pool B
    participant R as RotatingDataSource
    participant A as Pool Generation A

    W->>S: GetSecretValue(SSM_Current)
    S-->>W: Version B + account B
    W->>C: requestRotation(snapshot B)
    C->>B: create(snapshot B)
    C->>B: borrow + SELECT 1 + close
    B-->>C: validation success
    C->>A: markDraining()
    C->>R: atomic swap A -> B
    R-->>C: new borrows route to B
    C->>A: evict idle / close on return
    A-->>C: active count reaches zero
    C->>A: close generation
```

### 11.3 切流顺序

`DynamicSecretRotationDb` 的 `credentialLock` 与 `PoolGenerationManager` 的代际锁共同串行化切换，按以下顺序执行：

1. 读取当前活跃代际引用。
2. 创建候选代际，但不对业务开放。
3. 在 `validationTimeout` 内借用一条候选连接并执行方言校验 SQL。
4. 在代际锁内核对当前 generationId，避免过期候选覆盖新版本。
5. 将当前代际标记为 `DRAINING`，调用连接池公开 API 回收空闲连接。
6. 在同一个临界区把 `active` 引用赋值为候选代际；业务借用也通过该锁读取并增加借用计数，因此不会在标记排空后进入上一代。
7. 上一代已借出连接归还时物理失效，不再回到空闲池。
8. 借用计数归零或排空超时后关闭上一代池，并释放其内部账号引用。

候选连接创建和验证在发布临界区之外执行；代际锁内只执行状态核对、排空标记、空闲回收和引用切换。

### 11.4 轮转失败

候选代际创建或校验失败时：

- 不切换活跃代际。
- 关闭候选代际。
- 不读取 `SSM_Previous`，不使用其他账号新建连接。
- 保留当前已建立连接的服务能力。
- `isHealthy()` 反映失败，`HealthCheckResult` 记录 watcher 失败次数和最后错误。
- 按带抖动的指数退避重试，恢复后回到固定 watcher 周期。

若数据库侧已提前禁用 A，而 B 又无法校验，SDK 无法保证可用性。该问题必须通过轮转编排的账号重叠窗口解决。

## 12. 连接获取和认证失败刷新

### 12.1 直连模式

每次 `getConnection()`：

1. 原子读取当前 `AccountSnapshot`。
2. 由方言构造 URL 和 `Properties`。
3. 调用 `DriverManager.getConnection()`。
4. 认证错误时触发一次 single-flight 刷新。
5. 当前版本已变化则使用新快照重试一次；未变化则抛出原始异常。

账号快照必须在单次建连开始时一次性读取，不能分别读取 username 和 password，避免混合账号组合。

### 12.2 连接池模式

业务 `getConnection()` 只从当前活跃代际借用。返回连接通过 SDK 外层代理跟踪所属代际和归还状态：

- 活跃代际：`close()` 正常归还池。
- 排空代际：`close()` 触发适配器的物理失效或关闭逻辑，不再进入空闲队列。
- 重复 `close()` 必须幂等。
- SDK 不自动重试连接上的 SQL 或事务。

### 12.3 认证错误分类

方言必须遍历完整异常链，判断顺序为：

1. 标准或厂商 SQLState。
2. 明确的厂商错误码。
3. 仅在错误码和 SQLState 缺失时，使用严格消息匹配兜底。

连接超时、网络拒绝、数据库不存在、权限不足但非登录认证失败等异常不能触发无限刷新。

## 13. 连接池 SPI 与实现

### 13.1 SPI 契约

```java
public interface PoolAdapter {
    String id();

    Set<String> aliases();

    ManagedPool create(PoolBuildRequest request) throws SQLException;
}

public interface ManagedPool extends AutoCloseable {
    Connection borrow() throws SQLException;

    void beginDrain();

    int activeConnections();

    int idleConnections();

    boolean isClosed();

    void forceClose();
}
```

`ManagedPool.beginDrain()` 必须保证：

- 后续 `borrow()` 被拒绝。
- 不再创建使用该代际账号的物理连接。
- 空闲物理连接被销毁。
- 已借出连接允许继续使用，并在归还时物理关闭。

不满足该契约的第三方连接池适配器不得注册。

### 13.2 HikariCP

- 新账号创建新的 `HikariDataSource`，不在原池上分别调用 username/password setter。
- 候选池校验成功后原子切流。
- 排空时先阻止 SDK 新借用，再使用公开管理 API 标记连接软淘汰。
- 适配器必须阻止排空池补充 minimumIdle；相关行为需按支持的 Hikari 版本做集成测试。
- 活跃连接归还后由 Hikari 关闭。

### 13.3 Druid

- 禁止反射修改 `DruidAbstractDataSource.username`。
- 每次账号版本变化创建新的 `DruidDataSource`。
- 排空通过适配器和连接代理完成，不依赖内部私有字段。
- 如果目标 Druid 版本无法仅通过公开 API 满足 `beginDrain()` 契约，应升级兼容版本或在适配器层实现明确的连接失效机制，不能继续使用反射兜底。

### 13.4 DBCP2

- 不再把初始化后的 `setUsername/setPassword` 作为轮转手段。
- 新账号创建新的 `BasicDataSource` 代际。
- 排空代际通过公开的连接失效/池关闭能力处理。
- `restart()` 只能作为创建新代际内部实现参考，不能在业务正在使用的同一实例上硬重启。

### 13.5 多个排空代际

当 A 尚未排空又发生 B -> A 的下一轮切换时，两个 A 仍是不同 `generationId`。SDK 维护排空代际集合，不按用户名合并。

`1.1.0` 中每个排空代际都独立受 `drainTimeoutMs` 约束并在到期后强制关闭；尚未提供公开的 `maxDrainingGenerations` 配置。快速连续轮转场景必须在真实集成测试中检查瞬时连接预算，后续版本再评估数量上限。

### 13.6 排空策略

`1.1.0` 只提供有界的强制关闭策略：上一代活跃连接在 `drainTimeoutMs` 内可自然归还，超时后连接池被关闭。当前没有 `DrainTimeoutAction` 公共枚举，也不支持无限 `KEEP_WAITING`。

SDK 默认值与生产建议：

| 参数 | SDK 默认值 | 生产建议 | 说明 |
|---|---:|---:|---|
| `drainTimeoutMs` | 30000 | 120000 | 按业务最长事务调整，给在途请求留出归还时间 |
| `validationTimeoutMs` | 5000 | 5000 | 候选账号连通性校验上限 |

长事务业务应显式增大 `drainTimeoutMs`。无限等待会提高连接泄漏和账号禁用后的失败风险，因此不属于当前版本支持范围。

## 14. 并发设计

### 14.1 核心对象

- `volatile SnapshotState currentState`：当前 SSM 账号快照和 generationId。
- `credentialLock`：串行执行 watcher 与认证失败触发的候选准备和发布，实现 single-flight。
- `PoolGenerationManager.active`：当前业务连接池代际，借用和发布在同一代际锁内完成。
- `PoolGenerationManager.draining`：跟踪多个排空代际，每个代际独立受超时约束。
- 独立 watcher scheduler、drain scheduler 和 callback executor；watcher 与 callback executor 沿用现有可注入能力。

### 14.2 竞态处理

| 竞态 | 处理 |
|---|---|
| 多线程同时认证失败 | 只有一个线程刷新；其他线程观察 generationId 后复用结果 |
| watcher 与认证失败同时刷新 | 使用同一个 `credentialLock` 串行刷新 |
| 业务借用与切流并发 | 借用和 active 引用切换在同一代际锁内完成 |
| SDK 关闭时正在创建候选池 | 设置 CLOSED，取消任务，候选创建完成后立即关闭且不发布 |
| 连续两个版本快速到达 | 按 SSM 当前版本收敛；过期候选在发布前重新比较并关闭 |
| 同版本内容异常变化 | 指纹检测后切换并发出一致性告警 |

## 15. 健康状态、事件与指标

### 15.1 健康状态

`1.1.0` 继续使用兼容的 `isHealthy()` 和 `DynamicSecretRotationDb.HealthCheckResult`，包含关闭状态、当前用户、watcher 连续失败数和最后错误。独立 `RotationHealthStatus` 枚举及更丰富的 generation 详情留待后续兼容版本设计。健康信息不得包含密码、JDBC 完整 URL 或原始 SecretString。

### 15.2 新事件 API

```java
public final class RotationEvent {
    private final String secretName;
    private final String databaseType;
    private final String fromGenerationId;
    private final String toGenerationId;
    private final RotationTrigger trigger;
    private final long occurredAtEpochMillis;
    private final long validationDurationMs;
}
```

新事件不包含账号密码。用户名也默认不进入指标标签，避免敏感信息和高基数。

现有 `CredentialChangeListener` 在 `1.x` 保留以满足二进制和行为兼容，但标记废弃。兼容适配只在切换回调期间传递切换前后的快照，不保存历史账号集合；`2.0.0` 删除该接口。

### 15.3 建议指标

以下是后续 Micrometer 集成建议，不是 `1.1.0` 已内置指标：

- `ssm_rotation_secret_fetch_total{result}`
- `ssm_rotation_switch_total{database_type,pool_type,result,trigger}`
- `ssm_rotation_switch_duration_ms`
- `ssm_rotation_auth_refresh_total{result}`
- `ssm_rotation_draining_generations`
- `ssm_rotation_draining_active_connections`
- `ssm_rotation_drain_timeout_total{pool_type}`
- `ssm_rotation_last_success_timestamp_seconds`

SDK 核心不强制绑定 Micrometer。`1.1.0` 先提供只读状态和事件，Spring 自动指标注册留待后续版本。

## 16. 配置示例

### 16.1 Java 推荐 API

```java
DatabaseConnectionConfig database = DatabaseConnectionConfig.builder()
        .databaseType(DatabaseTypes.POSTGRESQL)
        .host("pg.example.internal")
        .databaseName("orders")
        // port 省略时使用 PostgreSQL 默认端口 5432
        .jdbcProperty("sslmode", "verify-full")
        .connectTimeoutSeconds(5)
        .socketTimeoutSeconds(30)
        .build();

RotatingDataSource dataSource = RotatingDataSource.builder()
        .ssmAccount(SsmAccount.withCamRole("ssm-role", "ap-guangzhou"))
        .secretName("orders-db-secret")
        .database(database)
        .pool(PoolConfig.hikari().maximumPoolSize(20).build())
        .rotation(RotationPolicy.builder()
                .watchIntervalMs(10000)
                .validationTimeoutMs(5000)
                .drainTimeoutMs(120000)
                .build())
        .build();
```

### 16.2 Spring Boot PostgreSQL

```yaml
ssm:
  rotation:
    enabled: true
    credential:
      type: CAM_ROLE
      role-name: ssm-role
      region: ap-guangzhou
    datasource:
      secret-name: orders-db-secret
      pool-type: HIKARI
      watch-interval-ms: 10000
      db:
        type: postgresql
        ip: pg.example.internal
        port: 5432
        name: orders
        connect-timeout-seconds: 5
        socket-timeout-seconds: 30
        jdbc-properties:
          sslmode: verify-full
      rotation:
        validation-timeout-ms: 5000
        drain-timeout-ms: 120000
        drain-timeout-action: FORCE_CLOSE
```

### 16.3 Spring Boot SQL Server

```yaml
ssm:
  rotation:
    enabled: true
    credential:
      type: CAM_ROLE
      role-name: ssm-role
      region: ap-guangzhou
    datasource:
      secret-name: reporting-db-secret
      pool-type: DBCP
      db:
        type: sqlserver
        ip: sqlserver.example.internal
        port: 1433
        name: reporting
        jdbc-properties:
          encrypt: "true"
          trustServerCertificate: "false"
```

### 16.4 现有 MySQL 配置

现有配置不增加任何字段，继续按 MySQL 处理：

```yaml
ssm:
  rotation:
    enabled: true
    secret-name: mysql-secret
    db:
      ip: mysql.example.internal
      port: 3306
      name: orders
```

## 17. 向后兼容设计

### 17.1 兼容范围

| 维度 | `1.1.0` 要求 |
|---|---|
| 源码兼容 | 现有公开类、方法、builder 方法继续编译 |
| 二进制兼容 | 使用 `1.0.2` 编译的业务可直接替换 JAR 运行 |
| 配置兼容 | 未配置数据库类型时仍为 MySQL，现有属性名和默认值不变 |
| 行为兼容 | MySQL JDBC URL、超时和认证失败刷新保持原语义 |
| Secret 兼容 | 继续使用 `UserName`、`Password` |
| 依赖兼容 | Java 8、SLF4J 1.7、Spring Boot 2.7 基线不变 |

### 17.2 Lombok 构造器风险

`DbConfig`、`DynamicSecretRotationConfig`、`SsmRotationDataSourceOptions` 等公开类使用 `@AllArgsConstructor`。直接增加字段会改变生成的构造器描述符，导致 `NoSuchMethodError`。

实施要求：

1. 移除公开配置类上的 Lombok `@AllArgsConstructor`。
2. 显式保留 `1.0.2` 的全部构造函数签名和参数顺序。
3. 新字段通过 builder、setter 或新的命名工厂方法暴露。
4. 新增构造器不能与旧构造器产生含糊重载。

### 17.3 端口兼容

- 旧 QuickStart 的 `port=3306` 默认值必须保留。
- 旧 `DbConfig` 继续要求合法显式端口。
- 新 `DatabaseConnectionConfig.port` 使用可空 `Integer`，为空时才解析方言默认端口。
- PostgreSQL、SQL Server 使用旧 QuickStart API 时，文档要求显式设置端口。
- Spring `DbProperties` 保留现有 `getPort()/setPort(Integer)` 签名；内部记录端口是否由用户显式设置，自动装配通过 `resolvePort(dialect)` 解析默认值。
- 不能把数值 `3306` 推断为“未设置”，因为其他数据库可能合法监听该端口。

### 17.4 旧类迁移

| 现有类 | `1.1.0` 处理 |
|---|---|
| `DynamicSecretRotationDb` | 保留；内部委托新方言和当前账号快照核心，默认 MySQL |
| `DbConfig` | 保留；新增可选 databaseType/jdbcProperties 时显式保留旧构造器 |
| `SsmRequester.getCurrentAccount` | 保留；委托新 snapshot API |
| `SsmRotationHikariDataSource` | 保留类名和 builder；内部改为代际池 |
| `SsmRotationDruidDataSource` | 保留类名和 builder；移除反射轮转 |
| `SsmRotationDbcpDataSource` | 保留类名和 builder；移除初始化后原地修改账号 |
| `CredentialChangeListener` | 保留并废弃；新增不含密码的 `RotationListener` |
| `SsmRotationDataSourceFactory` | 保留现有方法；增加接受新配置模型的重载 |

### 17.5 `DataSource#getConnection(user, password)`

现有三个包装类继续委托底层池，以免在 `1.1.0` 改变既有行为。新 `RotatingDataSource` 的该重载抛出 `SQLFeatureNotSupportedException`，因为调用方传入账号会绕过 SSM 轮转语义。`2.0.0` 再统一行为。

### 17.6 兼容性门禁

CI 增加：

- `japicmp` 或 Revapi，以 Maven Central/Git tag 的 `1.0.2` JAR 为基线。
- 旧版 README 示例源码编译测试。
- 旧版 Spring 配置绑定测试。
- Java 8/11/17/21 测试矩阵。
- Maven `dependency:analyze`，确保新 JDBC 驱动不意外传递。

## 18. 依赖与发布形态

### 18.1 JDBC 驱动

以下驱动保持 `provided` 或 `optional`，由业务选择引入：

```xml
<!-- PostgreSQL -->
<dependency>
  <groupId>org.postgresql</groupId>
  <artifactId>postgresql</artifactId>
  <version>42.7.13</version>
</dependency>

<!-- SQL Server, Java 8 -->
<dependency>
  <groupId>com.microsoft.sqlserver</groupId>
  <artifactId>mssql-jdbc</artifactId>
  <version>13.4.0.jre8</version>
</dependency>
```

SDK 不传递多个数据库驱动，避免驱动版本冲突和无用体积。选择某数据库但 classpath 缺少驱动时，启动阶段给出包含数据库类型、驱动类名和 Maven 坐标的明确错误，不输出连接信息。

### 18.2 Maven 模块

`1.1.0` 保持单一坐标：

```text
com.tencentcloudapi:ssm-rotation-sdk-java:1.1.0
```

方言只通过驱动类名和 JDBC 标准接口实现，不在主代码中 import 驱动厂商类。未来第三方方言单独发布扩展 JAR。

连接池适配器拆分为独立 artifact 会影响现有用户类路径，推迟到 `2.0.0` 评估。

## 19. 安全设计

1. 只从 SSM 获取当前账号，不读取 Previous。
2. SecretString、password 和完整 JDBC URL 永不记录。
3. 新事件不暴露 `DbAccount`。
4. 账号比较使用进程内 HMAC 指纹，指纹不输出。
5. `jdbcProperties` 禁止覆盖 username/password、host、port、databaseName。
6. SQL Server 默认启用证书校验；关闭校验需要显式配置。
7. SPI 使用 `ServiceLoader`，其实现代码与业务代码具有相同 JVM 权限；仅加载可信依赖。
8. 关闭候选或排空代际后立即清除 SDK 对账号快照的强引用。
9. Java `String` 和 JDBC 驱动内部可能在 GC 前保留账号字符串，这是 Java/JDBC 模型的客观限制；SDK 不额外缓存历史账号或放入静态对象。
10. 异常包装保留原始 `SQLException` 为 cause 或 suppressed，不拼接密码和 SecretString。

## 20. 可用性与轮转编排约束

SDK 能否无中断切换依赖数据库侧 A/B 账号重叠窗口。必须满足：

```text
accountOverlapWindow
  > watchInterval
  + secretFetchWorstCase
  + candidatePoolCreateTimeout
  + validationTimeout
  + drainTimeout
  + safetyMargin
```

建议：

- watcher 默认 10 秒并带初始抖动。
- SSM 轮转服务在 B 成为 Current 后，不立即禁用 A。
- A 的有效窗口至少覆盖 SDK 最大探测和排空时间。
- 应用实例较多时，安全余量要覆盖轮询抖动、网络尾延迟和连接池预热。
- 数据库连接上已经开始的事务不由 SDK 重放；账号禁用策略必须允许其自然结束。

## 21. 测试方案

### 21.1 单元测试

- 三种方言的 URL、默认端口、属性、IPv6、特殊字符和 timeout 单位。
- SQLState、vendor code、nextException/cause 链认证错误识别。
- `VersionId` 优先级和指纹兜底。
- 同版本内容变化、不同版本内容相同。
- SPI 加载、别名、重复注册和显式覆盖。
- 配置属性优先级和敏感字段覆盖拒绝。
- single-flight、CAS、关闭竞态、快速连续轮转。
- legacy constructor 和 builder 行为。

### 21.2 集成测试矩阵

使用 Testcontainers：

| 数据库 | JDBC 直连 | Hikari | Druid | DBCP2 |
|---|---:|---:|---:|---:|
| MySQL | 必测 | 必测 | 必测 | 必测 |
| PostgreSQL | 必测 | 必测 | 必测 | 必测 |
| SQL Server | 必测 | 必测 | 必测 | 必测 |

每个池至少验证：

1. A 为 Current，建立空闲和活跃连接。
2. SSM mock 切换到 B，username/password 同时变化。
3. B 候选池校验后原子切流。
4. 新借用只使用 B。
5. A 空闲连接被关闭。
6. A 活跃连接可完成 SQL，归还后关闭。
7. A 被数据库侧禁用后，SDK 不再尝试使用 A 新建物理连接。
8. B 校验失败时保持 A 活跃代际，不读取 Previous。
9. A -> B -> A 快速轮转时按 VersionId 区分代际。
10. drain timeout 和 SDK close 无线程、连接泄漏。

### 21.3 故障注入

- SSM 超时、限流、返回空 SecretString、JSON 缺字段。
- 数据库 DNS 失败、端口拒绝、TLS 校验失败。
- B 账号密码错误、无 database 权限、账号锁定。
- watcher executor 拒绝任务。
- 候选创建期间 SDK close。
- 高并发认证失败触发，确认只执行一次 SSM 刷新和一次有效切换。

### 21.4 性能与资源

- 轮转前后 `getConnection()` P50/P99。
- 100、500、1000 并发借还连接压力。
- 切换期间最大数据库连接数和临时双池资源放大。
- 24 小时多轮 A/B 切换，检查线程、堆、连接数稳定性。
- 候选预热连接数不得突破数据库连接预算。

## 22. 验收标准

1. `1.0.2` MySQL 示例不修改源码即可升级运行。
2. PostgreSQL、SQL Server 在 JDBC/Hikari/Druid/DBCP2 四种模式全部通过集成测试。
3. SDK 代码和网络请求中不存在 `SSM_Previous`。
4. 切流后不再创建使用切换前账号的物理连接。
5. 候选校验失败不影响当前已建立连接，不发生错误回退取密。
6. A/B/A 使用不同 VersionId 时能形成三个不同连接代际。
7. `japicmp`/Revapi 对 `1.0.2` 无非豁免的二进制破坏。
8. 日志、事件、指标扫描不包含 password 或 SecretString。
9. 所有后台执行器、候选池和排空池均能在 close 后释放。
10. README、Javadoc、Spring 配置元数据、示例和变更日志完成同步。

## 23. 实施计划

当前进度：阶段 1、2 的代码与单测已完成；阶段 3 的连接池代际代码已完成，真实 3 x 4 集成矩阵待执行；阶段 4 的 Spring、配置元数据、README、升级指南和示例已完成，beta 灰度与正式发布待执行。

### 阶段 1：兼容基线和核心抽象

- 冻结 `1.0.2` 公共 API 基线并接入 japicmp/Revapi。
- 引入 `DatabaseConnectionConfig`、`DatabaseDialect`、registry。
- 重构 `SsmRequester` 保留 VersionId。
- 将现有 MySQL 逻辑迁移为 `MySqlDialect`，确保行为不变。

### 阶段 2：新增数据库

- 实现 PostgreSQL、SQL Server 方言。
- 增加驱动缺失诊断、配置校验和直接 JDBC 集成测试。
- 完成结构化 `jdbcProperties` 和 `paramStr` 兼容。

### 阶段 3：连接池代际切换

- 实现 `RotationCoordinator`、generation gate 和 drain policy。
- 重构 Hikari、Druid、DBCP2 适配器。
- 删除 Druid 反射和 DBCP 原地账号更新。
- 完成 3 x 4 集成测试矩阵和并发故障测试。

### 阶段 4：Spring、文档与发布

- 增加 `db.type`、`jdbc-properties`、`rotation.*` 配置。
- 更新单/多数据源自动装配和配置元数据。
- 增加 PostgreSQL、SQL Server 示例。
- 发布 `1.1.0-beta.1` 灰度验证，再发布 `1.1.0`。

## 24. 版本策略

| 版本 | 内容 |
|---|---|
| `1.1.0-beta.1` | 三数据库、三连接池试点，API 冻结前验证 |
| `1.1.0` | 向后兼容正式版 |
| `1.1.x` | 缺陷修复、方言兼容增强，不改变公共语义 |
| `1.x` | 保留旧构造器、`paramStr`、legacy listener |
| `2.0.0` | 才允许移除废弃 API、统一 DataSource credential overload、评估模块拆分 |

## 25. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 连接池公开 API 无法完整支持排空 | 上一代连接可能重新入池或补充连接 | 适配器代理 + 集成测试证明契约；不使用反射 |
| 双池短时增加连接数 | 触发数据库连接上限 | 控制候选预热数、暴露指标、预留轮转连接预算 |
| 账号重叠窗口不足 | A 已禁用、B 尚未就绪 | 明确时间不等式并由轮转服务保障 |
| `VersionId` 响应异常 | 漏检或重复切换 | VersionId + HMAC 指纹双判定 |
| Lombok 生成 API 变化 | 下游出现 `NoSuchMethodError` | 显式保留旧构造器 + japicmp 门禁 |
| SQL Server TLS 配置不正确 | 新接入失败或不安全 | 安全默认值、明确诊断和示例 |
| 未来数据库差异扩大 | 核心出现大量条件分支 | 所有厂商逻辑限制在 dialect，实现 ServiceLoader SPI |

## 26. 决策状态

| 决策 | 当前结论 |
|---|---|
| 推荐 API | 使用 `RotatingDataSource`，保留现有三个池包装类 |
| 排空策略 | SDK 默认 `30s + FORCE_CLOSE`，生产长事务建议显式配置 120s |
| SQL Server 认证 | 第一阶段只支持 SQL Authentication，默认严格 TLS 校验 |
| 旧监听器 | `CredentialChangeListener` 在 `1.x` 废弃，`2.0.0` 再删除 |
| 数据库类型 | 开放字符串标识 + `DatabaseDialect` + `ServiceLoader`，不使用封闭枚举 |
| SSM 版本 | 只读取 `SSM_Current`，优先以实际 VersionId 区分连接代 |
| 待确认项 | 试点环境需提供三数据库 A/B 双账号、连接数观测和账号禁用操作能力 |

## 27. 参考资料

- Java `ServiceLoader`：<https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ServiceLoader.html>
- JDBC `DataSource`：<https://docs.oracle.com/javase/tutorial/jdbc/basics/sqldatasources.html>
- HikariCP 配置与管理：<https://github.com/brettwooldridge/HikariCP>
- Apache DBCP2 `BasicDataSource`：<https://commons.apache.org/proper/commons-dbcp/apidocs/org/apache/commons/dbcp2/BasicDataSource.html>
- PostgreSQL JDBC 使用文档：<https://jdbc.postgresql.org/documentation/use/>
- PostgreSQL SQLState：<https://www.postgresql.org/docs/16/errcodes-appendix.html>
- SQL Server JDBC 连接属性：<https://learn.microsoft.com/en-us/sql/connect/jdbc/setting-the-connection-properties?view=sql-server-ver17>
- SQL Server 18456：<https://learn.microsoft.com/en-us/sql/relational-databases/errors-events/mssqlserver-18456-database-engine-error?view=sql-server-ver17>
- MySQL Connector/J 网络属性：<https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-networking.html>
- Semantic Versioning：<https://semver.org/>
