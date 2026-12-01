# Runtime and durable control contracts, through M8

Status: implemented contracts through M8 cover the Java runtime SPI, deterministic stub, durable local control, optional Codex/Claude Code/OpenCode adapters, native model/tool harness with local checkpoint and extension support, local DAG orchestration and opt-in remote Workers. This remains an early interface version. Protocol fixtures, packaged/browser checks and real-provider gates have separate evidence; see [M2](verification/m2.md), [M3](verification/m3.md), [M4](verification/m4.md), [M5](verification/m5.md), [M6](verification/m6.md), [M7](verification/m7.md) and [M8 verification](verification/m8.md) for observed results and remaining limits.

## Module and execution boundaries

| Module | Implemented responsibility |
| --- | --- |
| `execvori-domain` | Immutable project/session/run/approval values, managed-run metadata, workspace grants and artifact metadata |
| `execvori-runtime-spi` | Runtime/session lifecycle, capabilities, cancellation and typed event envelopes |
| `execvori-runtime-stub` | Deterministic fixture without model, tool, process or project-file execution |
| `execvori-runtime-codex` | Opt-in app-server transport, scoped approvals, tool events and owned child processes |
| `execvori-runtime-external` | Opt-in Claude stdio/OpenCode ACP file tools, policy preflight, scoped approvals and owned processes |
| `execvori-runtime-native` | Opt-in direct HTTP model/tool loop, approved files/named commands, budgets and durable usage |
| `execvori-control` | Ephemeral `DemoService`, durable `ExecutionService`/`ExecutionStore`, and `RemoteRuntime`/`RemoteCoordinator`/`RemoteWorkerStore` contracts |
| `execvori-storage` | SQLite implementation, migrations, local/remote ownership, evidence and payload serialization |
| `execvori-server` | Loopback management HTTP/SSE, separate Worker TLS gateway, standalone outbound Worker entry point and service composition |
| `execvori-cli` | Standalone demo and JDK HTTP client for persistent commands |

Domain, runtime SPI, stub and control use only the Java standard library at runtime. The CLI has no JDBC or Jackson dependency and does not open the server's database. Storage owns the application SQLite/Jackson implementation. Provider adapters own their JSON protocols; the external module also uses read-only SQLite metadata checks to reject unsafe OpenCode account modes without selecting credential values. Provider protocol fields do not leak into domain state transitions.

There are two deliberate execution paths. `DemoService.run(prompt)` creates and closes a temporary runtime/session, returning an immutable in-memory `DemoResult`; the legacy demo endpoint and standalone CLI command do not persist that result. `ExecutionService` manages stored sessions and queued attempts through an `ExecutionStore`. Its records are queryable after the caller disconnects or the server restarts.

## Discovery and capability checks

`AgentRuntime.descriptor()` returns `RuntimeDescriptor(id, name, version, capabilities)`. `availability()` returns `RuntimeAvailability(id, available, version, message)`; capability implementation and current runtime availability are different questions.

| Runtime | Advertised capabilities | Availability meaning |
| --- | --- | --- |
| `stub`, adapter version `0.1.0` | `STREAMING_TEXT`, `CANCELLATION` | Local deterministic implementation |
| `codex`, adapter version `0.3.0` | `STREAMING_TEXT`, `CANCELLATION`, `APPROVALS`, `TOOL_EVENTS`, `WORKSPACE_EXECUTION` | Explicitly enabled, executable/version and supported login probes pass |
| `claude-code`, adapter version `0.3.0` | `STREAMING_TEXT`, `CANCELLATION`, `APPROVALS`, `TOOL_EVENTS`, `WORKSPACE_EXECUTION` | Explicitly enabled; supported executable and local authentication probe; protocol and model access remain run-time gates |
| `opencode`, adapter version `0.3.0` | `STREAMING_TEXT`, `CANCELLATION`, `APPROVALS`, `TOOL_EVENTS`, `WORKSPACE_EXECUTION` | Explicitly enabled; reviewed CLI version and supported account/state mode; workspace/policy checks also run per attempt |
| `native-api`, profile version `0.6.0` | `STREAMING_TEXT`, `CANCELLATION`, `RESUME`, `APPROVALS`, `TOOL_EVENTS`, `WORKSPACE_EXECUTION`, `MCP_TOOLS`, `SKILLS`, `REPOSITORY_INSTRUCTIONS` | Operator-enabled destination/model and local key/host checks; no network probe; checkpoint continuation additionally validates its policy/workspace binding |
| `remote`, adapter version `0.8.0` | `STREAMING_TEXT`, `CANCELLATION`, `APPROVALS`, `TOOL_EVENTS`, `WORKSPACE_EXECUTION`, `REMOTE_EXECUTION` | Remote execution is enabled and the adapter is open; each attempt still requires an authorized local anchor, explicit binding and connected Worker |

