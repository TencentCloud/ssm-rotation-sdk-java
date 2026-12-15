# SSM Rotation SDK for Java

[![Maven Central](https://img.shields.io/maven-central/v/com.tencentcloudapi/ssm-rotation-sdk-java)](https://search.maven.org/artifact/com.tencentcloudapi/ssm-rotation-sdk-java)
[![Java](https://img.shields.io/badge/Java-8%2B-blue)](https://www.oracle.com/java/)
[![License](https://img.shields.io/github/license/TencentCloud/ssm-rotation-sdk-java)](LICENSE)
[![CI](https://github.com/TencentCloud/ssm-rotation-sdk-java/actions/workflows/ci.yml/badge.svg)](https://github.com/TencentCloud/ssm-rotation-sdk-java/actions/workflows/ci.yml)

腾讯云凭据管理服务（SSM）轮转 SDK，支持数据库凭据自动轮转。

## 功能特性

- 自动从 SSM 获取数据库凭据
- 定期监控 `SSM_Current`，按独立连接代切换连接池
- 内置 MySQL、PostgreSQL、SQL Server，支持通过 `DatabaseDialect` SPI 扩展
- 线程安全的连接池管理（支持 HikariCP / Druid / DBCP2）
- 支持多种凭据认证方式
- 健康检查 API
- 候选连接代先验证后切换，上一连接代排空后关闭
- 指数退避：Watcher 连续失败后自动增大轮询间隔，避免频繁请求 SSM 服务
- Spring Boot Auto-Configuration 支持（单数据源 / 多数据源）

## 认证方式

| 方式 | 工厂方法 | 说明 | 推荐 |
|------|----------|------|------|
| **CAM_ROLE** | `SsmAccount.withCamRole()` | CVM 实例角色（元数据服务自动获取临时凭据） | ✅ 推荐 |
| **OIDC** | `SsmAccount.withOidc()` | TKE Pod OIDC 身份（云 SDK 获取并刷新临时凭据） | ✅ 推荐 |
| **TEMPORARY** | `SsmAccount.withTemporaryCredential()` | 临时 AK/SK/Token（需自行管理刷新） | ⚠️ 可选 |
| **PERMANENT** | `SsmAccount.withPermanentCredential()` | 固定 AK/SK（存在泄露风险） | ❌ 不推荐 |

> 使用 CAM 角色前需为 CVM 绑定 CAM 角色：[CVM 绑定角色](https://cloud.tencent.com/document/product/213/47668)


### TKE Pod OIDC 认证

在腾讯云 CAM 配置 OIDC 身份提供商和角色信任策略，授予角色访问目标 SSM 凭据所需的最小权限，并为 Pod 配置 OIDC 身份。

#### 1. 环境变量要求（为什么代码里不需要传角色？）

腾讯云 Java SDK 的 `OIDCRoleArnProvider` 固定从以下 Pod 环境变量读取目标角色与身份信息，因此 **Java 代码和 `application.yml` 中只需开启 `oidc` 模式，无需在代码中传入角色参数**：

| 环境变量 | 必填 | 说明 |
|---|---|---|
| `TKE_REGION` | ✅ | 腾讯云 STS 服务地域（如 `ap-guangzhou`） |
| `TKE_PROVIDER_ID` | ✅ | 腾讯云 CAM 中创建的 OIDC 身份提供商名称/ID |
| `TKE_ROLE_ARN` | ✅ | 目标扮演的**腾讯云 CAM 角色 ARN**（如 `qcs::cam::uin/100012345:roleName/ssm-oidc-role`） |
| `TKE_WEB_IDENTITY_TOKEN_FILE` | ✅ | Pod 内挂载、由 Kubelet 定期刷新的 OIDC JWT Token 文件路径 |
| `TKE_STS_ENDPOINT` | ❌ | 可选：自定义 STS 接入点域名（当未在代码/配置文件显式指定 `stsEndpoint` 时生效） |

- **腾讯云 TKE 环境**：为 `ServiceAccount` 绑定腾讯云 OIDC 角色注解后，TKE Webhook 会在 Pod 启动时**自动注入**前 4 项 `TKE_*` 环境变量并挂载 Token 文件，业务无需手动声明环境变量。
- **非腾讯云容器环境（如 AWS EKS、阿里云 ACK、自建 K8s）**：**同样支持使用**，但因为非 TKE 集群不会自动注入 `TKE_*` 前缀的环境变量（例如 EKS 自动注入的是 `AWS_WEB_IDENTITY_TOKEN_FILE` 和 `AWS_ROLE_ARN`），**必须在 Pod Deployment YAML 中手动配置上述 4 个 `TKE_*` 环境变量**（见下方第 4 节跨云配置说明）。

#### 2. 域名（Endpoint）使用场景说明

OIDC 模式下一次完整的凭据获取包含两步网络调用：**① 向腾讯云 STS 换取角色临时凭据（`AssumeRoleWithWebIdentity`）** → **② 用临时凭据向腾讯云 SSM 拉取数据库账号密码（`GetSecretValue`）**。两个服务的域名相互独立、按场景组合配置：

| 网络环境场景 | SSM 域名（`endpoint`） | STS 域名（`sts-endpoint` / `stsEndpoint`） | 说明 |
|---|---|---|---|
| **场景一：Pod 具备公网出口（默认）** | 不配置（默认 `ssm.tencentcloudapi.com`） | 不配置（默认 `sts.tencentcloudapi.com`） | 保持默认配置即可，无需指定任何自定义域名 |
| **场景二：腾讯云 VPC 纯内网 Pod（无公网出口 / NAT）** | `ssm.internal.tencentcloudapi.com` | `sts.internal.tencentcloudapi.com` | **推荐生产内网配置**。若只配了 SSM 内网域名而未配 STS 内网域名，Pod 在第一步请求公网 STS 时就会连接超时 |
| **场景三：跨云（如 EKS）专线 / 私有代理接入** | 专线可达的 SSM 内网域名或代理域名 | 专线可达的 STS 内网域名或代理域名 | 若跨云 Pod 走公网访问腾讯云 API，保持默认公网域名；若禁公网走云联网/专线，需同时配置两个内网/代理域名 |

> **STS 域名生效优先级**：代码/配置文件显式指定的 `stsEndpoint`（`ssm.rotation.credential.sts-endpoint`） > 环境变量 `TKE_STS_ENDPOINT` > 云 SDK 默认公网域名 `sts.tencentcloudapi.com`。

#### 3. SDK 使用方式示例

**方式一：Spring Boot 配置文件（推荐）**

```yaml
ssm:
  rotation:
    enabled: true
    credential:
      type: oidc
      region: ap-guangzhou                           # SSM 凭据所在地域；STS 地域由 TKE_REGION 指定
      # 无公网出口的内网 Pod 请同时配置以下两个内网域名（有公网出口可省略）：
      endpoint: ssm.internal.tencentcloudapi.com     # 可选：自定义 SSM 接入点域名
      sts-endpoint: sts.internal.tencentcloudapi.com # 可选：自定义 OIDC 的 STS 接入点域名
    secret-name: your-secret-name
    db:
      ip: mysql.internal
      name: your-database
```

**方式二：使用 `SsmAccount` + `RotatingDataSource`（Java 编程式）**

```java
// 1. 默认公网接入（Pod 有公网出口）
SsmAccount ssmAccount = SsmAccount.withOidc("ap-guangzhou");

// 2. VPC 纯内网接入（Pod 无公网出口，分别指定 SSM 与 STS 内网域名）
SsmAccount internalSsmAccount = SsmAccount.withOidc("ap-guangzhou")
        .withEndpoint("ssm.internal.tencentcloudapi.com")
        .withStsEndpoint("sts.internal.tencentcloudapi.com");

RotatingDataSource dataSource = RotatingDataSource.builder()
        .ssmAccount(internalSsmAccount)
        .secretName("your-secret-name")
        .database(DatabaseConnectionConfig.builder()
                .databaseType(DatabaseTypes.MYSQL)
                .host("mysql.internal")
                .databaseName("your-database")
                .build())
        .build();
```

**方式三：使用 `SsmRotationQuickStart`（非 Spring 快速构建）**

```java
DataSource ds = SsmRotationQuickStart.single()
        .region("ap-guangzhou")
        .oidc()
        .endpoint("ssm.internal.tencentcloudapi.com")     // 可选：SSM 内网域名
        .stsEndpoint("sts.internal.tencentcloudapi.com")  // 可选：STS 内网域名
        .secretName("your-secret-name")
        .db("mysql.internal", 3306, "your-database")
        .build();
```

#### 4. 非腾讯云容器（如 AWS EKS / 自建 K8s）跨云接入配置指南

当应用部署在 AWS EKS 或自建 K8s 但需要访问腾讯云 SSM 时，OIDC Token 由外部 K8s 集群签发，目标扮演的角色仍是**腾讯云 CAM 角色**。需按以下三步配置以防报错：

1. **在腾讯云 CAM 注册外部 OIDC 身份提供商**：
   - 登录腾讯云 CAM 控制台 → 身份提供商 → 创建 OIDC 身份提供商（例如名称填 `eks-oidc-provider`）；
   - **身份提供商 URL（Issuer URL）**：填写 AWS EKS 集群的 OIDC 提供商 URL（如 `https://oidc.eks.ap-southeast-1.amazonaws.com/id/EXAMPLED539D4633E53DE1B716D3041E`）；
   - **客户端 ID（Audience）**：填写 Pod 投射 Token 的 `audience`（如 `sts.amazonaws.com` 或自定义值）。
2. **在腾讯云 CAM 创建角色并绑定信任策略与 SSM 权限**：
   - 创建载体为上面 OIDC 身份提供商的 CAM 角色，记录其 **腾讯云角色 ARN**（格式：`qcs::cam::uin/<主账号UIN>:roleName/<角色名>`，**注意不要填成 AWS IAM 的 `arn:aws:iam::...`**）；
   - 为该角色授予访问目标 SSM 凭据的权限（如 `QcloudSSMReadOnlyAccess` 或最小权限策略）。
3. **在 EKS / K8s Pod YAML 中显式映射 `TKE_*` 环境变量并挂载 Token 卷**：
   ```yaml
   apiVersion: v1
   kind: Pod
   metadata:
     name: app-pod
   spec:
     serviceAccountName: your-k8s-sa
     containers:
       - name: app
         image: your-app:latest
         env:
           # 必须显式配置以下 4 个 TKE_* 环境变量，指向腾讯云 CAM 配置与挂载的 Token 文件路径
           - name: TKE_REGION
             value: "ap-guangzhou"
           - name: TKE_PROVIDER_ID
             value: "eks-oidc-provider" # 步骤 1 在腾讯云 CAM 创建的 OIDC 身份提供商名称/ID
           - name: TKE_ROLE_ARN
             value: "qcs::cam::uin/100012345:roleName/eks-ssm-role" # 步骤 2 的腾讯云 CAM Role ARN
           - name: TKE_WEB_IDENTITY_TOKEN_FILE
             value: "/var/run/secrets/tokens/oidc-token" # 若使用 EKS IRSA 自动挂载路径，可填其实际挂载路径
           # 若通过专线内网访问腾讯云且无公网出口，可按需开启：
           # - name: TKE_STS_ENDPOINT
           #   value: "sts.internal.tencentcloudapi.com"
         volumeMounts:
           - name: oidc-token
             mountPath: /var/run/secrets/tokens
             readOnly: true
     volumes:
       - name: oidc-token
         projected:
           sources:
             - serviceAccountToken:
                 path: oidc-token
                 expirationSeconds: 3600
                 audience: sts.amazonaws.com # 必须与步骤 1 在腾讯云 CAM 配置的客户端 ID 一致
   ```

#### 5. 运行机制与排障注意事项

- **自动刷新机制**：启动时向 STS 换取临时凭据，运行期间在临时凭据临近过期（默认剩余 600 秒）时自动重新读取 `TKE_WEB_IDENTITY_TOKEN_FILE` 文件并向 STS 刷新临时凭据（请确保 K8s Projected Volume 的 Token 自动轮转正常，不要挂载静态只读拷贝文件）。
- **排障建议**：首次获取凭据或刷新失败时，请依次检查上述 `TKE_*` 环境变量、Token 文件权限和有效期、Token 的 `iss`/`aud`/`sub` 与腾讯云 CAM 角色信任策略是否匹配、SSM 凭据授权，以及 Pod 到 STS/SSM 域名的网络连通性；日志与异常信息均不会记录 Token 明文内容。
- **适用边界**：不支持直接传入静态 OIDC Token 字符串。

参考：[腾讯云 Pod OIDC](https://cloud.tencent.com/document/product/457/137141)、[STS AssumeRoleWithWebIdentity](https://cloud.tencent.com/document/product/1312/73070)。

## 前置条件

1. 已在腾讯云平台开通了 SSM 服务（[开通 SSM 服务](https://console.cloud.tencent.com/ssm/cloud)）
2. 已准备 MySQL、PostgreSQL 或 SQL Server 实例，并完成数据库初始化
3. 已在 SSM 控制台创建了一个[数据库凭据](https://cloud.tencent.com/document/product/1140/57647)，并和指定的数据库做了关联（[创建数据库凭据](https://cloud.tencent.com/document/product/1140/57648)）
4. 已在腾讯云平台的 [访问管理（CAM）控制台](https://console.cloud.tencent.com/cam/overview) 配置访问 SSM 凭据资源所需权限

## 支持的 Java 版本

Java 8 及以上版本（CI 在 JDK 8 / 11 / 17 / 21 上持续验证）

## 数据库支持范围

| databaseType | 别名 | 默认端口 | JDBC 驱动 |
|---|---|---:|---|
| `mysql` | `cdb-mysql` | 3306 | `com.mysql:mysql-connector-j:8.4.0` |
| `postgresql` | `postgres`, `pgsql`, `pg` | 5432 | `org.postgresql:postgresql:42.7.13` |
| `sqlserver` | `mssql`, `sql-server` | 1433 | `com.microsoft.sqlserver:mssql-jdbc:13.4.0.jre8` |

其他数据库可通过实现 `DatabaseDialect` 并使用 Java `ServiceLoader` 注册，不需要修改 SDK 核心。`DatabaseTypes` 是内置标识常量类而不是封闭枚举，第三方方言可以定义自己的稳定字符串标识。

扩展 JAR 需要完成两项：

1. 实现 `DatabaseDialect`，提供类型/别名、驱动类、默认端口、JDBC URL、连接属性、验证 SQL 和认证失败识别。
2. 在 `META-INF/services/com.tencentcloudapi.ssm.rotation.dialect.DatabaseDialect` 中写入实现类全名。

应用引入扩展 JAR 后即可在 `databaseType` / `db.type` 使用新类型；账号快照、候选验证、原子切换和旧连接代排空逻辑无需改动。

完整实现、打包、冲突规则与测试要求见[数据库方言扩展指南](docs/database-dialect-extension.md)。从 `1.0.x` 升级请先阅读[升级到 1.1.0](docs/upgrade-to-1.1.md)。

## 快速开始

### 安装

**Maven**

```xml
<dependency>
    <groupId>com.tencentcloudapi</groupId>
    <artifactId>ssm-rotation-sdk-java</artifactId>
    <version>1.1.1</version>
</dependency>
```

**运行时必选依赖**

> SDK 将 JDBC 驱动、连接池、JSON 处理和日志门面依赖声明为 `provided`，业务侧按实际选择显式引入。

| 使用方式 | 必选依赖 |
|---|---|
| 所有模式通用 | `com.google.code.gson:gson:2.10.1`, `org.slf4j:slf4j-api:1.7.36`（及日志实现如 logback） |
| 数据库驱动（三选一） | MySQL、PostgreSQL 或 SQL Server 驱动，版本见上表 |
| HikariCP 封装 | `com.zaxxer:HikariCP:4.0.3` |
| Druid 封装 | `com.alibaba:druid:1.2.21` |
| DBCP2 封装 | `org.apache.commons:commons-dbcp2:2.11.0` |

### 使用示例

```java
import com.tencentcloudapi.ssm.rotation.config.*;
import com.tencentcloudapi.ssm.rotation.db.RotatingDataSource;
import com.tencentcloudapi.ssm.rotation.dialect.DatabaseTypes;
import com.tencentcloudapi.ssm.rotation.ssm.SsmAccount;

// 1. SSM 账号配置（四选一）

// 方式一：CVM 角色绑定（推荐）
SsmAccount ssmAccount = SsmAccount.withCamRole("your-role-name", "ap-guangzhou");

// 方式二：TKE Pod OIDC（需要配置 OIDC 环境变量）
// SsmAccount ssmAccount = SsmAccount.withOidc("ap-guangzhou");

// 方式三：临时凭据
// SsmAccount ssmAccount = SsmAccount.withTemporaryCredential("tmpSecretId", "tmpSecretKey", "token", "ap-guangzhou");

// 方式四：固定凭据（不推荐）
// SsmAccount ssmAccount = SsmAccount.withPermanentCredential("secretId", "secretKey", "ap-guangzhou");

// 2. 数据库配置；省略 port 时使用 PostgreSQL 默认端口 5432
DatabaseConnectionConfig database = DatabaseConnectionConfig.builder()
        .databaseType(DatabaseTypes.POSTGRESQL)
        .host("pg.internal")
        .databaseName("orders")
        .jdbcProperty("sslmode", "verify-full")
        .build();

// 3. 创建可轮转数据源
RotatingDataSource dataSource = RotatingDataSource.builder()
        .ssmAccount(ssmAccount)
        .secretName("orders-db-secret")
        .database(database)
        .pool(PoolConfig.hikari().maximumPoolSize(20).minimumIdle(5).build())
        .rotation(RotationPolicy.builder()
                .watchIntervalMs(10000)
                .validationTimeoutMs(5000)
                .drainTimeoutMs(120000)
                .build())
        .build();

// 4. 标准 DataSource 用法
try (Connection conn = dataSource.getConnection()) {
    // 执行 SQL
}

// 5. 健康检查
boolean healthy = dataSource.isHealthy();

// 6. 应用退出时关闭
dataSource.close();
```

## Spring Boot Auto-Configuration

SDK 提供 Spring Boot Auto-Configuration，无需手写 `@Configuration`：

1. 引入 SDK 依赖（JDBC 驱动与连接池依赖由业务侧显式引入）
2. 配置 `ssm.rotation.*`
3. 自动注册 `DataSource` Bean（默认名 `dataSource`）

### 单数据源（最简配置）

```yaml
ssm:
  rotation:
    enabled: true
    credential:
      type: permanent
      region: ap-guangzhou
      secret-id: ${SSM_SECRET_ID:}
      secret-key: ${SSM_SECRET_KEY:}
    secret-name: your-secret-name
    db:
      ip: 127.0.0.1
      name: mydb
```

默认值：

1. `mode=single`
2. `pool-type=druid`
3. MySQL 的 `db.port=3306`
4. `watch-interval-ms=10000`

未显式配置端口时，Spring 自动装配按 `db.type` 使用方言默认端口。旧 QuickStart API 仍保持 MySQL 端口 3306 默认值。

### 单数据源（显式配置）

```yaml
ssm:
  rotation:
    enabled: true
    mode: single
    credential:
      type: cam_role
      role-name: ssm-role
      region: ap-guangzhou
    datasource:
      bean-name: dataSource
      pool-type: hikari
      secret-name: your-secret-name
      db:
        ip: 10.x.x.x
        port: 3306
        name: order_db
      hikari:
        maximum-pool-size: 20
        minimum-idle: 5
```

### PostgreSQL

```yaml
ssm:
  rotation:
    enabled: true
    credential:
      type: cam_role
      role-name: ssm-role
      region: ap-guangzhou
    datasource:
      pool-type: hikari
      secret-name: orders-db-secret
      rotation:
        drain-timeout-ms: 120000
        validation-timeout-ms: 5000
      db:
        type: postgresql
        ip: pg.internal
        name: orders
        jdbc-properties:
          sslmode: verify-full
```

### SQL Server

```yaml
ssm:
  rotation:
    enabled: true
    credential:
      type: cam_role
      role-name: ssm-role
      region: ap-guangzhou
    datasource:
      pool-type: dbcp
      secret-name: reporting-db-secret
      rotation:
        drain-timeout-ms: 120000
        validation-timeout-ms: 5000
      db:
        type: sqlserver
        ip: sqlserver.internal
        name: reporting
        jdbc-properties:
          encrypt: "true"
          trustServerCertificate: "false"
```

SQL Server 第一阶段只支持 SQL Authentication。默认启用 `encrypt=true`、`trustServerCertificate=false`；使用自签证书的测试环境需要显式配置，但生产环境不建议关闭证书校验。

### 多数据源

```yaml
ssm:
  rotation:
    enabled: true
    mode: multi
    credential:
      type: permanent
      region: ap-guangzhou
      secret-id: ${SSM_SECRET_ID:}
      secret-key: ${SSM_SECRET_KEY:}
    datasources:
      order:
        primary: true
        pool-type: druid
        secret-name: ssm-order
        db:
          ip: 10.x.x.x
          name: order_db
      audit:
        primary: false
        pool-type: hikari
        secret-name: ssm-audit
        db:
          ip: 10.x.x.y
          name: audit_db
```

多数据源规则：

1. 必须且仅允许一个 `primary=true`
2. 每个数据源都必须提供自己的 `secret-name` 和 `db` 参数
3. 主数据源 Bean：`dataSource`（可直接给 ORM/JdbcTemplate 使用）
4. 全量数据源 Map Bean：`ssmRotationDataSources`（key 为 `datasources` 下的键名）

## 非 Spring 项目快速接入

```java
// 单数据源
DataSource ds = SsmRotationQuickStart.single()
        .region("ap-guangzhou")
        .permanentCredential(System.getenv("SSM_SECRET_ID"), System.getenv("SSM_SECRET_KEY"))
        .secretName("your-secret-name")
        .db("127.0.0.1", 3306, "mydb")
        .build();

// 多数据源
Map<String, DataSource> dsMap = SsmRotationQuickStart.multi()
        .add("order", b -> b.region("ap-guangzhou")
                .permanentCredential("id", "key")
                .secretName("ssm-order")
                .db("10.x.x.x", 3306, "order_db"))
        .add("audit", b -> b.region("ap-guangzhou")
                .permanentCredential("id", "key")
                .poolType("hikari")
                .secretName("ssm-audit")
                .db("10.x.x.y", 3306, "audit_db"))
        .build();
```

## 配置参数

### DatabaseConnectionConfig（推荐数据库配置）

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|-----|------|-----|--------|------|
| databaseType | String | ❌ | mysql | 内置标识或第三方方言标识 |
| host | String | ✅ | - | 主机名、IPv4 或 IPv6 地址 |
| port | Integer | ❌ | 方言默认值 | MySQL 3306、PostgreSQL 5432、SQL Server 1433 |
| databaseName | String | ❌ | - | 数据库或 catalog 名称 |
| connectTimeoutSeconds | int | ❌ | 5 | JDBC 建连超时（秒） |
| socketTimeoutSeconds | int | ❌ | 5 | JDBC socket 超时（秒） |
| jdbcProperties | Map<String,String> | ❌ | 空 | 厂商 JDBC 属性；禁止覆盖连接身份字段 |

### RotationPolicy（推荐轮转配置）

| 参数 | 默认值 | 说明 |
|-----|--------|------|
| watchIntervalMs | 10000 | 轮询 `SSM_Current` 的间隔（毫秒） |
| validationTimeoutMs | 5000 | 候选连接代校验超时（毫秒） |
| drainTimeoutMs | 30000 | 上一连接代排空超时（毫秒），到期后强制关闭 |

### PoolConfig（推荐连接池配置）

通过 `PoolConfig.hikari()`、`PoolConfig.druid()` 或 `PoolConfig.dbcp()` 选择连接池。模板会在每个账号版本创建新连接池时重新应用；`extraProperties` 只能配置连接池公开 JavaBean 属性，不能覆盖数据库账号密码。

### DbConfig（数据库配置）

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|-----|------|-----|--------|------|
| secretName | String | ✅ | - | SSM 凭据名称 |
| ipAddress | String | ✅ | - | 数据库 IP |
| port | int | ✅ | - | 数据库端口 |
| dbName | String | ❌ | - | 数据库名称 |
| paramStr | String | ❌ | - | 旧版 JDBC URL 参数，1.x 兼容保留并已废弃；新代码使用 `jdbcProperties` |
| databaseType | String | ❌ | mysql | 方言标识，支持 mysql/postgresql/sqlserver 或 SPI 扩展值 |
| jdbcProperties | Map | ❌ | 空 | 结构化 JDBC 属性；禁止覆盖账号、密码、主机、端口和数据库名 |

### SsmAccount（SSM 账号配置）

| 参数 | 类型 | 必填 | 说明 |
|-----|------|-----|------|
| credentialType | CredentialType | ✅ | 认证类型：CAM_ROLE、OIDC、TEMPORARY、PERMANENT |
| region | String | ✅ | SSM 地域，如 ap-guangzhou；OIDC 的 STS 地域由 TKE_REGION 指定 |
| roleName | String | 条件 | 角色名称（CAM_ROLE 时必填） |
| secretId | String | 条件 | AK（PERMANENT/TEMPORARY 时必填） |
| secretKey | String | 条件 | SK（PERMANENT/TEMPORARY 时必填） |
| token | String | 条件 | 临时 Token（TEMPORARY 时必填） |
| endpoint | String | ❌ | 自定义 SSM 接入点 |
| stsEndpoint | String | ❌ | OIDC 认证的自定义 STS 接入点（如 `sts.internal.tencentcloudapi.com`）；未设置时可回退读取 `TKE_STS_ENDPOINT` |

### DynamicSecretRotationConfig（轮转配置）

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|-----|------|-----|--------|------|
| dbConfig | DbConfig | ✅ | - | 数据库配置 |
| ssmServiceConfig | SsmAccount | ✅ | - | SSM 账号配置 |
| watchChangeIntervalMs | long | ❌ | 10000 | 凭据监控间隔（毫秒），最小 1000，建议 10000-60000 |
| watchScheduler | ScheduledExecutorService | ❌ | SDK 内部单线程 | 自定义 watcher 调度线程池 |
| credentialChangeExecutor | Executor | ❌ | SDK 内部单线程 | 凭据变更监听器回调线程池 |
| drainTimeoutMs | long | ❌ | 30000 | 上一连接代最大排空时间，0 表示立即关闭 |
| validationTimeoutSeconds | int | ❌ | 5 | 候选连接代验证 SQL 超时 |

### 连接池模式

| 模式 | 推荐场景 | 关键参数 |
|---|---|---|
| `DynamicSecretRotationDb` | 低并发、批处理 | 无池化，`getConnection()` 每次新建物理连接 |
| `SsmRotationHikariDataSource` | 默认推荐 | `maximumPoolSize`、`minimumIdle`、`maxLifetime` |
| `SsmRotationDruidDataSource` | 依赖 Druid 生态 | `maxActive`、`minIdle`、`validationQuery` |
| `SsmRotationDbcpDataSource` | Apache 体系 | `maxTotal`、`minIdle`、`validationQuery` |

三个连接池包装类继续兼容 1.0.x。新代码推荐使用 `RotatingDataSource`；其 `getConnection(user, password)` 会抛出 `SQLFeatureNotSupportedException`，避免绕过 SSM 轮转。

DBCP2 高级配置如需保留非 JavaBean 属性、连接属性或自定义子类状态，请使用 `customBasicDataSourceFactory`，并在每次调用时返回新的、未初始化的 `BasicDataSource`。SDK 不通过反射读取 DBCP 内部字段。

## 健康检查 API

```java
// 简单健康检查
boolean healthy = dataSource.isHealthy();

// 详细健康检查（DynamicSecretRotationDb）
HealthCheckResult result = rotationDb.getHealthCheckResult();
// result.isHealthy()       - 是否健康
// result.isClosed()        - 是否已关闭
// result.getCurrentUser()  - 当前凭据用户名
// result.getWatchFailures()- 监控失败次数
// result.getLastError()    - 最后一次错误信息
```

## 异常码

| 错误码 | 常量 | 说明 |
|---|---|---|
| `CONFIG_ERROR` | `ERROR_CONFIG` | 配置错误 |
| `SSM_ERROR` | `ERROR_SSM` | SSM API 调用或凭据解析失败 |
| `DB_DRIVER_ERROR` | `ERROR_DB_DRIVER` | 当前数据库方言对应的 JDBC 驱动缺失 |
| `CAM_ROLE_ERROR` | `ERROR_CAM_ROLE` | CAM 角色凭据获取失败 |
| `METADATA_TIMEOUT` | `ERROR_METADATA_TIMEOUT` | 元数据服务超时 |
| `METADATA_UNREACHABLE` | `ERROR_METADATA_UNREACHABLE` | 元数据服务不可达 |
| `METADATA_ERROR` | `ERROR_METADATA` | 元数据服务通用错误 |

## 注意事项

- `region` 必填
- 每次访问数据库请通过 `dataSource.getConnection()` 获取连接，使用完后务必 `close()` 归还
- **请勿缓存** `getConnection()` 返回的连接对象，凭据轮转后旧连接会失效
- 连接池模式下 `close()` 是将连接**归还到连接池**，而非销毁底层 TCP 连接
- 临时凭据有过期时间，SDK 不会自动刷新 TEMPORARY 类型凭据
- CAM_ROLE 方式通过元数据服务自动获取和刷新凭据，仅限 CVM 环境
- OIDC 方式通过云 SDK 从 Token 文件获取并刷新临时凭据，需确保 STS 可访问
- 新代码使用不含账号密码的 `RotationListener`；`CredentialChangeListener` 仅为 1.0.x 兼容保留
- SDK 只读取 `SSM_Current`。双账号 A/B 轮转时，SDK 管理的是“当前连接代”和“上一连接代”，不会读取 `SSM_Previous`
- 候选连接代验证成功后才切换；上一连接代在连接归还时销毁，并在 `drainTimeoutMs` 到期后强制关闭
- Watcher 启动时会自动增加随机初始延时，降低多实例同时访问 SSM 的请求尖峰

## 升级与兼容

- `1.1.0` 以 `1.0.2` 为兼容基线，CI 使用 `japicmp` 检查公共 API 的源码和二进制兼容性
- 现有 MySQL 配置不增加 `databaseType` 也能继续使用，默认端口仍为 3306
- PostgreSQL 和 SQL Server 驱动为 `provided`，需要由业务显式引入
- `paramStr` 与 `CredentialChangeListener` 在 `1.x` 保留但已废弃
- 新代码应迁移到 `DatabaseConnectionConfig`、`RotationPolicy`、`PoolConfig`、`RotatingDataSource` 和 `RotationListener`

完整兼容范围、依赖变化和回滚方式见[升级到 1.1.0](docs/upgrade-to-1.1.md)。

## 开发验证

```bash
mvn test
mvn -Pcompatibility -DskipTests package
./examples/build-demos.sh
```

单元测试覆盖内置方言、认证错误分类、SSM 版本快照、A/B/A 连接代识别、候选失败不发布、原子切换、排空超时、SPI 发现、Spring 配置元数据和 `1.0.2` 公共 API 兼容。真实发布前仍需在 MySQL、PostgreSQL、SQL Server 上完成 JDBC/Hikari/Druid/DBCP2 的双账号轮转集成矩阵。

## 项目结构

```
ssm-rotation-sdk-java/
├── src/main/java/com/tencentcloudapi/ssm/rotation/
│   ├── config/                               # 数据库、连接池和轮转策略
│   ├── dialect/                              # 方言 SPI 与内置实现
│   ├── ssm/                                  # SSM 当前版本快照
│   ├── SsmRotationException.java             # 统一异常
│   ├── db/                                  # 连接池数据源封装
│   │   ├── RotatingDataSource.java           # 推荐标准 DataSource 入口
│   │   ├── pool/                             # 连接代管理器
│   │   ├── SsmRotationHikariDataSource.java
│   │   ├── SsmRotationDruidDataSource.java
│   │   └── SsmRotationDbcpDataSource.java
│   └── spring/                               # Spring Boot Auto-Configuration
│       ├── SsmRotationAutoConfiguration.java
│       └── SsmRotationProperties.java
├── src/test/                                 # 单元测试
├── examples/                                 # 使用示例
│   └── springboot-demo/
├── docs/
│   ├── database-dialect-extension.md         # 第三方数据库扩展指南
│   ├── multi-database-rotation-sdk-design.md # 完整设计与验收矩阵
│   └── upgrade-to-1.1.md                     # 1.0.x 升级指南
├── .github/workflows/                        # CI/CD
│   └── ci.yml
├── CHANGELOG.md                              # 变更日志
├── CONTRIBUTING.md                           # 贡献指南
├── SECURITY.md                               # 安全策略
└── LICENSE                                   # Apache License 2.0
```

## License

Apache License 2.0
