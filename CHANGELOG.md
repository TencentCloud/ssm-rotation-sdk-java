# Changelog

本项目的所有重要变更将记录在此文件中。

格式基于 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.0.0/)，
本项目遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [1.1.1] - 2026-12-15

### 新增

- 新增 `OIDC` 认证类型，支持通过腾讯云 Java SDK 的 OIDC Provider 使用 TKE 风格的环境变量和 Token 文件获取、刷新角色临时凭据。
- `SsmAccount.withOidc(region)`、QuickStart `.oidc()` 和 Spring Boot `credential.type: oidc` 支持选择 OIDC。
- 支持为 `OIDC` 配置自定义 STS 接入点（`SsmAccount.withStsEndpoint`、QuickStart `.stsEndpoint`、Spring Boot `ssm.rotation.credential.sts-endpoint` 及环境变量 `TKE_STS_ENDPOINT`），解决无公网出口 Pod 访问 STS 超时问题。

### 修复

- 修复 `DynamicSecretRotationDb` 初始化快照与 watcher 竞态、关闭时并发重调度、过时 watcher 回滚问题，以及构造失败时误关闭调用方自定义 executor 的问题。
- 修复连接池构建失败时的资源泄漏，隔离 HikariCP 模板配置防止跨代污染，修正 Druid 丢弃连接计数，优化 `PoolGenerationManager` 提前排空时的超时任务取消。
- 修复 OIDC Token 文件内容首尾空白处理、异常根因保留，并为 SSM HTTP 客户端补充默认连接与读取超时配置；升级腾讯云 SDK 依赖至 `3.1.1510`。
- 修复 Spring Boot 多数据源配置校验与清理、敏感字段 `toString`/日志脱敏、未配置端口时的方言默认端口回退及 SQL Server 认证错误码识别。

### 兼容

- 保留现有 `CAM_ROLE`、`TEMPORARY`、`PERMANENT` 认证入口及枚举顺序，保持与 `1.0.2` 的源码和二进制兼容。

## [1.1.0] - 2026-08-28

### 新增

- 内置 MySQL、PostgreSQL、SQL Server 方言，支持 `DatabaseDialect` + `ServiceLoader` 扩展其他数据库
- 新增 `DatabaseConnectionConfig`、`PoolConfig`、`RotationPolicy` 和推荐入口 `RotatingDataSource`
- SSM 读取结果保留实际 `VersionId`，新增不包含账号密码的 `RotationEvent` / `RotationListener`
- Spring Boot 与 QuickStart 支持 `databaseType`、结构化 `jdbcProperties`、候选验证和连接代排空配置

### 变更

- HikariCP、Druid、DBCP2 改为独立连接代轮转：候选池验证成功后原子切换，上一连接代排空后关闭
- SDK 仅读取 `SSM_Current`；双账号 A/B 轮转不使用 `SSM_Previous`，也不提供账号回退
- Druid 不再反射修改已初始化数据源，DBCP2 不再原地修改初始化后的账号密码
- DBCP2 新增 `customBasicDataSourceFactory`，以公开工厂契约保留每代自定义连接属性，不读取池内部字段
- PostgreSQL 与 SQL Server 驱动保持 `provided`，由使用方按数据库类型引入

### 兼容

- 保留 1.0.2 的 `DbConfig`、`DynamicSecretRotationConfig`、`SsmRotationDataSourceOptions` 构造器描述符
- 旧 MySQL API、QuickStart 默认端口 3306 和三个连接池包装类继续可用
- `CredentialChangeListener` 保留但已废弃，新代码应使用 `RotationListener`

### 测试

- 增加方言、认证错误分类、版本快照、候选失败不切换、连接代排空和公共 API 兼容测试
- 增加 `ServiceLoader` 方言发现、注册冲突和 Spring 配置元数据打包测试
- 增加 `japicmp` 兼容 profile，以 Maven Central `1.0.2` 为源码和二进制兼容门禁

### 文档

- README 补充三数据库完整配置、推荐配置模型、升级兼容和发布前验证说明
- 新增 `1.0.x -> 1.1.0` 升级指南和第三方数据库方言扩展指南
- 补充推荐 API、方言 SPI、轮转事件和账号快照 Javadoc
- JAR 新增 Spring Boot 配置元数据和数据库类型 IDE 提示
- Spring Boot Demo 改用三数据库通用验证 SQL，并补充轮转验收步骤

### 构建

- GPG 签名仅在 `release` profile 启用，普通 `install` 与示例构建不再依赖本机 GPG

## [1.0.2] - 2026-07-15

### 文档

