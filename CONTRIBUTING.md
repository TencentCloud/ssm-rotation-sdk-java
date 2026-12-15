# Contributing to SSM Rotation SDK for Java

感谢您对本项目的关注！欢迎通过以下方式参与贡献。

## 如何贡献

### 报告问题

- 在 [Issues](https://github.com/TencentCloud/ssm-rotation-sdk-java/issues) 中提交 Bug 报告或功能请求
- 请尽量提供：环境信息、复现步骤、期望行为和实际行为

### 提交代码

1. Fork 本仓库
2. 创建特性分支：`git checkout -b feature/your-feature`
3. 提交更改：`git commit -m 'feat: add some feature'`
4. 推送分支：`git push origin feature/your-feature`
5. 创建 Pull Request

### 代码规范

- 遵循 Java 8 编码规范
- 所有新文件必须包含 Apache 2.0 License 头
- 使用有意义的变量名和方法名
- 添加必要的 Javadoc 注释

### 数据库方言贡献

- 新数据库通过 `DatabaseDialect` 扩展，不在核心轮转代码中增加数据库类型条件分支
- 数据库类型使用稳定字符串标识，不新增封闭数据库枚举
- 方言不得把用户名或密码写入 JDBC URL、日志、异常消息或事件
- 必须补充 URL、属性、默认端口、认证错误分类、ServiceLoader 和四种连接模式测试
- 详细要求见 [`docs/database-dialect-extension.md`](docs/database-dialect-extension.md)

### 本地验证

```bash
mvn test
mvn -Pcompatibility -DskipTests package
./examples/build-demos.sh
```

涉及公共 API 的变更必须通过以 `1.0.2` 为基线的 `japicmp` 检查；涉及 Spring 配置的变更必须同步配置元数据、README 和升级指南。

### Commit Message 规范

采用 [Conventional Commits](https://www.conventionalcommits.org/) 规范：

- `feat:` 新功能
- `fix:` Bug 修复
- `docs:` 文档更新
- `refactor:` 代码重构
- `test:` 测试相关
- `chore:` 构建/工具相关

## License

通过提交贡献，您同意您的贡献将在 [Apache License 2.0](LICENSE) 下授权。
