# Execvori EX architecture

Status: proposed M0 baseline. Components below describe intended contracts, not shipped implementations.

## Architecture boundaries

```text
Desktop (Tauri + Vue) / Web / Mobile / CLI
                    |
             Control API
                    |
       Project + Session + Run service
           |                   |
      Runtime SPI          Event / approval store
       /       \
External adapters   Native harness
           \        /
           Worker SPI
             |
     Local / remote / container
```

## Technology choices

- Java 21, Maven multi-module. Core domain and runtime SPI depend only on Java; WebFlux is an adapter, not a core dependency.
- Spring Boot WebFlux for HTTP and streaming events; blocking process and file I/O runs on bounded executors, never on the HTTP event loop.
- Vue 3, TypeScript, shared UI packages; Tauri desktop shell. Mobile is a later control client, not initially a worker.
- SQLite for the local deployment, with migration scripts and transaction boundaries. Do not require Redis, MongoDB, Kafka or Kubernetes for local use. Distributed persistence and transport are later ADRs.
- Prefer documented vendor integration protocols and version/capability negotiation. No assumptions that provider sessions, approvals, tool calls or subscription authentication are interchangeable.

## Proposed repository modules

| Module | Responsibility |
| --- | --- |
| execvori-domain | Project, session, run, step, event, approval, artifact |
| execvori-runtime-spi | Runtime and worker contracts, capabilities, cancellation |
| execvori-control | Orchestration, run state machine, approvals, verification |
| execvori-storage | Local SQLite event log, projections, checkpoints |
| execvori-runtime-codex | First external runtime adapter |
| execvori-runtime-claude | Claude adapter after first integration |
| execvori-runtime-opencode | Additional adapter after protocol validation |
| execvori-harness-core | Native model/tool loop, context and budget policies |
| execvori-worker-local | Local execution and resource lifecycle |
| execvori-worker-remote | Authenticated remote worker (later) |
| execvori-server | HTTP/SSE, authentication, composition root |
| execvori-cli | CLI and developer diagnostics |
| apps/web | Shared control-plane UI |
| apps/desktop | Tauri packaging |
| apps/mobile | Remote control client (later) |

## Runtime contract

A runtime exposes discovery/capabilities, create or resume session, send input, stream typed events, interrupt/cancel, and close. Optional capabilities include approvals, checkpoint resume, model selection, structured tool events, and artifact references. Unsupported capabilities are explicit, never fabricated.

Canonical events carry run ID, monotonically increasing per-run sequence, event ID, timestamp, source, schema version, and typed payload. Persist before publication; reconnect using the last seen sequence. Deduplicate at ingestion using stable source IDs where available. Adapter logs are separate from semantic events.

Run states: QUEUED, RUNNING, WAITING_APPROVAL, PAUSED, RECOVERING, SUCCEEDED, FAILED, CANCELED. Terminal states are immutable; retries create linked attempts. A process crash does not imply task completion. Recovery reconciles the runtime's actual state; unsupported resume is explicitly surfaced.

## Native harness

Model adapters normalize streaming text, tool calls, usage, finish reason and errors. The engine assembles context, validates model tool arguments, authorizes calls, executes via workers, records results, checks budgets, and repeats. Context compaction preserves task goals, workspace references, tool provenance and validation obligations. A run succeeds only after policy-defined acceptance evidence is recorded, or explicit user acceptance when appropriate.

## Security baseline

- Local API binds loopback by default; remote exposure requires authentication and transport protection.
- Workspace and tool grants are explicit, least-privilege and deny by default. Canonicalize paths and enforce policy against symlink escapes and TOCTOU where feasible; do not confuse path checks with OS sandboxing.
- Require approval for privileged/destructive actions, sensitive outbound destinations, pushes or deployments unless covered by an explicit scoped grant.
- Git worktrees separate changes but not filesystem, credential or network access. Unrestricted host execution is an explicit trusted mode; stronger isolation uses supported OS/container boundaries.
- Keep credentials out of prompts, event logs, artifacts, repositories and frontend payloads. Use replaceable secret-storage providers, redaction and documented threat model.
- Do not automatically replay uncertain non-idempotent actions after crashes. Reconcile effects or ask for approval first.
- Remote workers later require authenticated enrollment, scoped tokens, leases, heartbeats and revocation.

## Operational requirements

No arbitrary total project/session/task limits. Bound simultaneous processes, memory, event buffers, token usage and wall-clock time. Provide cancellation and backpressure. Expose capability differences, adapter diagnostics, real test results and run cost when reported.

## Scope exclusions

M0 does not ship executable code, model subscriptions, cloud infrastructure, billing, marketplace, enterprise tenancy or formal security certification. The first implementation validates the local vertical slice before broadening the platform.
