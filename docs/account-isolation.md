# 个人账号私有数据第一版

## 范围

- 两个参考项目只用于参考登录交互；不复用前端硬编码账号和模拟 Cookie 鉴权。
- 无公开注册。支持固定测试账号登录、账号密码登录、管理员创建普通账号；游客入口与接口已移除。
- `admin/admin` 是普通测试用户（USER）；唯一管理员是 `huayvshu/huayvshu`（ADMIN）。
- 同库同表，由后端登录身份决定数据归属。不做团队、共享执行权限或每人一个数据库。
- 管理员可查看全部未删除服务器的只读摘要和归属，也能创建、列出普通账号；不会因此获得他人的 SSH 执行、编辑、删除或聊天访问权。

## 首次启动

1. 使用项目现有 `dev` 配置和 MySQL 数据源。保留原有模型接口、数据库和 SSH 凭据加密密钥配置。
2. 启动时初始化唯一管理员 `huayvshu/huayvshu`。`dev` 默认启用 `HUASSH_TEST_ACCOUNT_ENABLED=true`，同时保存普通测试用户 `admin/admin`。不再读取 `HUASSH_ADMIN_USERNAME` 或 `HUASSH_ADMIN_PASSWORD` 来创建额外管理员。
3. 重新编译并重启后端。Flyway 自动执行 `V26120401__create_private_accounts.sql`，仅新增 `app_user` 表。不会修改旧 SSH、聊天和记忆记录的归属。
4. 已有 `admin`、`huayvshu` 保留原用户 ID 和业务数据，只统一各自约定的凭据、角色和启用状态。其他旧 ADMIN 一律降为 USER，但保留其密码、ID、启用状态和业务数据；普通用户密码强度要求不变。
5. 打开现有前端 `http://localhost:1420`。测试按钮仍调用真实登录接口，以普通用户进入；手动输入 `huayvshu/huayvshu` 后才显示“账号管理”，可创建普通账号。顶栏服务设置与登录页服务连接仍不显示。

此次没有重启正在使用的后端，也没有在真实数据库执行迁移。旧后端没有登录接口，前端必须配合新版后端使用。

## 身份与隔离

1. 浏览器先读取登录状态和 CSRF Token，未登录时不挂载业务工作台。
2. 后端使用 Spring Security + HttpSession。身份由 HttpOnly Cookie 对应的服务端 Session 提供，不接受请求参数指定账号。
3. 写请求携带 CSRF Token；前端不保存密码、Session ID 或执行租约到 localStorage。
4. SSH 配置查询、修改和逻辑删除保留现有 `user_id + connection_id + deleted=0` 条件。传入别人的 connectionId 不会获得其数据或建立 SSH 连接。
5. 终端额外记录账号和本次登录租约；读、写、执行、调整尺寸和关闭都验证归属。SFTP 和监控先查账号拥有的连接，再调用独立通道。
6. 聊天客户端 `userId` 字段为兼容旧协议保留，但只表示业务范围。后端实际使用 `accountId + ':' + SHA256(scope)前24位`，限制在现有 64 字符字段内。固定账号和业务范围可跨浏览器定位后端历史，不能伪造其他账号。
7. 流式聊天在绑定终端、注册监听器和提交异步任务之前校验会话归属。子智能体使用账号和父对话派生的身份，不再使用全局固定用户；缺少明确路由时不向“唯一在线用户”兜底发送事件。
8. 异步执行显式携带服务端内部租约。租约与浏览器 Cookie 分离，不经工具参数传入，也不通过 SSE 状态返回。注销后不再允许新的工具执行；已经发出的远端命令或模型请求不承诺立即回滚。
9. 退出或服务端 Session 过期撤销租约，并回收该登录持有的终端和连接。默认 30 分钟无 HTTP 请求过期；刷新页面不等于退出。
10. 管理员判定由 `AccountPolicy` 统一决定，必须同时满足账号名 `huayvshu` 和存储角色 ADMIN。每次请求重新检查身份，角色或名称变化则撤销旧会话，授权列表也按已验证身份重建，不能借旧 ROLE_ADMIN 获得权限。

