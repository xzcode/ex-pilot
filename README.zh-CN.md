# Execvori EX

**统一 AI 智能体控制与执行平台**

从智能到执行。

[English](README.md) · [开发指南](docs/development.md) · [架构](docs/architecture.md) · [开发路线](docs/roadmap.md)

Execvori EX 是本地优先的 AI Agent 管理与执行平台，长期采用第三方运行时适配与自研 Harness 并行发展的路线。

## 当前范围：M0 工程基础

仓库已包含 Java 21 / Maven 工程、本地 WebFlux 服务端、可执行 CLI、领域模型、独立 Runtime 接口和确定性的演示运行时。

| M0 已提供 | 后续阶段计划 |
| --- | --- |
| 六个 Maven 模块与统一构建 | SQLite 持久化、重启恢复 |
| 项目、会话、任务模型及状态转换校验 | 项目/会话管理 API、持久化事件重放 |
| 运行时能力声明、类型化事件、协作式取消接口 | Codex、Claude Code、OpenCode 接入 |
| 内存中的 `stub` 演示运行时 | 真实模型调用、自研 Harness 工具执行 |
| 本地 HTTP API 与 CLI 诊断/演示命令 | Vue / Tauri 客户端、多语言和主题 |
| 构建工作流、冒烟脚本与开发文档 | 远程 Worker、多 Agent 调度、团队服务 |

**演示不会调用 AI 模型、执行命令或修改工作区。** 演示成功用于验证运行时链路，不代表 AI 已完成真实编程任务。演示结果仅存在于内存中，不支持稍后查询或重启恢复。实际验证结果见 [M0 验收记录](docs/verification/m0.md)。

## 构建与运行

需要 **JDK 21**，首次构建需要联网下载依赖。仓库内的 Maven Wrapper 固定使用 **Maven 3.9.11**，无需单独安装 Maven。冒烟脚本另需 Python 3。

在仓库根目录执行：

```bash
./mvnw -B -ntp clean verify
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar --help
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar runtimes
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar demo --prompt "检查 M0 执行链路"
python3 scripts/smoke.py
```

Windows 将 `./mvnw` 换为 `mvnw.cmd`，冒烟脚本使用 `python` 或 `py -3`。

单独启动服务端：

```bash
java -jar execvori-server/target/execvori-server-0.1.0-SNAPSHOT.jar
```

默认地址为 `http://127.0.0.1:7820`。在另一终端检查接口：

```bash
curl http://127.0.0.1:7820/actuator/health
curl http://127.0.0.1:7820/api/v1/runtimes
curl -H 'Content-Type: application/json' \
  -d '{"prompt":"Check the M0 runtime"}' \
  http://127.0.0.1:7820/api/v1/demo/run
```

M0 仅用于本机访问，没有远程认证系统；配置为非回环监听地址时会拒绝启动。接口、命令和排错说明见[开发指南](docs/development.md)，保护范围见[威胁模型](docs/security/threat-model.md)。

## 工程模块

| 模块 | 职责 |
| --- | --- |
| `execvori-domain` | 不可变领域模型与状态转换 |
| `execvori-runtime-spi` | 运行时发现、能力、会话生命周期和事件 |
| `execvori-runtime-stub` | 不调用模型、不操作工作区的演示运行时 |
| `execvori-control` | 演示编排与结果收集 |
| `execvori-server` | Spring Boot 3.5.16 / WebFlux API 与本地访问约束 |
| `execvori-cli` | 不依赖 Spring 的可执行 Java CLI |

领域层、Runtime 接口、演示适配器和控制层在运行时仅依赖 JDK。数据库、前端与其他适配器将按可运行的功能逐步加入。

## 产品方向

- 统一管理项目、会话、任务、审批、Git 工作区及 Agent 分配。
- 使用厂商支持的接口接入第三方运行时，并准确展示能力差异。
- 研发自己的模型调用、上下文、工具与持久化执行引擎。
- 从本地执行扩展到经过授权的远程 Worker 和隔离环境。
- 用实际构建、测试和代码变更证据验收任务。

客户端规划为 Vue 3 / TypeScript Web 界面、Tauri 桌面外壳及后续移动控制端；支持默认跟随系统语言，提供纯黑、灰色、柔和白和白色主题。这些客户端尚未在 M0 中实现。

产品不设置任意的项目、会话或任务总数上限；并发、请求大小、预算和资源用量需要明确控制。模型认证使用厂商支持的方式，项目不提供模型订阅，也不转售 Token。

## 开发与许可证

参见[贡献指南](CONTRIBUTING.md)、[架构决策](docs/adr/0001-modular-foundation.md)、[M1 交接文档](docs/handoff.md)及[依赖政策](docs/dependency-policy.md)。

Execvori EX 源码采用 [Apache License 2.0](LICENSE)，项目署名见 [NOTICE](NOTICE)。第三方依赖保留各自许可证。M0 没有引入其他 Agent 产品的源码。
