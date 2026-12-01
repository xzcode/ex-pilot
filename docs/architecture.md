# Execvori EX architecture

This document describes execution through the M8 candidate and distinguishes it from the remaining [roadmap](roadmap.md). The [runtime contract](runtime-contract.md) defines the adapter boundary; [ADR 0005](adr/0005-durable-local-runs.md) records durable control, [ADR 0006](adr/0006-optional-codex-app-server.md) the optional Codex process boundary, and [ADR 0007](adr/0007-authenticated-remote-worker.md) the separate Worker transport. Implementation status and observed real-provider acceptance remain separately tracked.

## Module boundaries

The controller remains a local modular monolith with one owning server process for each database. CLI, browser and desktop views use the local HTTP API; the standalone CLI demo continues to call the original in-memory facade. Each external attempt owns its provider process/session, including OpenCode's private server and ACP process. M8 adds an outbound-only standalone Worker with its own local database; a separate controller TLS listener exposes only its authenticated Worker protocol.

```mermaid
flowchart TD
    CLI["HTTP CLI"] --> Server["WebFlux API and SSE"]
    Server --> Control["Execution control service"]
    Control --> Runtime["Runtime SPI"]
    Runtime --> Stub["Deterministic stub"]
    Runtime --> Codex["Codex adapter"]
    Runtime --> External["Claude and OpenCode adapters"]
    Runtime --> Native["Native model and context loop"]
    Native --> HTTP["Streaming model HTTP"]
    Codex --> Process["Owned app-server process"]
    External --> FileTools["Owned file-tool sessions"]
    Control --> Store["Execution store interface"]
    SQLite["SQLite adapter"] -. "implements" .-> Store
    SQLite --> DB["Projects, runs and event log"]
    Server --> SQLite
```

| Module | Responsibility |
| --- | --- |
| `execvori-domain` | Immutable project/session/run/approval values, workspace authorization and artifact metadata |
| `execvori-runtime-spi` | Runtime descriptors/capabilities, lifecycle, cancellation and typed events |
| `execvori-runtime-stub` | Deterministic runtime without model or workspace side effects |
| `execvori-runtime-codex` | Bounded JSON-RPC transport, policy validation, scoped file approvals and process cleanup |
| `execvori-runtime-external` | Claude stdio/OpenCode ACP, file-tool scope, account/policy preflight and owned processes |
| `execvori-runtime-native` | Direct model HTTP, reviewed tools, local compaction/checkpoints, scoped sources and approved MCP stdio |
| `execvori-control` | Background orchestration, approval/cancel/retry behavior and storage interface |
| `execvori-storage` | SQLite migrations, transactions, durable queries and database ownership |
| `execvori-server` | HTTP validation, composition, bounded offloading and SSE transport |
| `execvori-cli` | Command parsing, HTTP requests, JSON results and event watching |

Domain, runtime SPI, stub and control retain JDK-only production dependencies. The storage adapter owns application SQLite/Jackson persistence; provider adapters own their JSON protocols. The external module reuses SQLite JDBC only for read-only OpenCode schema/account-presence checks, without selecting credential values. The CLI uses JDK HTTP and does not open SQLite or depend on provider protocol types. Spring belongs in the server, which composes the adapters. Blocking JDBC, runtime probes and execution stay off the HTTP event loop.

## Records and transaction boundaries

SQLite stores projects, sessions, managed runs, workspace grants/guards, approvals and a per-run ordered event log. `ManagedRun` contains the immutable run snapshot, prompt, scenario, optional `previousRunId` and nullable `cancellationRequestedAt`. A retry receives a new run UUID and points to the previous attempt. Retained `ARTIFACT` events supply the artifact API; metadata hashes and byte counts describe the stored UTF-8 content.

State changes and corresponding events are committed together. Sequence numbers increase within each run, and persisted event IDs survive restarts. Event publication occurs by reading committed records; a slow or disconnected SSE client does not prevent the engine from storing new events.

The store initializes with versioned migrations and uses WAL on a local filesystem. A process-level file lock prevents another Execvori server from owning the same database. That ownership rule supports one scheduler and avoids competing startup recovery. It is not a distributed lease or protection against unrelated software directly editing SQLite files.

## Scheduling and runtime selection

