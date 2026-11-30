# Execvori EX

**统一 AI 智能体控制与执行平台**

从智能到执行。

[English](README.md) · [开发指南](docs/development.md) · [架构](docs/architecture.md) · [开发路线](docs/roadmap.md)

Execvori EX 是本地优先的 AI Agent 管理与执行平台，长期采用第三方运行时适配与自研 Harness 并行发展的路线。

## 当前范围：M1 本地持久化执行

M1 在 Java 21 / Maven 工程基础上加入 SQLite 项目、会话、任务、事件与审批存储，并通过本地 WebFlux API 和 CLI 管理后台执行、取消、事件重放及显式重试。

| 已提供 | 后续计划 |
| --- | --- |
| 项目、会话、任务的持久化创建与查询 | Codex、Claude Code、OpenCode 接入 |
| 有并发边界的后台演示执行 | 真实模型调用、自研 Harness 工具执行 |
| 有序持久化事件、JSON 分页与 SSE 重连 | 上下文压缩、供应商检查点续跑 |
| 审批决定、取消、关联新任务的重试 | Git 工作区、命令执行与成果验收 |
| 重启后暂停中断任务 | 远程 Worker、多 Agent 调度 |
| 本地 HTTP API、持久化 CLI 命令与冒烟脚本 | Vue / Tauri 客户端、多语言和主题 |

**目前仍使用确定性的 stub 演示运行时。** 它不会调用模型、执行命令或修改项目工作区。提示词、工作区路径和运行历史现在会保存到本地 SQLite 数据库；数据库没有加密，也不是凭据存储。

中断中的任务在重启后进入 `PAUSED`；显式重试会创建新的任务 ID，并关联原任务。M1 不会静默重新执行此前已运行的工作，也不代表已实现供应商检查点续跑。实际验证结果见 [M1 验收记录](docs/verification/m1.md)。

## 构建

需要 **JDK 21**，首次构建需联网下载依赖。Maven Wrapper 固定使用 **Maven 3.9.11**，冒烟脚本另需 Python 3。

```bash
./mvnw -B -ntp clean verify
python3 scripts/m1-smoke.py
```

Windows 将 `./mvnw` 换为 `mvnw.cmd`，Python 使用 `python` 或 `py -3`。M1 冒烟脚本使用临时数据库和工作区，不访问用户正常使用的 Execvori 数据库。

## 启动与使用

```bash
java -jar execvori-server/target/execvori-server-0.2.0-SNAPSHOT.jar
```

默认地址为 `http://127.0.0.1:7820`，数据默认保存在 `~/.execvori/execvori.db`。可指定其他本地路径和端口：

```bash
java -jar execvori-server/target/execvori-server-0.2.0-SNAPSHOT.jar \
  --execvori.database.path=/absolute/local/path/execvori.db \
  --server.port=7830
```

在另一终端使用 CLI。`--server` 需要放在命令前；省略时使用默认地址：

```bash
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar --help
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar projects list
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar projects create \
  --name "示例项目" --workspace /absolute/path/to/project
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar sessions create --project PROJECT_ID
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar runs start \
  --session SESSION_ID --prompt "检查执行流程" --scenario approval
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar approvals list --run RUN_ID
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar approvals approve APPROVAL_ID
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar runs watch RUN_ID
```

将大写 ID 替换为前面命令返回的实际值。持久化 CLI 命令返回 JSON，`runs watch` 接收 SSE。`normal`、`approval`、`wait` 是用于验证编排行为的演示场景，不是真实 AI 任务。原有独立 `demo` 命令仍可不启动服务端直接使用，但不会持久化任务。

## 持久化与恢复规则

- SQLite 迁移初始化存储；同一个数据库通过文件锁限制为一个服务端进程持有。
- 状态和有序事件提交后，客户端才能查询或订阅到它们。
- SSE 可从最后收到的事件序号重连，重启后仍能查询历史。
- 中断的运行任务或等待审批任务转为暂停，未完成审批过期；尚在队列中的任务可在重启后开始。
- 已完成任务保持原有终态；重试创建关联的新尝试，不覆写原结果。

数据库应放在本地文件系统。当前未实现远程访问、多用户认证、加密或操作系统沙箱；服务端限制为回环监听，并拒绝带浏览器 Origin 的修改请求。详细边界见[开发指南](docs/development.md)和[威胁模型](docs/security/threat-model.md)。

## 工程模块与产品方向

| 模块 | 职责 |
| --- | --- |
| `execvori-domain` | 项目、会话、任务、审批及状态转换 |
| `execvori-runtime-spi` | 能力声明、生命周期、取消和类型化事件 |
| `execvori-runtime-stub` | 不调用模型、不操作工作区的演示运行时 |
| `execvori-control` | 执行编排与存储接口 |
| `execvori-storage` | SQLite 迁移、持久化记录/事件和进程所有权 |
| `execvori-server` | Spring Boot 3.5.16 / WebFlux API 与 SSE |
| `execvori-cli` | 本地诊断与 HTTP 控制命令 |

后续客户端计划使用 Vue 3 / TypeScript、Tauri 桌面外壳及移动控制端；默认跟随系统语言，提供纯黑、灰色、柔和白和白色主题。真实运行时接入、自研 Harness、远程 Worker 和成果验证属于后续阶段。

产品不设置任意的项目、会话或任务总数上限；后台并发可配置，默认 `4`，请求与事件分页有明确大小边界。后续供应商集成使用受支持的认证方式；本项目不提供模型订阅，也不转售 Token。

## 开发与许可证

参见[贡献指南](CONTRIBUTING.md)、[架构决策](docs/adr/0005-durable-local-runs.md)、[依赖政策](docs/dependency-policy.md)及[交接文档](docs/handoff.md)。历史 M0 验证保留在[对应记录](docs/verification/m0.md)。

项目源码采用 [Apache License 2.0](LICENSE)，署名见 [NOTICE](NOTICE)。第三方依赖保留各自许可证。
