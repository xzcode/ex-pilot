# Execvori EX

<img src="assets/ex-brand/icon.png" width="80" height="80" alt="Execvori EX logo" />

**AI Agent Control & Execution Platform**

*From Intelligence to Execution.*

[简体中文](README.zh-CN.md) · [Development guide](docs/development.md) · [Architecture](docs/architecture.md) · [Roadmap](docs/roadmap.md)

Execvori EX is a local-first platform for running and coordinating AI agents across projects and execution environments. Its long-term direction combines adapters for existing agent runtimes with an independently developed harness.

## Current scope: M2 optional Codex integration

Execvori has SQLite-backed projects, sessions, runs, events and approvals, with a local WebFlux API and CLI. M2 adds an optional Codex app-server adapter, explicit workspace authorization, owned process execution, provider tool events and retained text artifacts. **Codex is disabled by default.** The deterministic stub remains available without a provider account.

| Available | Planned for later milestones |
| --- | --- |
| Persisted project/session/run creation and queries | Claude Code and OpenCode adapters |
| Optional Codex process adapter and workspace grants | An independently developed harness and its tools |
| Durable ordered events, JSON pagination and SSE reconnect | Context compaction and provider checkpoint resume |
| Scoped file approvals, cancellation and linked retries | Automated worktree management and broader approval policies |
| Tool events and artifacts with provenance/hash metadata | A general independent artifact-verification service |
| Local API, CLI and separate fixture/real-provider acceptance scripts | Remote workers, Tauri packaging and multi-agent scheduling |

The adapter's implementation and its acceptance evidence are separate. `scripts/m2-smoke.py` uses a clearly labeled simulated protocol peer; it proves neither a model call nor a working provider sandbox. `scripts/m2-codex-smoke.py` is the explicit real-provider gate: an actual Codex edit must fix a failing independent verifier, and real process cancellation/failure must be observed. See the [M2 verification record](docs/verification/m2.md) for the gate's observed outcome and any environment blocker. A successful version/login probe alone does not prove app-server startup, model access or quota.

Prompts, workspace paths, tool output and execution history are stored in plaintext SQLite. An enabled Codex run can send project context to the configured provider and edit its authorized Git workspace. Execvori does not read or copy Codex authentication files, supply subscriptions or store provider credentials. Review the [local execution boundary](docs/security/threat-model.md) before enabling it.

## Local Web control console (M3 work in progress)

The initial Vue 3 / TypeScript console is packaged with the server when its frontend is built.
It creates projects, sessions and runs, displays runtime availability, follows durable SSE events,
reviews approvals and artifacts, and requests cancellation or linked retries. English and Simplified
Chinese follow the system locale by default; four selectable themes are retained locally. It does not
enable a remote listener, resume provider threads or supply new provider adapters.

Build the frontend before Maven packaging (Node.js 24 is used in CI):

    cd apps/web
    npm ci --ignore-scripts --no-audit --no-fund
    npm run build
    cd ../..
    ./mvnw -B -ntp clean verify

Start the JAR below and open http://127.0.0.1:7820/ directly in a local browser. A Java-only build
without a frontend distribution remains supported for CLI/API use. The browser accepts only the
same loopback origin, with a process-scoped random capability for writes. Do not expose the local
service through a proxy or tunnel. See [the console guide](docs/web-console.md).

M3 now includes read-only Git worktree inventory for explicitly authorized projects and
installation discovery for Claude Code and OpenCode on the server PATH. Discovery does not
launch either CLI or establish login, version, model access or execution readiness. They remain
unavailable for new sessions. Worktree inspection does not create, remove, switch or authorize
another checkout. The M2 live-provider gate, executable Claude Code/OpenCode adapters, managed
worktree lifecycle and desktop packaging remain pending. The system API continues reporting M2.

## Build

Requirements: **JDK 21** and network access for the first dependency download. The checked-in wrapper selects **Maven 3.9.11**. Smoke scripts require Python 3; the M2 scripts and Codex adapter also require Git.

```bash
./mvnw -B -ntp clean verify
python3 scripts/smoke.py
python3 scripts/m1-smoke.py
python3 scripts/m2-smoke.py
```

On Windows, use `mvnw.cmd` instead of `./mvnw`, and `python` or `py -3` for Python scripts. Packaged smoke scripts use temporary databases and workspaces. Ordinary CI uses the simulated peer and needs no provider login. Real-provider results must be recorded separately, including their platform and Codex version.

## Start and use the local service

```bash
java -jar execvori-server/target/execvori-server-0.3.0-SNAPSHOT.jar
```

The server listens on `http://127.0.0.1:7820` and stores data at `~/.execvori/execvori.db` by default. To use another local database or port:

```bash
java -jar execvori-server/target/execvori-server-0.3.0-SNAPSHOT.jar \
  --execvori.database.path=/absolute/local/path/execvori.db \
  --server.port=7830
```

In another terminal, use the CLI. Place `--server` before the command; omit it for the default URL:

```bash
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar --help
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar projects list
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar projects create \
  --name "Example" --workspace /absolute/path/to/project
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar sessions create --project PROJECT_ID
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar runs start \
  --session SESSION_ID --prompt "Check the execution flow" --scenario approval
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar approvals list --run RUN_ID
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar approvals approve APPROVAL_ID
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar runs watch RUN_ID
```