Runs enter `QUEUED` and are dispatched under the configured concurrency bound, default `4`. A session has at most one active attempt; additional runs in that session remain queued. Workspace execution is additionally serialized per project and across overlapping canonical paths. Conflicting active workspace grants on different projects are rejected. Independent workspaces may execute concurrently. There is no arbitrary lifetime project/session/task-count cap.

The stub is always available. External providers are registered but disabled by default. `/api/v1/runtimes` lists descriptors passing current availability checks; `/api/v1/runtimes/status` also reports unavailable/disabled entries. Provider-specific checks cover executable/version, supported local authentication or account/state mode, with a short cache. Availability does not establish model access, quota or all per-run policy compatibility.

Only the stub supports these control-plane fixtures:

| Scenario | Behavior |
| --- | --- |
| `normal` | Execute the deterministic stub and reach `SUCCEEDED` |
| `approval` | Record an approval gate and enter `WAITING_APPROVAL`; a decision determines continuation |
| `wait` | Remain active until canceled; used to exercise cancellation and recovery |

The stub approval gate does not advertise provider `APPROVALS` or grant access to files/tools. A successful stub validates orchestration only. Codex sessions use `normal`; their prompt is passed to the external runtime after authorization and policy checks.

## Workspace execution and approval boundary

Registering a project records a path without granting permission. The authorization API requires confirmation of that project's existing canonical directory. Submission, dispatch and adapter startup validate the grant/workspace; the Codex adapter requires the Git repository root. A missing/revoked grant rejects submission before a provider attempt is created. Revocation requests cancellation of active workspace execution and prevents future dispatch.

The Codex adapter launches an executable plus an argv list, never a shell command assembled from the prompt. It creates one provider thread per attempt and requests `workspaceWrite`, the granted directory, tool networking disabled and `on-request` approvals. It reads the effective configuration, disables optional integrations and discovered skills/MCP servers, checks returned workspace/sandbox/reviewer settings, and verifies MCP isolation before the turn. It does not replace the provider home, copy authentication or override managed restrictions.

Provider requests and notifications are correlated to the current process, thread, turn and item. Approval response IDs preserve the provider's JSON string/number identity. A file-change request is exposed through the durable approval flow only when a preceding item contains the complete change list, all paths remain inside the granted workspace, and no broader `grantRoot` is requested. Command approval requests are declined: the schema cannot enforce a bounded escalation permission. Unsupported input/tool requests cannot silently acquire additional capabilities.

A repeated identical approval decision returns the existing result; changing a resolved decision or deciding an expired approval conflicts. A provider file denial is sent back to the same request, after which the provider may continue or fail. This differs from the stub's demonstration gate, where denial ends the fixture. The runtime cannot directly manufacture control-plane approval or cancellation events.

Claude Code and OpenCode use a narrower file-tool design: canonical regular-file reads/searches,
complete single-use write/edit approvals, preserved configured deny rules and no shell, network
tools or delegation. OpenCode's guard owns the file implementations to prevent implicit formatter
commands and instruction loading. Its shared-state mode is refused because the provider server
starts automations and database identities can carry mandatory organization policy. Supported
one-shot mode must pass account-presence checks as well as per-workspace checks. Detailed
contracts and limitations are in [external-runtimes.md](external-runtimes.md).

## Cancellation and process ownership

For an executing workspace runtime, cancellation first persists `CANCELLATION_REQUESTED` and `cancellationRequestedAt`. The HTTP response can still be `RUNNING` or `WAITING_APPROVAL`. The adapter interrupts the turn, stops its owned process and observed descendants, and reports the final outcome after cleanup. A workspace guard is acquired atomically with the running claim and removed with a confirmed terminal result. If cleanup cannot be confirmed, `RuntimeCleanupException` produces a pause with the guard retained, not a terminal result that releases ownership. Queued attempts or unguarded paused attempts can be canceled without an active process. Terminal states remain immutable.

Startup/run deadlines, bounded protocol frames and bounded retained outputs limit a misbehaving child. Provider stderr is drained without being returned or retained as task output. Process ownership is based on the process created by the adapter and its observed descendants; it is not a scan-and-kill of arbitrary host PIDs. This cleanup cannot guarantee containment of malicious detached processes or repair effects from an externally killed server. There is no container or process supervisor that survives the server.

## Events, pages and SSE

`GET /api/v1/runs/{id}/events` reads a bounded page after a sequence. The response includes `events`, the run's `terminal` flag and the retained `lastSequence`. Clients must not skip unread rows by treating the log's last sequence as the last row of a truncated page.