An external availability version identifies the installed executable, while its descriptor version identifies the adapter. Status does not certify model access, quota or every run-specific policy check. Disabled/unavailable runtimes appear in `/api/v1/runtimes/status`; `/api/v1/runtimes` includes only currently available descriptors. Only the native adapter advertises `RESUME`, for its own committed local context images; it does not resume provider-managed threads.

`REMOTE_EXECUTION` identifies the controller-side adapter, not an arbitrary network destination.
The remote descriptor advertises the transport's implemented features; the reviewed Worker
workspace/profile binding determines which local runtime will execute. Its availability does not
certify that a particular Worker is online or has a free slot. Disabling new remote execution does
not disable reconciliation of retained leases.

`RuntimeDescriptor.requireCapability(...)` and the default `AgentRuntime.resumeSession(...)` throw `UnsupportedCapabilityException` with the runtime ID and missing capability. A newly opened session is not a resumed session.

The stub's control-plane `approval` scenario is a demonstration gate and does not advertise provider `APPROVALS`. Codex's `APPROVALS` capability has a deliberately narrow meaning: one-time, fully described in-workspace file changes. It does not support approving command escalation, arbitrary tools or additional writable roots.

## Runtime session lifecycle

1. `openSession(SessionRequest)` creates runtime-session metadata for a project definition. The project path is not itself workspace authorization. Durable control validates the grant; the Codex adapter additionally validates the existing Git repository root.
2. `RuntimeSession.execute(RunRequest, Consumer<RuntimeEvent>, CancellationToken)` synchronously executes one attempt. The caller supplies a new run UUID and non-blank prompt. An overload accepts `ApprovalHandler`; Codex's three-argument path denies requests by default.
3. Events reach the observer sequentially on the execution thread. A slow observer provides backpressure. Observer exceptions abort execution and propagate; adapters must not subsequently report successful completion.
4. One runtime session permits one active execution. Direct concurrent calls on that session fail; separate runtime sessions are independent. The in-memory execution slot is released when the call ends. Durable workspace guards and a remote Worker's unresolved lease can remain owned after an uncertain outcome.
5. `cancel()` requests cooperative cancellation of the active run. An idle session is unaffected. A caller-owned `CancellationSource` can request cancellation before execution starts.
6. `close()` is idempotent, requests cancellation and prevents further execution. Closing the runtime closes its owned sessions and prevents creation of new sessions.

The stub checks cancellation at event boundaries and before completion. It cannot forcibly stop an observer blocked in external code. A cancellation racing with terminal completion can observe a completed result. Codex owns an app-server process per execution, sends a turn interrupt on cancellation when identities are known, and stops its owned process plus observed descendants before publishing a terminal result. If cleanup cannot be confirmed, it throws `RuntimeCleanupException` without a terminal event; durable control pauses the attempt and retains its workspace guard.

Synchronous runtime execution must not run on an HTTP event-loop thread. Durable control dispatches work on owned worker threads, while HTTP adapters offload blocking control/store calls and availability probes. A slow network subscriber does not directly block the runtime observer: SSE reads committed rows independently.

## Persistent attempts and scheduling

`ManagedRun` contains `run`, `prompt`, `scenario`, nullable `previousRunId` and nullable `cancellationRequestedAt`. `Run` contains `id`, `sessionId`, `state`, `createdAt` and `updatedAt`. New attempts are inserted as `QUEUED`; accepting one does not mean it has completed.

