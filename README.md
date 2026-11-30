# Execvori EX

**AI Agent Control & Execution Platform**

*From Intelligence to Execution.*

[简体中文](README.zh-CN.md) | [Architecture](docs/architecture.md) | [Development roadmap](docs/roadmap.md)

## Vision

Execvori EX is a local-first, extensible platform for running and coordinating AI agents across projects and execution environments. It combines a unified control plane for existing agent runtimes with an independently developed harness.

## Product direction

- **Control plane:** manage projects, conversations, runs, approvals, Git workspaces and agent assignments in a single interface.
- **External runtimes:** integrate Codex, Claude Code, OpenCode and other agents through supported interfaces. Each adapter declares its actual capabilities.
- **Native harness:** own the model adapter, agent loop, context management, tool execution and durable run state.
- **Worker plane:** run on local machines and, in later milestones, authorized remote hosts and isolated containers.
- **Verification:** retain evidence of builds, tests and changes rather than treating an agent's completion claim as acceptance.

## Development status

Planning / M0. No executable product or third-party runtime integration has been implemented yet.

The initial engineering baseline is Java 21 / Maven, a Spring Boot WebFlux control API, and a Vue 3 / TypeScript frontend. A Tauri desktop shell and web/mobile clients are planned. Start with one process and local SQLite; introduce remote services only when justified by real workloads.

## Design principles

- BYOK and vendor-supported authentication; no resale or unsupported reuse of subscription credentials.
- Local-first persistence, explicit remote access and provider-neutral interfaces.
- Security and approvals from the first executable milestone; a Git worktree is not a sandbox.
- No arbitrary product-level session or task-count cap; bounded concurrent execution, configurable budgets and resource controls.
- English as the default documentation language, with Chinese documentation and system-locale UI planned.
- Pure black, gray, soft white and white theme support in the client roadmap.

## Scope

The first usable release targets local project-based coding workflows, streaming events, approval gates, persisted sessions and an external agent adapter. The native harness is developed against the same runtime contract and validated separately.

See the [architecture](docs/architecture.md) and [roadmap](docs/roadmap.md) for proposed boundaries and acceptance gates.

## License

Not yet selected. Public repository visibility is not a license grant. No third-party source is imported by the planning baseline.