- **README import 路径修正**：示例代码中 `com.tencentcloudapi.ssm.rotation.datasource` 包路径错误，实际为 `com.tencentcloudapi.ssm.rotation.db.hikari`
- **README 目录结构修正**：项目结构树中连接池封装目录名 `datasource` 应为 `db`

## [1.0.1] - 2026-04-16

### 修复

- **多数据源部分失败资源泄漏**：`SsmRotationQuickStart.MultiBuilder.build()` 和 `SsmRotationAutoConfiguration` 创建多数据源时，若中途某个数据源创建失败，已创建的数据源（含 Watcher 线程和连接池）现在会被正确关闭，防止线程泄漏
- **构造函数失败线程泄漏**：`DynamicSecretRotationDb` 构造函数中 `fetchAccount()` 或 `startWatcher()` 失败时，`credentialChangeExecutor` 线程池现在会被正确关闭
- **关闭时凭据变更回调静默丢弃**：`DynamicSecretRotationDb.notifyCredentialChanged()` 在 SDK 关闭后收到凭据变更时，增加 `log.info` 日志记录，便于排查问题
- **DBCP evict 不彻底**：`SsmRotationDbcpDataSource` 凭据轮转时 `evict()` 仅逐出满足空闲时间条件的连接，现改为先将 `minIdle` 临时置 0 再 evict，确保所有旧凭据空闲连接被清除
- **getConnection 多余锁竞争**：`DynamicSecretRotationDb.getConnection()` 移除多余的 `synchronized(credentialLock)`，`currentAccount` 为 volatile 字段，直接读取即可保证可见性
- **Druid Spring Boot Starter 兼容**：修复 `druid-spring-boot-starter` 场景下 `DruidAbstractDataSource.setUsername()` 抛出 `UnsupportedOperationException` 的问题，改用反射方式设置用户名和密码

## [1.0.0] - 2026-04-02

首次发布。

### 新增

- **凭据自动轮转**：自动从 SSM 获取数据库凭据，定期监控凭据变化并更新数据库连接
- **三种认证方式**：CAM_ROLE（推荐）、TEMPORARY、PERMANENT
- **连接池支持**：内置 HikariCP / Druid / DBCP2 三种连接池封装，线程安全管理
- **平滑换凭据**：凭据轮转时旧连接池平滑过渡，在途连接不会被强行中断
- **指数退避**：Watcher 连续失败后自动增大轮询间隔，避免频繁请求 SSM 服务
- **健康检查 API**：提供 `isHealthy()` 与 `getHealthCheckResult()` 接口
- **统一异常模型**：`SsmRotationException` 定义 7 个错误码常量，便于调用方分类处理
- **Spring Boot Auto-Configuration**：支持 `ssm.rotation.*` 配置驱动，单数据源最简接入与多数据源显式接入（Boot 2/3 兼容）
- **非 Spring 快速接入**：提供 `SsmRotationQuickStart` 工具类，支持不依赖 Spring 的单/多数据源快速构建
- **凭据变更回调**：支持 `CredentialChangeListener`，可注入自定义执行器
- **自定义调度器**：支持注入业务侧 `ScheduledExecutorService` 复用线程池
- **自定义 SSM 接入点**：支持配置自定义 endpoint
- **额外 JDBC 参数透传**：通过 `paramStr` 传递任意 JDBC 连接参数

### 测试

- **核心单测补齐**：新增 `DynamicSecretRotationDbTest`、`SsmRequesterTest`，覆盖重试刷新与 SSM 请求核心路径

### 构建与 CI

- **开源 CI 与发布准备**：新增 GitHub Actions CI；`pom.xml` 补充 Sonatype staging 与 GPG 签名（`release` profile）配置
- **JDK 兼容策略明确化**：构建约束调整为允许 JDK `8-21`，避免误用不在验证范围内的 JDK 导致编译链兼容问题
- **CI JDK 矩阵扩展**：从 `8/11` 扩展到 `8/11/17/21`，以"Java 8 运行兼容 + 多 LTS 构建验证"为开源基线

### 文档

- **必选依赖表**：README 新增 MySQL/Hikari/Druid/DBCP2 的业务侧必选 Maven 依赖与 scope 说明
- **线程池注入说明**：README 补充自定义 `watchScheduler` 与 `credentialChangeExecutor` 的配置示例
- **示例文档同步**：examples/README 移除 C3P0 场景并注明开源版支持范围
- **文档结构重写**：README 与 examples/README 重构为"最小接入 + 差异化参数 + 常见坑"结构，提升接入可读性
- **链接规范化**：README 本地绝对路径链接改为仓库相对路径
- **包级文档补齐**：新增各核心包 `package-info.java`