The dispatcher claims queued work under a global concurrency bound, default `4`, and permits one active attempt per persisted session. Creating another run in an active session is allowed: it remains queued. Workspace execution is additionally serialized per project and across overlapping canonical paths. Its canonical workspace guard is acquired atomically with the running state claim. An unresolved paused guard excludes that project from dispatch. This differs from the SPI rule that a direct concurrent `execute` call on one runtime-session object is rejected.

The stub supports three scenarios:

| Scenario | Control behavior |
| --- | --- |
| `normal` | Execute the deterministic stub |
| `approval` | Record a gate, wait for a decision, then continue or fail on denial |
| `wait` | Remain active until canceled, for lifecycle/recovery verification |

Stub output does not echo raw prompts or call a provider. None of its scenarios execute the requested AI task. Codex supports `normal` only and submits the prompt to the installed external runtime after the execution boundary succeeds. Persistent prompts, project paths and retained output are plaintext SQLite data.

## Workspace and provider boundary

`WORKSPACE_EXECUTION` requires a matching stored authorization for the project's existing canonical directory. Confirmation must identify that directory; filesystem roots and overlapping grants for different projects are rejected. Authorization is rechecked before queued work executes. Registration or session creation alone does not grant execution permission. A disabled/unavailable Codex runtime rejects session creation; a usable Codex session can exist before a grant, but an ungranted run submission returns `403 WORKSPACE_NOT_AUTHORIZED` without creating an attempt.

The adapter receives operator-controlled executable/arguments and launches them as an argv list. Each attempt initializes a new app-server, reads configuration/skills, starts a fresh ephemeral provider thread, verifies effective policy and MCP isolation, then starts one turn. `CODEX_HOME`, authentication and managed provider restrictions are preserved; temporary provider SQLite/log state is placed in an owned directory and cleaned up. No authentication file is read or copied by Execvori.

The requested boundary is `workspaceWrite` for the authorized Git root, tool `networkAccess=false`, no implicit `/tmp` or environment-temp writable roots, and `approvalPolicy=on-request`. Effective cwd, sandbox and configured reviewer must match. Optional external integrations, web search and discovered skills/MCP servers are disabled. Unexpected policy, unsupported active integration or malformed protocol data fails the attempt.

Provider requests, turn/item events and completions must match the active thread/turn. Items must start before deltas or completion. JSON string/number request IDs remain distinct. An unexpected response identity, duplicate item/completion or unsupported tool cannot be treated as successful execution. Protocol frames and queues are bounded; retained text has a configured budget and reports truncation. Provider stderr is drained rather than exposed as task output.

These checks are protocol enforcement around the installed Codex runtime, not an independent host sandbox or read-confidentiality guarantee. See the [threat model](security/threat-model.md).

### Claude Code and OpenCode file-tool boundary

These adapters use fresh provider sessions and expose a narrower file-tool subset. Reads and
searches require explicit canonical regular files inside the authorized workspace. Complete
write/edit proposals are captured before approval and revalidated before mutation. Directory
searches, shell/network tools, delegation, uncontrolled plugins and unsupported tool requests
are denied. Provider-configured and managed deny rules remain effective. Startup refuses
automatic instruction/configuration sources that could cross the verified boundary.

OpenCode's private server and ACP process are both owned by the attempt. Shared persistent
database mode is refused because that server can start unrelated automations. Explicit
one-shot state must also pass read-only checks proving that known persistent databases have
no saved identity whose organization policy would otherwise be omitted. Unknown schema,
unverifiable paths or a saved identity fail closed. This mode does not migrate account state
or provide persistent OAuth integration. Exact restrictions and reviewed CLI versions are in
[external-runtimes.md](external-runtimes.md).

Both adapters enforce independent run deadlines while protocol writes or approvals are
blocked. Terminal success/cancellation follows confirmed cleanup of all observed owned
processes. These are restrictions around trusted installed CLIs, not an OS sandbox against
hostile executables or unrelated concurrent filesystem/database editors. Independent task
verification is still necessary.

## Run state

`Run.transitionTo(...)` produces a new snapshot, preserves IDs and creation time, and rejects invalid transitions or backwards update times.

