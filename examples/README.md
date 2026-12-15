# Examples

`springboot-demo` 演示三种 SSM 认证方式、三种数据库和 JDBC/HikariCP/Druid/DBCP2 四种连接模式。SDK 另支持 OIDC；本 Demo 的 `demo.mode.auth` 暂不提供 OIDC 选项，SDK 的配置方式见 [OIDC 使用说明](../README.md#tke-pod-oidc-认证)。

## 构建

从仓库根目录执行：

```bash
./examples/build-demos.sh
```

脚本先安装当前 SDK，再构建 Demo。Demo POM 显式包含 MySQL、PostgreSQL 和 SQL Server 驱动，实际业务只需要引入目标数据库驱动。

## 配置数据库

编辑 `springboot-demo/src/main/resources/application.yml`：

| 数据库 | `ssm.db.type` | 默认端口 |
|---|---|---:|
| MySQL | `mysql` | 3306 |
| PostgreSQL | `postgresql` | 5432 |
| SQL Server | `sqlserver` | 1433 |

Demo 使用旧包装类展示四种连接模式，因此需要显式填写对应端口。SDK 推荐 API 和 Spring Boot 自动装配在端口未配置时会使用方言默认端口。

选择认证和连接模式：

```yaml
demo:
  mode:
    auth: camrole       # permanent | temporary | camrole
    pool: hikari        # jdbc | hikari | druid | dbcp
```

使用 `permanent` 或 `temporary` 时通过环境变量传入 SSM AK/SK，不要把真实密钥写入配置文件。生产环境推荐 `camrole`。

## 运行

```bash
java -jar examples/springboot-demo/target/ssm-springboot-demo.jar
```

接口：

- `GET /health`：SDK 健康状态和连接池统计
- `GET /db/test`：执行三种数据库都支持的 `SELECT 1`

## 轮转验证

1. 使用账号 A 对应的版本作为 `SSM_Current`，确认 `/db/test` 成功。
2. 将 Current 切换到账号 B 的新版本。
3. 等待 watcher 检测并完成候选连接验证。
4. 再次请求 `/db/test`，确认新连接代可用。
5. 观察上一连接代在归还或 `drain-timeout-ms` 到期后关闭。

SDK 不读取 `SSM_Previous`。候选 B 无法连接时，A 的活跃连接代保持不变，不会使用其他历史账号创建连接。