Replace the uppercase IDs with values returned by the preceding commands. Persistent CLI commands return JSON; `runs watch` reads SSE. This example uses the default `stub` runtime: its `normal`, `approval` and `wait` scenarios exercise orchestration without a model or workspace tools. The standalone `demo` also remains available without a server and does not persist a run.

## Enable Codex for one workspace

Install Codex separately and authenticate through its supported CLI. Start the server with the adapter enabled and an operator-selected executable:

```bash
java -jar execvori-server/target/execvori-server-0.3.0-SNAPSHOT.jar \
  --execvori.codex.enabled=true \
  --execvori.codex.executable=/absolute/path/to/codex
```

Use an existing Git repository root as the project workspace. Project registration alone grants no execution permission. After creating the project, confirm its exact path and create a Codex session:

```bash
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar runtimes status
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar projects authorize PROJECT_ID \
  --workspace /absolute/path/to/project
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar sessions create \
  --project PROJECT_ID --runtime codex
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar runs start \
  --session CODEX_SESSION_ID --prompt "Describe the failing test and implement a focused fix"
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar runs artifacts RUN_ID
```

Codex sessions support `normal` only. Each attempt gets a fresh app-server process and provider thread. The adapter requests a workspace-write sandbox, no tool network access and `on-request` approval, and verifies the effective workspace/policy before starting the turn. Optional inherited integrations are disabled for this narrow execution path.

The supported approval bridge covers one-time file changes whose complete reported paths remain inside the granted workspace. Command approval requests are declined because this protocol does not give the adapter an enforceable ceiling on escalation. Review a pending file request with `approvals list --run RUN_ID`, then approve or deny that specific request. A grant does not authorize unsandboxed execution.

Routine operations already allowed by the sandbox may execute without an approval prompt. A workspace grant authorizes workspace work; it is not a requirement that every edit be approved separately.

`runs cancel RUN_ID` may initially return a nonterminal state with `cancellationRequestedAt`; the final cancellation is recorded after owned process cleanup. `projects revoke PROJECT_ID` removes the grant and requests cancellation of active workspace work. Tool text and provider-reported diffs retain their provenance; they do not independently establish that the resulting code is correct.

## Persistence and recovery

- SQLite migrations initialize the store; a single server process owns each database through a file lock.
- State changes and their ordered events are committed before clients can read or stream them.
- SSE reconnect uses the last received sequence. Events remain queryable after the server restarts.
- Interrupted running or approval-waiting work is paused, and stale pending approvals expire. Already queued work can start after restart when no retained workspace guard blocks its project.
- Completed runs retain their terminal state. Explicit retries create linked new attempts instead of rewriting previous results.

Recovered in-flight runs remain `PAUSED`; there is no automatic provider resume or replay of a previously started attempt. **An orderly server shutdown, including Ctrl+C, also pauses active external attempts and retains their workspace guards**, even when child-process cleanup finishes. Crash recovery and unconfirmed cleanup retain the same guard. After any such interrupted external attempt, inspect `projects guard PROJECT_ID`, confirm the previous provider **and child tools** have stopped, then use `projects reconcile PROJECT_ID --run RUN_ID --confirm-stopped` before further workspace execution or retrying/canceling that paused attempt. Reconciliation refuses a known live original provider process and performs no automatic kill.

Use a local filesystem for the database. The service enforces loopback binding, matching Host and same-origin browser capabilities; it provides no multi-user authentication, encrypted store or container boundary. Codex's sandbox is delegated to the installed runtime and operating system, with limits described in the [threat model](docs/security/threat-model.md).

## Modules and product direction

| Module | Responsibility |
| --- | --- |
| `execvori-domain` | Project/session/run/approval values, workspace grants and artifact metadata |
| `execvori-runtime-spi` | Capabilities, lifecycle, cancellation and typed events |
| `execvori-runtime-stub` | Deterministic runtime without model or workspace tools |
| `execvori-runtime-codex` | Optional app-server protocol, scoped approvals and owned process lifecycle |
| `execvori-control` | Execution orchestration and storage contracts |
| `execvori-storage` | SQLite migrations, durable records/events and ownership |
| `execvori-server` | Spring Boot 3.5.16 / WebFlux API and SSE |
| `execvori-cli` | Local diagnostics plus HTTP control commands |

The initial local Web console uses Vue 3 / TypeScript and includes English/Chinese and system-locale selection plus black, gray, soft-white and white themes. Tauri packaging, other UI languages and a later mobile control client remain planned. Other providers, the native harness, remote workers and a general verification service remain later work.

There is no arbitrary product-level project, session or task-count cap. Active execution has a configurable concurrency bound (default `4`), and request, event-page and provider-output sizes are bounded. One attempt owns a session at a time; workspace execution is also serialized to avoid overlapping writes.

## Development and license

See [CONTRIBUTING.md](CONTRIBUTING.md), [the Codex architecture decision](docs/adr/0006-optional-codex-app-server.md), [dependency policy](docs/dependency-policy.md) and [handoff](docs/handoff.md). Historical [M0](docs/verification/m0.md) and [M1](docs/verification/m1.md) validation remain available.

Project source is licensed under the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE) for attribution. Third-party dependencies retain their own licenses.
