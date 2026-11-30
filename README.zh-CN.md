# Execvori EX

<img src="assets/ex-brand/icon.png" width="80" height="80" alt="Execvori EX logo" />

**统一 AI 智能体控制与执行平台**

从智能到执行。

[English](README.md) · [开发指南](docs/development.md) · [架构](docs/architecture.md) · [开发路线](docs/roadmap.md)

Execvori EX 是本地优先的 AI Agent 管理与执行平台，长期采用第三方运行时适配与自研 Harness 并行发展的路线。

## 当前范围：M2 可选 Codex 接入

Execvori 已具备 SQLite 项目、会话、任务、事件与审批存储，以及本地 WebFlux API 和 CLI。M2 加入可选的 Codex app-server 适配、明确的工作区授权、受管理的子进程执行、工具事件及文本产物留存。**Codex 默认关闭。** 无需供应商账号即可继续使用确定性的 stub 演示运行时。

| 已提供 | 后续计划 |
| --- | --- |
| 项目、会话、任务的持久化创建与查询 | Claude Code、OpenCode 接入 |
| 可选 Codex 进程适配与工作区授权 | 自研 Harness 及其工具 |
| 有序持久化事件、JSON 分页与 SSE 重连 | 上下文压缩、供应商检查点续跑 |
| 限定范围的文件审批、取消和关联重试 | 自动化 worktree 管理及更广的审批策略 |
| 工具事件、带来源和哈希的产物元数据 | 通用的独立成果验证服务 |
| 本地 API、CLI、分开的模拟与真实供应商验收脚本 | 远程 Worker、Tauri 桌面端及多 Agent 调度 |

适配器实现与实际验收证据分别记录。`scripts/m2-smoke.py` 使用明确标注的模拟协议进程，不能证明真实模型调用或供应商沙箱有效。`scripts/m2-codex-smoke.py` 是需要明确启用的真实验收：真实 Codex 修改必须修复一个原本失败的独立验证程序，并观察真实进程的取消与故障处理。当前结果及环境阻塞见 [M2 验收记录](docs/verification/m2.md)。版本和登录预检成功，不代表 app-server 能启动、模型可用或额度充足。

提示词、工作区路径、工具输出和运行历史以明文保存在 SQLite 中。启用后的 Codex 任务可以向配置的供应商发送项目上下文，并修改授权的 Git 工作区。Execvori 不读取或复制 Codex 认证文件，不提供订阅，也不存储供应商凭据。启用前请阅读[本地执行边界](docs/security/threat-model.md)。

## 本地 Web 控制台（M3 开发中）

首版 Vue 3 / TypeScript 控制台在构建前端后随服务端 JAR 打包。可创建项目、会话与任务、
查看运行时可用性、订阅持久化 SSE 事件、查看审批及产物、取消和创建关联重试。支持英文、
简体中文和跟随系统语言，提供纯黑、灰色、柔和白、白色及跟随系统主题，并保存本地外观偏好。
尚未开放远程监听、供应商线程续跑或新增供应商适配器。

先构建前端，再构建 Maven 工程（CI 使用 Node.js 24）：

    cd apps/web
    npm ci --ignore-scripts --no-audit --no-fund
    npm run build
    cd ../..
    ./mvnw -B -ntp clean verify

启动下文的服务端 JAR 后，在本机浏览器直接访问 http://127.0.0.1:7820/。
不构建前端也可继续使用 Java API 和 CLI。浏览器修改请求要求回环同源校验及进程级随机凭证。
不要通过代理或隧道暴露本地服务。详见[控制台指南](docs/web-console.md)。

M3 已加入授权项目的 Git 工作树只读查看，以及服务端 PATH 中 Claude Code、OpenCode 的安装发现。
发现过程不会启动 CLI，也不验证登录、版本、模型或执行就绪状态；两者暂不能创建会话。
查看工作树不会创建、删除、切换或自动授权其他工作树。M2 真实供应商验收、M3 的实际
Claude Code/OpenCode 执行适配、工作树生命周期管理及桌面打包仍待完成；系统 API 继续报告 M2。

## 构建

需要 **JDK 21**，首次构建需联网下载依赖。Maven Wrapper 固定使用 **Maven 3.9.11**；冒烟脚本另需 Python 3，M2 脚本与 Codex 适配器还需要 Git。

```bash
./mvnw -B -ntp clean verify
python3 scripts/smoke.py
python3 scripts/m1-smoke.py
python3 scripts/m2-smoke.py
```

Windows 将 `./mvnw` 换为 `mvnw.cmd`，Python 使用 `python` 或 `py -3`。打包后的冒烟测试使用临时数据库和工作区。普通 CI 使用模拟协议进程，无需供应商登录；真实供应商结果必须独立记录，并注明平台和 Codex 版本。

## 启动与使用

```bash
java -jar execvori-server/target/execvori-server-0.3.0-SNAPSHOT.jar
```

默认地址为 `http://127.0.0.1:7820`，数据默认保存在 `~/.execvori/execvori.db`。可指定其他本地路径和端口：

```bash
java -jar execvori-server/target/execvori-server-0.3.0-SNAPSHOT.jar \
  --execvori.database.path=/absolute/local/path/execvori.db \
  --server.port=7830
```

在另一终端使用 CLI。`--server` 需要放在命令前；省略时使用默认地址：

```bash
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar --help
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar projects list
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar projects create \
  --name "示例项目" --workspace /absolute/path/to/project
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar sessions create --project PROJECT_ID
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar runs start \
  --session SESSION_ID --prompt "检查执行流程" --scenario approval
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar approvals list --run RUN_ID
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar approvals approve APPROVAL_ID
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar runs watch RUN_ID
```

