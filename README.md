# Execvori EX

**AI Agent Control & Execution Platform**

*From Intelligence to Execution.*

[简体中文](README.zh-CN.md) · [Development guide](docs/development.md) · [Architecture](docs/architecture.md) · [Roadmap](docs/roadmap.md)

Execvori EX is a local-first platform for running and coordinating AI agents across projects and execution environments. Its long-term direction combines adapters for existing agent runtimes with an independently developed harness.

## Current scope: M0 engineering foundation

The repository contains a buildable Java 21 / Maven foundation with a local WebFlux server, an executable CLI, domain models, a provider-neutral runtime interface and a deterministic demonstration runtime.

| Available in M0 | Planned for later milestones |
| --- | --- |
| Six Maven modules with a shared build | SQLite persistence and restart recovery |
| Project, session and run models; guarded run transitions | Project/session management APIs and durable event replay |
| Runtime capabilities, typed events and cooperative cancellation contracts | Codex, Claude Code and OpenCode adapters |
| In-memory `stub` runtime and demonstration execution | Direct model API calls and native harness tool execution |
| Local HTTP API and CLI diagnostics/demo | Vue / Tauri clients, localization and themes |
| Build workflow, smoke script and development documents | Remote workers, multi-agent scheduling and team services |

**The demonstration does not invoke an AI model, execute commands or modify a workspace.** Its successful result verifies the runtime plumbing; it does not represent completion of an AI coding task. Demo results are in memory and are not retained for later lookup or restart recovery. See the [M0 verification record](docs/verification/m0.md) for actual validation results.

## Build and try it

Requirements: a **JDK 21** installation and network access for the first dependency download. Maven **3.9.11** is selected by the checked-in wrapper; a separate Maven installation is unnecessary. The smoke script additionally requires Python 3.

```bash
./mvnw -B -ntp clean verify
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar --help
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar runtimes
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar demo --prompt "Check the M0 runtime"
python3 scripts/smoke.py
```

On Windows, use `mvnw.cmd` in place of `./mvnw` and `python` or `py -3` for the smoke script. Commands are run from the repository root.

Start the server separately:

```bash
java -jar execvori-server/target/execvori-server-0.1.0-SNAPSHOT.jar
```

It listens on `http://127.0.0.1:7820` by default. In another terminal:

```bash
curl http://127.0.0.1:7820/actuator/health
curl http://127.0.0.1:7820/api/v1/runtimes
curl -H 'Content-Type: application/json' \
  -d '{"prompt":"Check the M0 runtime"}' \
  http://127.0.0.1:7820/api/v1/demo/run
```

M0 accepts local connections only. It has no remote authentication system and rejects a non-loopback listen address. See the [development guide](docs/development.md) for API details, CLI commands and troubleshooting, and the [threat model](docs/security/threat-model.md) for the scope of these protections.

## Modules

| Module | Responsibility |
| --- | --- |
| `execvori-domain` | Immutable project, session and run models; state transitions |
| `execvori-runtime-spi` | Runtime discovery, session lifecycle, capabilities and typed events |
| `execvori-runtime-stub` | Deterministic runtime with no model or workspace side effects |
| `execvori-control` | Demo orchestration and result collection |
| `execvori-server` | Spring Boot 3.5.16 / WebFlux API and local access controls |
| `execvori-cli` | Executable Java CLI without Spring dependencies |

The domain, runtime interface, stub and control modules depend only on the JDK at runtime. Framework integration lives at the server boundary. SQLite, a frontend and additional adapters will be added as working vertical slices rather than empty modules.

## Product direction

- Manage projects, conversations, runs, approvals, Git workspaces and agent assignments through one control plane.
- Integrate existing runtimes through their supported interfaces and expose their actual capabilities.
- Build a native harness for model calls, context, tools and durable execution state.
- Extend local execution to authorized remote workers and isolated environments.
- Retain build, test and change evidence for acceptance of real tasks.

The intended clients include Vue 3 / TypeScript for Web, a Tauri desktop shell and a later mobile control client. The client plan includes system-locale selection and black, gray, soft-white and white themes. Those clients are not part of M0.

There is no arbitrary product-level project, session or task-count limit. Execution concurrency, request size, budgets and resource use need explicit bounds. Provider authentication must use supported mechanisms; this project does not supply model subscriptions or resell tokens.

## Development and license

Start with [CONTRIBUTING.md](CONTRIBUTING.md), the [architecture decisions](docs/adr/0001-modular-foundation.md) and the [M1 handoff](docs/handoff.md). New dependencies follow the [dependency policy](docs/dependency-policy.md).

Execvori EX source is licensed under the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE) for project attribution. Third-party dependencies retain their own licenses. No source from another agent product has been imported as part of M0.