| Current state | Permitted next states |
| --- | --- |
| `QUEUED` | `RUNNING`, `FAILED`, `CANCELED` |
| `RUNNING` | `WAITING_APPROVAL`, `PAUSED`, `RECOVERING`, `SUCCEEDED`, `FAILED`, `CANCELED` |
| `WAITING_APPROVAL` | `RUNNING`, `PAUSED`, `FAILED`, `CANCELED` |
| `PAUSED` | `RUNNING`, `RECOVERING`, `FAILED`, `CANCELED` |
| `RECOVERING` | `RUNNING`, `PAUSED`, `FAILED`, `CANCELED` |
| `SUCCEEDED`, `FAILED`, `CANCELED` | None; terminal snapshots cannot be reopened |

The enum permits more transitions than the current HTTP service exposes. There is no resume-original-attempt endpoint: explicit retry creates a new ID and, for Codex, a new process/thread. `PAUSED` is nonterminal. A cancellation request is metadata plus an event, not a new run state.

## Event envelope and payloads

| Field | Meaning |
| --- | --- |
| `eventId` | UUID identifying the emission |
| `runId` | Owning attempt UUID |
| `sequence` | Positive per-run sequence, starting at `1` |
| `timestamp` | UTC instant |
| `source` | Producer identity: `stub`, `codex`, `claude-code`, `opencode`, `native-api`, `remote` or `control` |
| `schemaVersion` | Currently `1` |
| `type` | Event discriminator matching its typed payload |
| `payload` | One of the known records below |

| Type | Payload |
| --- | --- |
| `STATE_CHANGED` | `StateChanged(previous, current)` |
| `TEXT_DELTA` | `TextDelta(text)` |
| `RUN_FINISHED` | `RunFinished(state, summary)` with a terminal state |
| `APPROVAL_REQUESTED` | `ApprovalRequested(approvalId, description)` |
| `APPROVAL_RESOLVED` | `ApprovalResolved(approvalId, status)` with a resolved status |
| `CANCELLATION_REQUESTED` | `CancellationRequested(reason)` |
| `RUNTIME_STARTED` | `RuntimeStarted(version, processId, threadId, model)` |
| `MODEL_USAGE` | `ModelUsage(turn, promptTokens, completionTokens, totalTokens, cumulativeTokens)` |
| `TOOL_UPDATED` | `ToolUpdated(itemId, tool, status, detail, output, exitCode, truncated)` |
| `ARTIFACT` | `Artifact(name, mediaType, content, truncated, provenance)` |

`RuntimeEvent` rejects a mismatched discriminator/payload pair. The storage codec selects a known record type for each event discriminator rather than accepting arbitrary class names from JSON.

A standalone normal stub execution emits three events: queued-to-running, fixed demonstration text and succeeded completion. Pre-cancellation emits one canceled completion; cancellation after start appends a canceled completion after the events already emitted. The stub keeps its event timestamps nondecreasing even if its supplied clock moves backwards.

For durable execution, control records the queue claim before dispatch. It validates runtime run/source/schema identities, skips only the duplicate queued-to-running start event, and persists accepted runtime payloads under the store's canonical sequence. Other state transitions and approval/cancellation records remain control-owned. Runtime adapters cannot inject those control events directly. A runtime-local sequence is not the durable cursor because control and runtime emissions share one log.

`DemoResult(runtimeId, run, events)` validates an immutable snapshot, contiguous sequences, unique IDs and agreement between the final event and terminal run. Durable results instead use `ManagedRun` plus paged event queries; they may be nonterminal.

The artifact API derives `RunArtifact` metadata from retained `ARTIFACT` events. The event UUID is the artifact ID. `byteCount` and `sha256` describe the returned UTF-8 content, and `truncated` declares incomplete retained data. Codex currently retains a provider-reported turn diff when available; tool status/output is carried in `TOOL_UPDATED`. Provenance is retained rather than relabeling provider output as independent verification. No artifact endpoint reads arbitrary workspace files.

## Storage and approval transaction boundary

`ExecutionStore` defines project/session/run queries, workspace grants, event/artifact reads, approval request/decision, cancellation and recovery. Its SQLite implementation commits before returning visible events. State changes and their corresponding events are atomic; expected-state checks reject stale writers. Reusing an event ID with the same run, source, type, payload and expected/next states returns the original stored event, including its original timestamp and sequence. Conflicting reuse is rejected.