将大写 ID 替换为前面命令返回的实际值。持久化 CLI 命令返回 JSON，`runs watch` 接收 SSE。此示例使用默认的 `stub` 运行时；其 `normal`、`approval`、`wait` 场景验证编排，不调用模型或工作区工具。独立 `demo` 命令仍可不启动服务端直接使用，但不会持久化任务。

## 为一个工作区启用 Codex

另行安装 Codex，并通过其受支持的 CLI 完成登录。启动服务端时显式启用适配器并指定可执行文件：

```bash
java -jar execvori-server/target/execvori-server-0.3.0-SNAPSHOT.jar \
  --execvori.codex.enabled=true \
  --execvori.codex.executable=/absolute/path/to/codex
```

项目工作区必须是已有 Git 仓库的根目录。注册项目本身不授予执行权限。创建项目后，确认其完整路径并建立 Codex 会话：

```bash
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar runtimes status
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar projects authorize PROJECT_ID \
  --workspace /absolute/path/to/project
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar sessions create \
  --project PROJECT_ID --runtime codex
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar runs start \
  --session CODEX_SESSION_ID --prompt "说明失败测试的原因，并实施针对性修复"
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar runs artifacts RUN_ID
```

Codex 会话仅支持 `normal` 场景。每次尝试使用新的 app-server 进程和供应商线程。适配器请求 workspace-write 沙箱、禁止工具网络访问并采用 `on-request` 审批；开始任务前校验实际工作区和策略。此执行路径还会关闭可选的继承集成。

当前审批桥接仅支持单次文件修改，且需要完整的变更路径全部位于授权工作区内。命令审批请求一律拒绝，因为该协议无法让适配器为提权建立可强制执行的上限。通过 `approvals list --run RUN_ID` 查看待处理文件请求，再对该请求单独批准或拒绝。工作区授权不允许无沙箱执行。

沙箱本身允许的常规操作可能直接执行，不产生单独的审批提示。工作区授权允许在该范围内执行任务，并不意味着每次文件修改都必须再次审批。

`runs cancel RUN_ID` 可能先返回非终态及 `cancellationRequestedAt`，完成所属进程清理后才记录取消终态。`projects revoke PROJECT_ID` 撤销授权，并请求取消正在该工作区执行的任务。工具输出及供应商报告的 diff 保留来源信息，本身不能独立证明代码正确。

## 持久化与恢复规则

- SQLite 迁移初始化存储；同一个数据库通过文件锁限制为一个服务端进程持有。
- 状态和有序事件提交后，客户端才能查询或订阅到它们。
- SSE 可从最后收到的事件序号重连，重启后仍能查询历史。
- 中断的运行任务或等待审批任务转为暂停，未完成审批过期；尚在队列中的任务在所属项目没有遗留工作区占用记录阻塞时，可在重启后开始。
- 已完成任务保持原有终态；重试创建关联的新尝试，不覆写原结果。

中断中的任务恢复后保持 `PAUSED`，不会自动续跑供应商状态或重放已开始的任务。**正常关闭服务端，包括按 Ctrl+C，也会暂停仍在执行的外部任务并保留工作区占用记录，即使子进程清理已完成。** 崩溃恢复和无法确认清理时同样保留该记录。发生任何这类外部任务中断后，先用 `projects guard PROJECT_ID` 检查，确认原供应商进程**及其工具子进程**均已停止，再执行 `projects reconcile PROJECT_ID --run RUN_ID --confirm-stopped`，之后才能继续在该工作区执行、重试或取消原暂停任务。如果已知原供应商进程仍存活，解除操作会被拒绝；系统不会自动杀死未知进程。

数据库应放在本地文件系统。服务端限制为回环监听，校验 Host，浏览器修改请求需具备同源及随机凭证；当前没有多用户认证、数据库加密或容器隔离。Codex 沙箱由安装的运行时与操作系统提供，具体限制见[威胁模型](docs/security/threat-model.md)。

## 工程模块与产品方向

| 模块 | 职责 |
| --- | --- |
| `execvori-domain` | 项目、会话、任务、审批、工作区授权和产物元数据 |
| `execvori-runtime-spi` | 能力声明、生命周期、取消和类型化事件 |
| `execvori-runtime-stub` | 不调用模型、不操作工作区的演示运行时 |
| `execvori-runtime-codex` | 可选 app-server 协议、限定范围审批和所属进程生命周期 |
| `execvori-control` | 执行编排与存储接口 |
| `execvori-storage` | SQLite 迁移、持久化记录/事件和进程所有权 |
| `execvori-server` | Spring Boot 3.5.16 / WebFlux API 与 SSE |
| `execvori-cli` | 本地诊断与 HTTP 控制命令 |

首版本地 Web 控制台采用 Vue 3 / TypeScript，支持中英文、跟随系统语言，以及纯黑、灰色、柔和白和白色主题；Tauri 桌面外壳、其他语言及移动控制端仍为后续计划。其他供应商、自研 Harness、远程 Worker 和通用成果验证服务属于后续阶段。

产品不设置任意的项目、会话或任务总数上限；后台并发可配置，默认 `4`，请求、事件分页和供应商输出有明确大小边界。一个会话同时仅执行一个任务，工作区执行也会串行安排以避免重叠写入。

## 开发与许可证

参见[贡献指南](CONTRIBUTING.md)、[Codex 架构决策](docs/adr/0006-optional-codex-app-server.md)、[依赖政策](docs/dependency-policy.md)及[交接文档](docs/handoff.md)。历史 [M0](docs/verification/m0.md) 与 [M1](docs/verification/m1.md) 验证均保留。

项目源码采用 [Apache License 2.0](LICENSE)，署名见 [NOTICE](NOTICE)。第三方依赖保留各自许可证。
