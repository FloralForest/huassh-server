# HuaSSH Server

HuaSSH 的 Spring Boot 服务端。桌面客户端见 [hua-client](https://github.com/FloralForest/hua-client)。

## 本地运行

- 用 JDK 17 导入根 `pom.xml`，以 `dev` 启动 `huassh-server-app` 的 `Application`。默认监听 `127.0.0.1:8092`。
- 将本机 MySQL `ssh` 库的账号和密码设为 `SSH_DB_USER`、`SSH_DB_PASSWORD`，或写入被 Git 忽略的 `huassh-server-app/.local-config/ssh-db.properties`。
- 将模型和搜索服务的 Key 设为 `AI_API_KEY`、`BAIDU_SEARCH_API_KEY`。默认开发配置也会读取被忽略的 `huassh-server-app/.local-config/agent-secrets.properties`。不要提交凭据。
- 手动 SSH 测试使用 `SSH_TEST_HOST`、`SSH_TEST_USER` 和可选的 `SSH_TEST_PORT` 指定你有权访问的服务器。静态演示页面的登录仅用于本地演示，不是真实鉴权。

使用 `mvn -DskipTests compile` 检查编译，无需运行依赖外部服务的测试。