## 管理员服务器概览

- 管理员在原有左侧服务器列表中看到自己的可操作连接，以及他人的只读摘要；每行显示“所属：账号名”。可通过现有搜索框搜索账号名或归属 ID。
- `GET /api/v1/admin/servers` 仅允许唯一管理员，安全过滤链和控制器均校验身份。不接受客户端指定 userId 或 role 来扩大读取范围。
- 只返回 `connectionId / connectionName / host / port / username / status / ownerId / ownerName`；其中 username 是 SSH 登录名，ownerName 才是本应用账号名。
- SQL 显式选择上述摘要字段，左连接 `app_user` 查询归属，只返回 `deleted=0` 的服务器。不读取密码、私钥、凭据密文、账号密码哈希或 SSH 高级配置。
- 若旧 `default`、匿名 ID 或其他历史记录无法关联账号，保留原归属 ID，显示“未登记账号（原 ID）”，不冒称属于管理员，也不改写归属。
- 概览为独立查询，不建立 SSH 连接、不调用远程命令、不改变服务器连接状态。他人的连接状态来自数据库快照，刷新按钮重新读取列表。
- 原 `/api/v1/ssh/connection_list` 和所有操作接口继续只处理当前用户自己的数据。前端只读行没有选择、连接、编辑、删除回调，不会成为终端、目录或监控的操作目标。
- 管理员自己的连接仍沿用原有列表和操作流程；概览加载失败不阻断自己的服务器列表。普通用户不请求全量概览，直接访问该接口返回 403。
- 使用新版后端后刷新现有页面即可，无需新增数据库迁移，也不会修改既有服务器归属。

## 数据与兼容边界

- 旧 `default` 和浏览器匿名身份数据保持原样，不自动分给管理员，也不会删除。旧游客会话不再接受，旧游客数据不自动合并到测试账号。
- 测试账号是数据库中的一个持久普通用户。不同浏览器、退出再登录或重启后仍使用同一个用户 ID，不重复创建账号；登录 Session 和执行租约各自独立。所有使用 `admin/admin` 的人共享该账号数据，但没有账号管理权限，直接请求管理接口返回 403。
- 普通账号的服务器配置和工作台聊天正文使用现有数据库持久化；终端运行态、目录及监控曲线仍是运行期数据。
- 流程图聊天和图纸归档仍沿用浏览器存储，只增加账号命名空间，不冒充数据库同步。清理浏览器存储仍会丢失这部分本地归档。
- 前端本地配置、会话指针、图纸身份和终端恢复指针按账号区分；切换账号卸载旧工作台，防止旧内存数据闪现。多标签页收到账号变化后重新校验登录状态。
- 本地存储命名空间不是安全加密；能控制同一个浏览器配置、打开开发者工具或读取磁盘的人仍可能读取本地归档。
- SSH 删除逻辑仍是逻辑删除，本次没有改成物理删除。

## 异步工具上下文修复

- 2026-12-04 的运行日志显示，诊断子智能体在 Reactor 线程执行时 `toolContext=null`。当前 ADK 1.2.0 的 Spring AI `ToolConverter` 在工具回调中调用 `BaseTool.runAsync(args, null)`，因此依赖当前线程登录身份的旧回退报“请先登录”。这不是远端 SSH 返回的认证错误。
- 新增 `SessionBoundAdkTool`，仅包装 SSH 执行、单个子智能体派发、批量派发和动态规划派发四类 ADK 工具。不全局关闭 Spring AI 工具执行，不修改现有 MCP、联网搜索、模型地址或密钥配置。
- 在 ADK 的 `processLlmRequest` 阶段取得真正的 ToolContext，为当前模型请求生成独立工具实例。实例捕获本次账号租约、父会话和终端状态快照，Spring AI 即使稍后传入 null，也能恢复这次调用的上下文。
- 共享工具模板不记录“最近用户”或“最近终端”。后续请求改变原 Session.state，不会替换已排队工具的身份和终端。快照只在服务端闭包中保存，不作为提示词、工具参数或页面字段返回。
- 准备和执行时验证租约；执行结束再校验租约。工具入参中的 accessLease、terminalSessionId 不能覆盖快照；终端服务仍验证账号、登录租约及连接归属。缺失上下文和应用登录失效使用不同错误码，避免把应用错误误报为 SSH 未登录。
- 本次未修改前端、数据库结构、认证策略、角色或数据隔离范围，也未使用截图中暴露的 API Key。启用需要重新编译并重启原有后端；随后重新登录和打开终端，再发送新消息，旧失败消息不会自动重放。