Approval requests and resolutions use dedicated store operations so their record and event cannot diverge. A request transitions a running run to `WAITING_APPROVAL` and creates `PENDING` approval state. Approve/deny records a resolved decision and event. Stub denial fails the demonstration; a provider refusal returns control to the matched provider request, whose subsequent turn determines its outcome.

For Codex, `ApprovalHandler` receives `RuntimeApproval(providerRequestId, operation, description)` only after adapter validation. A supported request has a prior complete `fileChange` item, in-workspace path/move destinations, known change kinds, a complete reviewable diff and no additional `grantRoot`. Oversized/incomplete proposals are declined. A decision authorizes that one operation; no session-wide approval is issued. Commands are always declined because the protocol cannot constrain their sandbox escalation. Additional permission requests receive no grant; unsupported client capabilities are rejected. The callback must honor its cancellation token, including the adapter deadline, so waiting for a decision cannot evade the configured run timeout.

Repeating the same durable decision returns its existing record. Changing a resolved decision or deciding an expired request conflicts. Cancellation or recovery expires pending approvals. Executing workspace cancellation first stores a timestamp and `CANCELLATION_REQUESTED`, then signals the runtime. Confirmed cleanup precedes a terminal event, which also removes the workspace guard. Queued/unguarded paused work can move directly to canceled; guarded paused work requires reconciliation first. Revoking a grant requests active cancellation without discarding an uncertain guard. Late output cannot reopen a terminal attempt.

The database owner uses a process file lock, WAL and versioned migrations. This is a local single-owner service, not a distributed scheduler. Store timestamps cannot move backwards relative to a run's retained update time. Full schema and storage details live in the implementation and [ADR 0005](adr/0005-durable-local-runs.md).

## Event pages and SSE

`EventPage(events, terminal, lastSequence)` is an atomic snapshot. `lastSequence` is the committed log tail, which may exceed the last row in the returned page. After processing a page, advance using its last processed event sequence rather than skipping to an unread tail. Limits are bounded independently of the total retained history.

`GET /api/v1/runs/{id}/events/stream` sends the same retained envelopes as SSE: `id` is sequence, `event` is type and `data` is JSON. Reconnect starts after `max(after, Last-Event-ID)`. A terminal run's stream ends only after its retained tail is delivered. A paused run remains nonterminal, so its stream may remain open.

Stable IDs and cursors allow replay and client deduplication. They do not guarantee exactly-once network processing; clients must retain their own processed cursor. The legacy `/api/v1/demo/run` endpoint still returns a complete ephemeral JSON result rather than creating a durable run or SSE stream.

## Recovery, retry and acceptance

On controller startup, `RUNNING`, `WAITING_APPROVAL` and `RECOVERING` attempts become `PAUSED`. Pending approvals expire with resolution events, followed by a recorded state change. Previously committed event IDs remain intact. Controller-queued work can be scheduled except where an unresolved workspace guard blocks its project. Terminal states remain unchanged. Orderly shutdown, crash recovery and unconfirmed runtime cleanup all retain guards for interrupted workspace attempts. The standalone Worker's additional restart rules are described below.

`POST /api/v1/runs/{id}/retry` creates a new queued ID with `previousRunId` from an eligible paused or terminal attempt, after rechecking runtime availability, authorization and unresolved guards. It does not rewrite or resume the original. Before retrying or canceling a guarded paused attempt, reconcile the matching guard with explicit confirmation that the provider and child tools stopped. Control requires the matching paused attempt to have no active local execution. For local runtimes, a recorded original provider process is checked on that same host, and a known live original process prevents reconciliation; control does not automatically kill or adopt it. For `remote`, control delegates to lease reconciliation and never interprets a Worker PID through the controller's `ProcessHandle` API. Remote recovery first requires inspection/reconciliation on the Worker host, then confirmation of the same lease on the controller. Grant revocation or an overlapping new grant cannot bypass a retained paused guard.

During orderly shutdown the closing controller stops accepting provider events, then stops owned execution resources before closing the store. Any active external attempt is conservatively paused with its workspace guard retained, even if child-process cleanup finishes. This retains the existing durable shutdown semantics and requires explicit reconciliation after every interrupted external attempt. External hard-kill recovery does not discover/adopt orphaned processes or roll back workspace effects. Reconciliation releases stored uncertainty after operator confirmation, not after proving every host process and side effect safe.