`GET /api/v1/runs/{id}/events/stream` emits persisted events as SSE. The SSE `id` is the per-run sequence; `event` is the event type and `data` is the full JSON envelope. Reconnect starts after the greater of the query's `after` value and `Last-Event-ID`. The server polls committed rows in bounded batches and closes once a terminal run's retained events have been delivered. A `PAUSED` run is not terminal.

This gives retained-event replay and a stable reconnect cursor. It does not promise exactly-once delivery across arbitrary client failures: consumers should retain the last processed sequence and deduplicate when appropriate.

Codex adds `RUNTIME_STARTED`, `TOOL_UPDATED` and `ARTIFACT` records to the same durable log. Artifact metadata includes provenance, truncation, byte count and SHA-256. Tool exit codes and provider-reported diffs retain their source: neither implies that Execvori independently tested the changed repository. Artifact content is returned as plain text with `nosniff`.

## Interruption recovery and retry

Orderly server shutdown stops accepting provider events while the controller closes, stops owned execution resources, and conservatively pauses active external attempts with their guards retained. This includes successful child-process cleanup during shutdown. The behavior preserves the existing durable shutdown semantics; further workspace execution requires explicit reconciliation after any interrupted external attempt.

Startup reconciles stored state before new work is scheduled:

| Stored state | Startup behavior |
| --- | --- |
| `QUEUED` | Eligible if its project is not blocked by an unresolved workspace guard |
| `RUNNING`, `WAITING_APPROVAL`, `RECOVERING` | Transition to `PAUSED` with a recorded state-change event |
| Pending approval on interrupted work | Resolve as `EXPIRED` and record that resolution |
| Workspace execution guard | Retain after orderly shutdown, crash or unconfirmed cleanup; require reconciliation |
| `PAUSED` | Retain the pause until an explicit user action |
| `SUCCEEDED`, `FAILED`, `CANCELED` | Preserve terminal result and event history |

The engine does not replay an interrupted execution automatically. `POST /api/v1/runs/{id}/retry` creates a linked new attempt with a fresh provider process/thread; it is not a provider session resume. A guarded paused workspace must first be explicitly reconciled before retry or cancellation. Grant revocation does not clear that guard, and overlapping new grants remain blocked.

`GET /api/v1/projects/{id}/execution-guard` returns the owning run/project, canonical workspace and acquisition time, or JSON null. Reconciliation requires the matching paused run, no active worker and explicit confirmation that the provider and its child tools have stopped. A known live original provider process is rejected. The API releases the guard without killing/adopting processes or reopening the original attempt. A pause does not prove that an orphan was located or an edit rolled back.

## Technology and access baseline

Java 21, Maven 3.9.11 and Spring Boot 3.5.16 / WebFlux remain the baseline. The root POM and wrapper properties pin actual versions. SQLite is the first storage adapter; distributed databases and middleware are not required for local operation.

Default HTTP access is `127.0.0.1:7820`; non-loopback bind addresses and separate management listeners are rejected. Browser-origin mutations require the matching loopback origin, Fetch Metadata and the current process-scoped capability. The database path defaults to `~/.execvori/execvori.db` and may be overridden with `execvori.database.path`.

Prompts, workspace paths and retained tool/artifact content are plaintext. The local user API has no multi-user authentication or database encryption. The separate M8 Worker listener has enrollment, independent credentials and TLS; controller records contain credential hashes while the Worker keeps its credential in a private local file. Provider authentication stays with the selected runtime/host. Execvori provides no independent OS isolation layer. See the [threat model](security/threat-model.md).

## Platform additions and later work

The M3 candidate adds the [Claude Code/OpenCode module](external-runtimes.md), [managed Git
worktrees](managed-worktrees.md), Vue control views and [native Tauri packaging](desktop.md). They
reuse the same control service and durable event contract. Worktree creation stores an intent plus
child project/session before Git runs; restart requires reconciliation of incomplete operations.
The desktop owns its bundled Java process over a parent lifetime pipe and accepts only that
process's exact loopback origin.

The native model/tool loop is implemented in M4, local multi-agent scheduling in M7 and authenticated
remote Workers in M8. Multi-device/mobile user controls remain M9. Runtime resume, model selection
and approvals are not interchangeable across vendors or between local and remote profiles.