## 接口公开数据

- 登录状态只公开账号 `id / username / role` 和专用 CSRF Token/Header；不返回密码哈希、Cookie 或执行租约。
- 管理员账号列表只返回 `id / username / role`，不返回密码哈希或完整数据库实体。创建账号的角色固定为 USER，不采纳前端传入的 role。
- 未登录 API 返回 401；权限不足和 CSRF 校验失败返回 403。原有业务接口保留其业务错误码格式。
- 本次仅新增管理员服务器摘要查询；未增加公开注册、角色修改、账号删除、密码修改或他人命令执行、聊天查询接口。

## 部署边界

这是本机面试演示第一版，不是直接暴露公网的生产版。

- 保留现有终端、目录、监控和聊天历史接口的本机访问限制，现有 Vite 代理也不向局域网开放这些能力。
- 保留 8092 后端和 1420 前端；不要为此启动另一份后端占用原端口。
- CORS 只允许明确的本地前端来源，不再使用通配跨域。浏览器版通过现有代理保持同源；打包后的 Tauri/WebView Cookie 策略尚未实测。
- 服务端 Session 和执行租约为单实例内存态，重启后需要重新登录，不支持多实例共享登录。
- 两组固定凭据均仅供面试演示，不能用于生产。`HUASSH_TEST_ACCOUNT_ENABLED=false` 只停止测试用户的创建和凭据重置，不关闭唯一管理员初始化，也不撤销已有测试用户密码。正式部署前必须移除固定弱密码初始化或改为安全凭据配置，不能只关测试开关就上线。
- 公网部署还需同源 HTTPS 反向代理、Secure Cookie（`HUASSH_COOKIE_SECURE=true`）、受控开放接口、SSH 目标地址限制、防滥用配额及模型费用限制。不能只把监听地址改成 `0.0.0.0` 就宣称可以安全上线。

## 验证

本轮执行 `AsyncToolContextTest`（8 项）及 `AdminServerOverviewTest`（6 项），合计 14 项通过，报告保存在 `huassh-server-app/target/surefire-reports`。

- 异步工具：真实 ADK/Spring AI 转换器跨线程执行 SSH、两用户并发快照隔离、注销与越权拒绝、模型参数不能替换身份、缺少上下文不借用登录用户、父子 Runner 同步及 SSE 全链路、未修复转换器复现错误的对照、批量及动态派发上下文。
- 6 项通过：管理员/普通用户/匿名权限、摘要字段白名单和归属、普通列表防伪造用户、可见不等于可连接/编辑/删除、控制器二次校验、SQL 排除逻辑删除并保留历史未知归属。
- 模型和 SSH 端口均为替身；管理员回归使用真实安全过滤链、MockMvc、内存账号仓储及 JDBC 替身。没有连接真实数据库、SSH 或上游模型，也没有在真实数据库执行初始化或验证公网部署。
- 后端编译及上述回归通过。本轮无前端改动；前一轮前端构建及服务器归属展示的浏览器验证结果不变。两个正式回归源文件保留，未创建临时测试脚本。