A stub `SUCCEEDED` proves only its fixture contract. A simulated protocol success proves its tested control path. A real provider `SUCCEEDED` means the matched provider turn completed and owned-process cleanup succeeded; correctness still needs independent checks. The real M2 and M3 provider gates require a disposable actual code diff, a failing baseline followed by an unchanged passing verifier, and actual cancellation/failure evidence. Record observed results or blockers in [verification/m2.md](verification/m2.md) and [verification/m3.md](verification/m3.md). Historical [M1](verification/m1.md) and [M0](verification/m0.md) evidence remains available.

## M4 native execution additions

`native-api` advertises streaming, cancellation, approval, tool-event and workspace-execution
capabilities; M5 adds native checkpoint resume. It uses the same canonical grant, exclusive guard,
durable cancellation and approval handler. Its direct model boundary has typed messages, tool
definitions/calls, turn results and validated usage. Tool results retain content, error status,
exit code and truncation in model history. Full response validation and whole-batch admission
precede any tool action.

`MODEL_USAGE` carries `turn`, `promptTokens`, `completionTokens`, `totalTokens` and
`cumulativeTokens`. Counts are nonnegative, input plus completion equals total, and cumulative
usage is at least that turn total. Storage allows it only while RUNNING and commits it through
the same ordered event path; replay/restart preserves identity and values. This is additive
version-1 event vocabulary, so readers must support it before consuming native run history.

A native `SUCCEEDED` means a complete accounted final model response followed observed local
cleanup; it does not independently establish coding correctness. The loopback fixture gates
exercise the actual harness/file/command/control path, not provider quality or account access.
See [native-harness.md](native-harness.md) and [M4 verification](verification/m4.md).

## M5 checkpoint and submission contract

`RuntimeCheckpoint(format, content, summary)` is a bounded opaque image. Configured provider-key
values are not automatically copied into it, but retained prompt/tool data may contain sensitive
content. The adapter validates its version, binding, conversation and counters. `RuntimeJournal.save`, `begin`
and `complete` are synchronous durability boundaries supplied through the fifth `execute` argument.
Adapters without `RESUME` reject that overload. The native direct-execution overload uses a
transient journal and does not claim persisted recovery. `resumeSession` performs local-only image
preflight; a restored session consumes its image for at most one execution.

The control plane journals an intent before each model/tool operation. Completing an operation,
updating its checkpoint and recording `CHECKPOINT_SAVED` are one transaction. `OPERATION_STARTED`,
`CHECKPOINT_SAVED`, `RUN_RESUMED` and `CHECKPOINT_PAUSE_REQUESTED` are control-owned events; ordinary
adapter callbacks cannot manufacture them. Journal writes are refused once shutdown suppresses
runtime events, so incomplete evidence cannot become a recoverable image.

`POST /runs/{id}/pause` requests a stop at the next committed boundary. `RuntimePauseException`
propagates after resource cleanup and leaves the original run paused with its guard retained.
`GET /runs/{id}/checkpoint` returns summary/integrity/pending-operation/recovery metadata only.
`POST /runs/{id}/resume` requires `confirmWorkspaceReviewed: true`, an eligible paused source,
no cancellation or pending operation, completed workspace reconciliation and a valid binding.
It atomically creates one linked child and copies the exact seed; it does not reopen the source.
An uncertain operation is never replayed or treated as complete merely because the guard was cleared.

Start, fresh retry and resume accept an optional `Idempotency-Key`, scoped to action and target.
The same key/input returns its original attempt across concurrency, completion and restart;
conflicting input returns 409. The checkpoint source can have only one continuation independently
of keys. Exact byte budgets, compaction loss, active-time accounting, metadata shapes and CLI/UI
workflow are documented in [context-recovery.md](context-recovery.md).

## M6 source and MCP contract

`AgentRuntime.context(SessionRequest)` returns `RuntimeContextView`; the default reports unsupported.
The native override reads only current local source metadata. `ExecutionService.runtimeContext`
requires a current canonical workspace grant, checks managed-worktree readiness, supplies that
canonical project path and rechecks authorization after reading. HTTP
`GET /api/v1/projects/{id}/runtime-context?runtimeId=native-api` and CLI
`projects context ID [--runtime native-api]` expose paths/scopes/digests, selected skill versions,
configured MCP allowlists/environment names and instruction precedence. They never return source
bodies, argv or environment values, probe a model, or launch MCP. Runtime availability is not
required for this preview; the supported secure filesystem profile still is.