The M2 fixture gate validates packaged protocol/control behavior without a provider. Its separate real gate requires an actual disposable repository change, a failing independent baseline followed by a passing verifier, and real cancellation/process-failure evidence. A blocked real environment must remain a blocked gate; passing fixtures cannot replace it. Broader tools or remote access need their own authorization, isolation and acceptance work.

## Decisions

- [ADR 0001: Modular foundation](adr/0001-modular-foundation.md)
- [ADR 0002: Runtime capabilities](adr/0002-runtime-capabilities.md)
- [ADR 0003: License and dependencies](adr/0003-license-and-dependencies.md)
- [ADR 0004: Local server boundary](adr/0004-local-server-boundary.md)
- [ADR 0005: Durable local runs](adr/0005-durable-local-runs.md)
- [ADR 0006: Optional Codex app-server](adr/0006-optional-codex-app-server.md)
- [ADR 0007: Authenticated remote Worker](adr/0007-authenticated-remote-worker.md)

## Native harness foundation

`execvori-runtime-native` implements the direct HTTP model boundary and sequential typed tool loop.
It depends on runtime SPI and Jackson; domain/SPI/control remain JDK-only. The server composes it
with the existing adapters, and the CLI remains an HTTP client. The loop validates complete model
responses and accounts usage before dispatching scoped file or approved fixed-argv command tools.
Every tool result preserves failure/exit metadata into the next model request. Provider-specific
SSE/JSON fields remain inside the module. There is no implicit model retry or tool replay.

`MODEL_USAGE` extends the version-1 event vocabulary without a database schema migration. Updated
server readers recognize it; older server binaries are not a supported downgrade path for stores
containing the new event. HTTP-only work has no invented provider PID; actual named commands
record their own PID for the existing workspace-guard reconciliation. Detailed limits and authority
are documented in [native-harness.md](native-harness.md); actual gates are in [M4 verification](verification/m4.md).


## Native context and explicit continuation (M5)

The native module owns its versioned context image, policy binding and deterministic compaction.
It measures the full encoded request before a model call, preserves original instructions and
whole recent tool exchanges, and summarizes older completed exchanges as bounded untrusted
observations. Context limits do not reset cumulative execution budgets or call identities.

The SPI `RuntimeJournal` makes persistence a synchronous execution boundary. Migration V004 adds
operation intents, checksummed checkpoints, continuation relations, pause requests and idempotency
records. A model/tool intent commits before any invocation; its known result and next checkpoint
commit atomically after normal result events. A lost acknowledgement or unfinished operation remains
uncertain. Neither reconciliation nor a process restart makes it eligible for automatic replay.

Checkpoint pause is cooperative and preserves the existing workspace guard. Explicit resume requires
a paused, uncanceled source, no unresolved operation, reconciled ownership, current-workspace review
and a matching context/policy binding. Preflight performs no model request. Child creation, source
consumption, copied seed and idempotency assignment form one transaction. The source remains a
historical paused record; its continuation independently determines whether workspace cleanup is
blocked. Model/tool operation IDs remain unique along that continuation lineage.

HTTP start, fresh retry and resume can be keyed idempotently. The browser retains an uncertain
submission and its original key in tab session storage, then offers explicit re-submission with that
same key. This prevents duplicate tasks after a lost response without introducing automatic provider
retries. The CLI supports caller-supplied keys. See [context-recovery.md](context-recovery.md) for
exact contracts and limitations and [M5 verification](verification/m5.md) for observed outcomes.

## Explicit local extensions (M6)

The native module additionally owns the bounded repository source loader, skill activation and
MCP 2025-11-25 stdio client. These remain disabled until configured by the operator. No new storage
module, network listener, credential store or scheduling layer is introduced. Other adapters retain
their earlier integration restrictions. The JDK-only SPI exposes a metadata-only `RuntimeContextView`;
the control service checks the canonical workspace grant before and after inspection. Preview never
constructs a provider session or launches an MCP program, even when execution is disabled.

Scoped AGENTS.md files and exact-version/SHA-256 skill sources form an immutable bounded snapshot.
They enter model context as subordinate data. Selected skill bodies load through `load_skill` and
remain present after compaction and continuation. File-tool writes cannot modify instruction files
or the protected skill directory; an instruction-enabled file tool cannot enter an excluded scan scope.