```powershell
& 'C:/Programming/Maven/apache-maven-3.8.6/bin/mvn.cmd' -o '-Dtest=AsyncToolContextTest,AdminServerOverviewTest' '-DfailIfNoTests=false' '-Dsurefire.failIfNoSpecifiedTests=false' test
```

## 本次调整文件

本次仅修改 huassh-server 的以下 4 个文件，路径相对后端项目根目录。此前未提交的数据隔离和管理员概览改动保持原样。

```text
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/armory/node/AgentNode.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/armory/matter/tools/SessionBoundAdkTool.java
huassh-server-app/src/test/java/cn/bugstack/ai/test/security/AsyncToolContextTest.java
docs/account-isolation.md
```

## 完整文件清单

参考项目 `AI-Agent-Scaffold`、`ai-agent-scaffold-draw-io-front` 未修改。改动项目与文件如下，路径相对各项目根目录。

### hua-client

根目录：`C:/Programming/Java/AI_Agent_Scaffold/huassh/hua-client`

```text
src/App.tsx
src/App.css
src/LeftSidebar.tsx
src/adminServerOverview.ts
src/api/adminServers.ts
src/ChatPane.tsx
src/agent.ts
src/api/request.ts
src/auth/AccountTools.tsx
src/auth/AuthGate.tsx
src/auth/auth.css
src/auth/identity.ts
src/auth/session.ts
src/chatHistory.ts
src/diagram/api/agent.ts
src/diagram/config.ts
src/terminalRestore.ts
src/workspace.ts
vite.config.ts
```

### huassh-server

根目录：`C:/Programming/Java/AI_Agent_Scaffold/huassh/huassh-server`

```text
docs/account-isolation.md
huassh-server-app/src/main/resources/application-dev.yml
huassh-server-app/src/main/resources/db/migration/V26120401__create_private_accounts.sql
huassh-server-app/src/test/java/cn/bugstack/ai/test/security/AdminServerOverviewTest.java
huassh-server-app/src/test/java/cn/bugstack/ai/test/security/AsyncToolContextTest.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/armory/node/AgentNode.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/armory/matter/tools/SessionBoundAdkTool.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/ssh/model/valobj/ServerOverview.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/ssh/adapter/repository/ISshConnectionRepository.java
huassh-server-infrastructure/src/main/java/cn/bugstack/ai/infrastructure/dao/SshConnectionDao.java
huassh-server-infrastructure/src/main/java/cn/bugstack/ai/infrastructure/adapter/repository/SshConnectionRepository.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/http/AdminServerController.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/account/AccountPolicy.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/account/AccountRepository.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/model/valobj/dynamic/AgentExecutionContext.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/IChatService.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/armory/matter/tools/BatchSubAgentDispatchTool.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/armory/matter/tools/DynamicPlanDispatchTool.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/armory/matter/tools/SshExecuteAdkTool.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/armory/matter/tools/SshSessionContextRegistry.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/armory/matter/tools/SubAgentDispatchService.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/armory/matter/tools/SubAgentDispatchTool.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/chat/ChatService.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/agent/service/event/AgentEventPublisher.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/ssh/model/entity/TerminalSessionEntity.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/ssh/service/connection/SshConnectionService.java
huassh-server-domain/src/main/java/cn/bugstack/ai/domain/ssh/service/terminal/SshTerminalService.java
huassh-server-infrastructure/src/main/java/cn/bugstack/ai/infrastructure/adapter/repository/JdbcAccountRepository.java
huassh-server-trigger/pom.xml
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/http/AgentServiceController.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/http/ChatHistoryController.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/http/ChatProgressController.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/http/ServerMetricsController.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/http/SshConnectionController.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/http/SshFileController.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/http/SshTerminalController.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/security/AccessErrors.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/security/AccountController.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/security/AccountSecurity.java
huassh-server-trigger/src/main/java/cn/bugstack/ai/trigger/security/LoginCleanup.java
huassh-server-types/src/main/java/cn/bugstack/ai/types/security/Access.java
```