Native profile `0.6.0` implements `MCP_TOOLS`, `SKILLS` and `REPOSITORY_INSTRUCTIONS`. These flags
describe implemented capabilities, not enabled integrations. Explicit host settings select sources
and fixed-argv stdio servers; request bodies cannot alter them. MCP startup is an approved journaled
operation of kind `mcp`; tool calls use the existing `tool` intent and event vocabulary. Source and
catalog provenance is retained as bounded JSON artifacts. No new event payload or database migration
is needed. All calls, including tools advertising read-only/idempotent hints, require a separate
approval containing the complete arguments and definition digest.

Checkpoint format `execvori-native-v2` retains active skill identities and a frozen MCP catalog hash.
When MCP is configured, every image containing a model turn must contain a catalog hash. Resume
locally verifies configuration and source identity; approved MCP-process startup verifies the discovered
catalog before model or pending-tool execution. A catalog change can fail the newly created child
without reopening its historical source. Started operations with unknown outcomes cannot be replayed.
M5 v1 images are not upgraded or interpreted as v2. See [extensions.md](extensions.md) for the exact
schema subset, source limits and trust boundaries.

## M8 remote execution contract

### Authority, identity and scheduling

`RemoteRuntime` implements the existing SPI as runtime `remote`. A remote session and attempt use
the same controller `ExecutionService`, persisted session, Run UUID, cancellation record, approval
records and event log as local execution. The controller claims the Run and its workspace guard
before the adapter offers a lease; the adapter does not acquire a second claim. The controller
project still needs an explicitly authorized existing canonical directory, used as the local scope
anchor. A reviewed binding selects a Worker ID, opaque workspace alias, runtime profile and
binding revision. It neither synchronizes source files nor grants access to an arbitrary remote path.
The Worker maintains its own local attempt and correlates it with the controller lease in a durable
journal; those local records do not replace the controller's Run.

The Worker gateway is a separate opt-in TLS listener. Worker credentials, single-use enrollment
and pinned controller identity are independent of browser/management authority; the management
service remains loopback-only. An authenticated credential determines the Worker ID. Each Worker
process has a new boot ID, and every lease binds that identity to the controller Run/project,
workspace alias, selected runtime, binding revision and generation. Heartbeat/frame requests must
match that lease; the transport cannot nominate another Worker's identity or decide a controller
approval.

One Worker owns at most one executing or unresolved lease. A new offer waits for its slot; an
expired or uncertain lease is never reassigned. A `FINISHED` lease also keeps its slot while its
last frame has not been published into the controller Run. The Worker accepts only explicitly
configured `stub`/`native-api` profiles and verifies its local workspace identities and ownership.
The existing M7 local DAG API rejects nodes whose runtime advertises `REMOTE_EXECUTION`: it cannot
verify remote worktrees or common Git ancestry. Remote sessions execute as independent attempts.

### Ordered frames and approval scope

`RemoteWorkerStore` persists the lease protocol separately from the controller event log.
`RemoteFrameCodec` accepts only the following frame kinds:

| Frame kind | Accepted content and controller handling |
| --- | --- |
| `EVENT` | Typed `TEXT_DELTA`, `TOOL_UPDATED`, `ARTIFACT` or `MODEL_USAGE` payloads; `RemoteRuntime` publishes them through its ordinary observer with source `remote` |
| `APPROVAL` | A bounded `RuntimeApproval`; the adapter invokes the existing controller `ApprovalHandler` |
| `FINISHED` | Terminal Run state, bounded summary and `cleanupConfirmed`; publication requires the final-proof checks below |
| `UNCERTAIN` | Bounded cleanup/operation uncertainty; the adapter raises `RuntimeCleanupException` |

Remote frames cannot inject state transitions, approval-resolution events, cancellation events or
checkpoint-control events. `RUNTIME_STARTED` and remote process IDs are not forwarded into
controller runtime-start records, and controller reconciliation never probes a remote PID as a
local process. The controller assigns the durable event sequence; the Worker frame sequence is a
separate cursor.