Each MCP server is an explicitly reviewed fixed-argv host process. Startup itself receives approval
and a durable operation intent. Bounded paginated discovery freezes the allowlisted definitions,
server version and reviewed executable digest. Every call receives separate exact-argument approval;
untrusted annotations never remove it. The existing operation journal records uncertainty after
process loss, malformed replies or catalog mutation. The client offers no remote transport or
server-initiated sampling, roots, elicitation, resources or script activation.

Native v2 images bind the source snapshot and operator extension settings, persist activated skills
and freeze the discovered catalog. Local source changes fail resume preflight before child creation.
Live catalog compatibility is checked after the child obtains fresh startup approval and before any
provider/tool work. A completed final checkpoint requires no new MCP process. The same SQLite V004
schema stores these opaque images; v1 images are deliberately refused. Full contracts and limits are
in [extensions.md](extensions.md); acceptance evidence is in [M6 verification](verification/m6.md).


## Durable local task graphs (M7)

Migration V005 binds one immutable run to each workflow node. The complete DAG, runs, dependency
edges and caller submission identity commit atomically. The existing dispatcher selects eligible
nodes after dependency/capacity filtering; the store repeats those checks at claim. The server-wide
worker pool and per-workflow active counts jointly bound concurrency. Active graphs reserve all
node workspaces and preserve each independently granted canonical Git checkout.

Graph cancellation freezes future dispatch before canceling queued nodes and cleaning up active
workers. Failed/paused/canceled nodes never satisfy prerequisites. Started work remains uncertain
after a crash, and ordinary retry/resume refuses a graph node instead of detaching its attempt.
All-successful graphs enter REVIEW_REQUIRED, preserving the distinction between execution and
verification. Dependencies transfer neither code nor tool authority.

Workflow evidence combines bounded actual Git snapshots with committed artifact/tool identities.
The execution gate excludes local dispatch/submission/grant changes while snapshots are inspected
and rechecked. Checksummed reports are append-only historical captures. Conservative changed-path
overlaps select no winner and perform no merge. [The workflow guide](multi-agent.md) defines the
exact profile, limits, APIs and operator recovery/integration steps.

## Separate remote Worker execution (M8)

Migration V006 stores enrollment token/credential hashes, Worker boot identities and catalogues,
explicit project bindings, leases, canonical ordered frames and approval decisions. `RemoteRuntime`
uses the existing Run claim, local scope-anchor grant/guard, session and concurrency slot. A lease
can be offered only for a currently owned run and a matching reviewed binding. Worker identity
comes from authentication; boot/generation/binding identity is checked at every subsequent step.

The server adapter composes a separate JDK HTTPS listener. It has no route to browser management,
SSE, Actuator or arbitrary controller history. A separate `worker --config FILE` entry point starts
an outbound-only process, private state files and its own ExecutionService/SQLite. Configured
canonical directories and `stub`/`native-api` profiles are immutable for that process; a controller
request supplies only their aliases. The controller does not transfer source or provider credentials.

Before local dispatch the Worker saves a lease journal and a host-wide workspace claim. It starts
one local run using a fixed session/idempotency identity and forwards committed events through one
persisted unacknowledged frame. An interrupted pointer update is recovered by lookup, never by
calling start again. A fresh Worker process cancels previous queued requests, preserves started
uncertainty and requires local stopped-process reconciliation for a retained host claim.

Frames are committed before ACK, validated against a strict event allowlist and published through
the existing runtime observer/approval boundaries. Remote process IDs never reach local PID checks.
The final frame's cleanup assertion, Worker/boot identity, cancellation outcome, local terminal
event and processed cursor are checked/committed at the storage boundary. A received FINISHED frame
alone cannot release the Worker slot. Exact final-frame retransmission retrieves the retained ACK.

Lease expiry, revocation, process loss and contradictory evidence preserve PAUSED/UNCERTAIN guards.
The Worker uses a monotonic watchdog and a complete-response HTTP deadline; it cannot renew itself
by delaying a response. Same-user host claims combine stable OS locks with persisted active lease
records so another Worker state directory cannot bypass uncertain process cleanup. This is an
ownership protocol among trusted local processes, not an OS sandbox or proof of a remote machine's
honesty. See [the Worker guide](remote-workers.md) and [ADR 0007](adr/0007-authenticated-remote-worker.md).
