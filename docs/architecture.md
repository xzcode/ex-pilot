# Execvori EX architecture

This document distinguishes the M0 implementation from the longer-term architecture. The [roadmap](roadmap.md) defines later acceptance gates; the [runtime contract](runtime-contract.md) describes the current Java API.

## M0 implementation

M0 is a modular monolith. The server and CLI are separate entry points into the same Java control facade; neither requires an external model, database or execution worker.

```mermaid
flowchart TD
    Server["WebFlux server"] --> Control["Demo control service"]
    CLI["Java CLI"] --> Control
    Control --> Stub["Stub runtime"]
    Control --> SPI["Runtime SPI"]
    Stub --> SPI
    SPI --> Domain["Domain models"]
```

The four inner modules use only the JDK at runtime. The server owns HTTP serialization, request validation and reactive scheduling. The CLI owns command parsing and process exit codes. This boundary lets future clients and runtime adapters evolve without making the domain depend on a Web framework.

| Module | Implemented responsibility |
| --- | --- |
| `execvori-domain` | Project, session and run values; allowed state transitions |
| `execvori-runtime-spi` | Descriptors, explicit capabilities, runtime/session interfaces, cancellation and typed events |
| `execvori-runtime-stub` | A deterministic adapter exercising those contracts without tool or model access |
| `execvori-control` | Discover the demonstration runtime, execute a demo, collect its terminal result and events |
| `execvori-server` | Local WebFlux API, request limits and local-access guard |
| `execvori-cli` | Help, version, runtime discovery, diagnostics and demo execution |

## Execution and event boundaries

`DemoService.run(prompt)` opens a temporary runtime session, collects callback events and returns a `DemoResult`. A normal stub execution emits state change, demonstration text and a completion event with increasing per-run sequence numbers. UUIDs and timestamps vary between executions; the demonstration text and behavior are deterministic.

The Java runtime interface supports callback-based event delivery and cooperative cancellation. These features are exercised at the runtime boundary. M0's HTTP demo endpoint returns one JSON result containing the collected events after execution; it is **not** an SSE endpoint or a persisted task service. There is no public HTTP cancellation, approval or resume endpoint in M0.

Events have a run identifier, event identifier, sequence, timestamp, source, schema version and typed payload. The stub declares only its implemented capabilities. Unsupported resume is an explicit failure rather than a fake success.

The model contains `QUEUED`, `RUNNING`, `WAITING_APPROVAL`, `PAUSED`, `RECOVERING`, `SUCCEEDED`, `FAILED` and `CANCELED` states. Transitions are checked and terminal states cannot be changed. Having a state in the model does not imply that a corresponding persisted workflow or API has shipped.

M0 creates no durable event log. Persist-before-publish, replay cursors, deduplication, retries and recovery reconciliation remain M1 or later work. A successful stub run means the demonstration finished; it is not acceptance evidence for an external coding task.

## Technology baseline

- Java 21; Maven 3.9.11 through the checked-in wrapper, with plugin and dependency versions managed centrally.
- Spring Boot 3.5.16 / WebFlux at the server boundary. The synchronous demo facade is scheduled away from HTTP event-loop threads.
- Plain Java CLI packaged as an executable JAR without a Spring runtime.
- No database in M0. SQLite is the planned first persistence adapter; local deployment should not require Redis, MongoDB, Kafka or Kubernetes.
- Vue 3 / TypeScript and Tauri are client plans, not current build dependencies.

The chosen Spring Boot line supports Java 21; its requirements are documented in the [official Spring Boot 3.5 reference](https://docs.spring.io/spring-boot/3.5/system-requirements.html). The exact versions used by this checkout are in the root POM and wrapper properties.

## Local access boundary

The server binds `127.0.0.1:7820` by default and refuses non-loopback bind configuration. A separately exposed management listener is unsupported. Unsafe HTTP requests carrying a browser `Origin` are rejected; the demo endpoint requires JSON. Requests are bounded to protect memory.

This is a development boundary, not user authentication or a sandbox. Other local processes can call the API. A reverse proxy or tunnel can defeat the network boundary and is outside M0's supported setup. See the [threat model](security/threat-model.md) for remaining limitations and the requirements before adding tools.

## Planned product architecture

The control plane will own project/session/run orchestration, approvals, accepted verification evidence and durable state. Adapters will translate vendor-supported protocols into a shared contract while exposing differences in capability and lifecycle. The native harness will use the same control boundary.

| Planned component | Intended responsibility |
| --- | --- |
| Storage adapter | SQLite event log, projections, migrations and checkpoints |
| Codex / Claude Code / OpenCode adapters | Vendor runtime lifecycle, events, approvals and diagnostics |
| Native harness | Model adapters, context assembly, tool loop and budget policy |
| Worker SPI and local worker | Authorized process/file execution, cancellation and resource lifecycle |
| Remote worker | Authenticated enrollment, leases, heartbeat, revocation and reconnect |
| Web / desktop / mobile clients | Run supervision, editing, approvals and artifact presentation |

Do not create these modules until a vertical slice needs them. Each adapter must declare support for resume, approvals, structured tool events and model selection separately. Provider sessions, model credentials and subscription authentication must not be treated as interchangeable.

Before real tool execution, introduce scoped workspace/tool grants, path and symlink handling, protected secret storage, resource limits and an explicit isolation mode. Git worktrees separate changes; they do not isolate filesystem, credential or network access. Uncertain non-idempotent actions must be reconciled after crashes instead of replayed automatically.

The platform will avoid arbitrary limits on total projects, sessions or tasks while bounding active execution, queues, event buffers, memory, budgets and elapsed time. Real task success will require policy-defined build/test/change evidence or explicit acceptance where appropriate.

## Decisions

- [ADR 0001: Modular Java foundation](adr/0001-modular-foundation.md)
- [ADR 0002: Runtime capability and demonstration boundary](adr/0002-runtime-capabilities.md)
- [ADR 0003: Apache-2.0 and dependency policy](adr/0003-license-and-dependencies.md)
- [ADR 0004: Local-only M0 server](adr/0004-local-server-boundary.md)
