# Execvori EX

**AI Agent Control & Execution Platform**

*From Intelligence to Execution.*

[简体中文](README.zh-CN.md) · [Development guide](docs/development.md) · [Architecture](docs/architecture.md) · [Roadmap](docs/roadmap.md)

Execvori EX is a local-first platform for running and coordinating AI agents across projects and execution environments. Its long-term direction combines adapters for existing agent runtimes with an independently developed harness.

## Current scope: M1 durable local execution

M1 adds SQLite-backed projects, sessions, runs, events and approvals to the Java 21 / Maven foundation. A local WebFlux API and CLI manage background execution, cancellation, event replay and explicit retries.

| Available | Planned for later milestones |
| --- | --- |
| Persisted project/session/run creation and queries | Codex, Claude Code and OpenCode adapters |
| Bounded background execution of stub scenarios | Real model calls and native harness tools |
| Durable ordered events, JSON pagination and SSE reconnect | Context compaction and provider checkpoint resume |
| Approval decisions, cancellation and linked retry attempts | Git workspaces, local process execution and verification |
| Crash recovery that pauses interrupted work | Remote workers and multi-agent scheduling |
| Local HTTP API, persistent CLI commands and smoke scripts | Vue / Tauri clients, localization and themes |

**Execution still uses a deterministic stub.** It does not call a model, execute commands or modify the configured project workspace. Prompts, workspace paths and execution history are now stored in a local SQLite database. That database is not encrypted and is not a credential store.

Recovered in-flight runs become `PAUSED`; retry explicitly creates a new attempt with a new ID. M1 does not silently restart work that was already running or claim provider checkpoint resume. See the [M1 verification record](docs/verification/m1.md) for observed validation results.

## Build

Requirements: **JDK 21** and network access for the first dependency download. The checked-in wrapper selects **Maven 3.9.11**. Smoke scripts additionally require Python 3.

```bash
./mvnw -B -ntp clean verify
python3 scripts/m1-smoke.py
```

On Windows, use `mvnw.cmd` instead of `./mvnw`, and `python` or `py -3` for Python scripts. The M1 smoke script uses a temporary database and workspace; it does not access your normal Execvori database.

## Start and use the local service

```bash
java -jar execvori-server/target/execvori-server-0.2.0-SNAPSHOT.jar
```

The server listens on `http://127.0.0.1:7820` and stores data at `~/.execvori/execvori.db` by default. To use another local database or port:

```bash
java -jar execvori-server/target/execvori-server-0.2.0-SNAPSHOT.jar \
  --execvori.database.path=/absolute/local/path/execvori.db \
  --server.port=7830
```

In another terminal, use the CLI. Place `--server` before the command; omit it for the default URL:

```bash
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar --help
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar projects list
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar projects create \
  --name "Example" --workspace /absolute/path/to/project
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar sessions create --project PROJECT_ID
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar runs start \
  --session SESSION_ID --prompt "Check the execution flow" --scenario approval
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar approvals list --run RUN_ID
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar approvals approve APPROVAL_ID
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar runs watch RUN_ID
```

Replace the uppercase IDs with values returned by the preceding commands. Persistent CLI commands return JSON; `runs watch` reads SSE. The `normal`, `approval` and `wait` scenarios exercise orchestration; they are fixtures rather than AI tasks. The standalone `demo` command remains available without a server and does not persist a run.

## Persistence and recovery

- SQLite migrations initialize the store; a single server process owns each database through a file lock.
- State changes and their ordered events are committed before clients can read or stream them.
- SSE reconnect uses the last received sequence. Events remain queryable after the server restarts.
- Interrupted running or approval-waiting work is paused, and stale pending approvals expire. Already queued work can start after restart.
- Completed runs retain their terminal state. Explicit retries create linked new attempts instead of rewriting previous results.

Use a local filesystem for the database. Remote access, multi-user authentication, encryption and OS isolation are not implemented. The server enforces loopback binding and rejects browser-origin mutations. See the [development guide](docs/development.md) and [threat model](docs/security/threat-model.md) for exact boundaries.

## Modules and product direction

| Module | Responsibility |
| --- | --- |
| `execvori-domain` | Project, session, run and approval values; state transitions |
| `execvori-runtime-spi` | Capabilities, lifecycle, cancellation and typed events |
| `execvori-runtime-stub` | Deterministic runtime without model or workspace tools |
| `execvori-control` | Execution orchestration and storage contracts |
| `execvori-storage` | SQLite migrations, durable records/events and ownership |
| `execvori-server` | Spring Boot 3.5.16 / WebFlux API and SSE |
| `execvori-cli` | Local diagnostics plus HTTP control commands |

Future clients use Vue 3 / TypeScript, a Tauri desktop shell and a later mobile control client. The UI plan includes system-locale selection and black, gray, soft-white and white themes. Real runtime adapters, the native harness, remote workers and artifact verification are later milestones.

There is no arbitrary product-level project, session or task-count cap. Active execution has a configurable concurrency bound (default `4`), and request/event-page sizes are bounded. Supported provider authentication will be required when real integrations arrive; the project does not supply model subscriptions or resell tokens.

## Development and license

See [CONTRIBUTING.md](CONTRIBUTING.md), [architecture decisions](docs/adr/0005-durable-local-runs.md), [dependency policy](docs/dependency-policy.md) and [handoff](docs/handoff.md). Historical M0 validation remains in [its verification record](docs/verification/m0.md).

Project source is licensed under the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE) for attribution. Third-party dependencies retain their own licenses.