Frames are ordered and bounded, with strict schemas and valid Unicode before canonical UTF-8
serialization. An accepted frame and its receive cursor commit before acknowledgement. Repeating
the same sequence and canonical content is idempotent; a conflicting replay or gap during execution
preserves uncertainty. A changed replay against retained terminal evidence is refused without
reopening completed history. The response's `lastSequence` and lease state describe what is
actually retained: a late frame can receive `UNCERTAIN` without being inserted. Network ACKs do
not establish that a terminal controller Run has been published.

The controller scopes the approval identity with the lease ID. Its retained decision must match
that lease's exact approval frame sequence and provider request ID; a changed decision conflicts.
A positive decision requires an active, unexpired, uncanceled lease and a matching active Run.
Native write/command proposals keep their existing full-description, single-operation approval
boundary. A Worker cannot grant itself approval or reuse a decision from another lease.
Heartbeats continue while the runtime waits for review.

### Final proof, cancellation and recovery

Receiving `FINISHED(cleanupConfirmed=true)` records completion evidence but does not alone release
the controller guard or Worker slot. `RemoteRuntime` consumes earlier frames in order, then the
controller's terminal store transaction rechecks the lease's `FINISHED` state, current Worker
boot/revocation, final cleanup proof, cancellation outcome and preceding processed cursor.
The Run state, terminal event, scope-anchor guard removal and final `processedSequence` advance
commit together. A pending cancellation cannot become success through a late Worker result.
Once fully published, terminal history remains immutable across duplicate ACK requests, later
revocation and later boot changes.

After delivery, terminal cancellation requires confirmed remote cleanup. The Worker measures its
remaining lease budget from request start using a monotonic clock; its independent watchdog
requests local cancellation on expiry even during network or approval waits. The cancellation
budget cannot be extended indefinitely by repeated heartbeats, and canceling an already expired
lease cannot renew its authority. Loss of delivery/cleanup certainty raises
`RuntimeCleanupException`, leaving the controller Run `PAUSED` and its guard retained.
Cancellation before any lease is created can complete without remote cleanup evidence.

Controller restart and Worker boot changes freeze previously owned leases, including unpublished
completion evidence. A Worker restart pauses interrupted local work and cancels previously queued
local attempts before normal dispatch. It does not replay accepted work. During a live process's
reconnection, only the exact durably retained pending frame is retransmitted; losing a final ACK
does not start another attempt. The original local database/journal and the persistent host
workspace claim survive process loss, so choosing another Worker state directory cannot bypass
an unresolved workspace owner.

Recovery is explicit at both ends. First stop and inspect the original Worker host, review effects
and confirm that its runtime/tools stopped; local `worker inspect` and `worker reconcile` operate
on that retained state and lease. Then controller reconciliation requires the same inactive paused
attempt and an explicit stopped-process confirmation before resolving its lease and scope-anchor
guard. The controller delegates this path to `RemoteRuntime.reconcileRun` and never uses local
`ProcessHandle` checks for remote execution. This releases reviewed uncertainty, not a rollback or
proof of all remote side effects, and does not resume the old attempt. Configuration, exact commands
and response-loss/idempotence behavior are documented in [remote-workers.md](remote-workers.md).

### Supported scope and trust boundary

The M8 adapter does not advertise `RESUME`, `MCP_TOOLS`, `SKILLS` or `REPOSITORY_INSTRUCTIONS`.
Even when its Worker executes `native-api`, this remote profile has no checkpoint continuation,
remote MCP/Skills configuration or automatic source synchronization/integration. A fresh explicit
task or linked retry may repeat prior effects and requires the applicable ownership/review checks.

TLS and scoped credentials authenticate the channel; they do not attest a hostile Worker host.
The Worker executable, its operator configuration and approved foreground programs are trusted.
Lease expiry is not proof that a disconnected machine or an external provider stopped. Canonical
workspace guards and approved named commands are not an OS sandbox; commands retain the Worker
account's host permissions. Retained events and a remote success result do not establish independent
code correctness. M8 acceptance evidence and its limits are recorded separately in
[verification/m8.md](verification/m8.md).
