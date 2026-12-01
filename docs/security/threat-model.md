# Local and remote execution threat model: M8 candidate

## Supported deployment and stored assets

Execvori is a single-user local service with one owning server process for each SQLite database. CLI persistent commands connect over loopback HTTP. The default stub exercises orchestration without a model or project-file access. Optional Codex, Claude Code and OpenCode adapters are disabled by default; enabling one permits its supported provider execution mode in explicitly authorized local Git workspaces.

Persistent assets include project names, workspace paths/grants, prompts, sessions, run state, approval decisions, tool output and retained artifacts. **SQLite contents are plaintext.** The application provides no provider credential store or database encryption. M8 controller records additionally contain Worker credential/token hashes, workspace bindings, leases and ordered evidence. A Worker's private identity file contains its own channel credential. Local OS account and filesystem permissions remain the boundary for stored data. Codex may send project context and prompts to its configured provider using the existing supported login; Execvori does not read or copy that login's authentication files.

## Controls and their limits

| Boundary or risk | Implemented control | Remaining limit |
| --- | --- | --- |
| Unauthenticated network API | Loopback-only bind; separate management port rejected | Local software can call it; tunnels/proxies can expose it |
| Browser-origin requests | Matching loopback Host/port, reject cross-origin requests, require same-origin fetch metadata and a random per-process capability for browser mutations; no CORS, no framing | Local native clients may still use the API without browser headers; not user authentication |
| Oversized input/workload | Request/prompt/page bounds and configurable active-run concurrency | No hostile multi-user rate limiting or tenancy system |
| Competing schedulers for one DB | File lock enforces one owning Execvori process | It is not a distributed lease or a guard against unrelated SQLite editors |
| Partial state/event updates | Transactional state changes and event appends before publication | Disk, OS and storage failures remain possible; tests are not a hardware-durability proof |
| Lost SSE connection | Durable sequence/ID and cursor-based replay | Clients must manage their processed cursor; network delivery is not exactly once |
| Unintended workspace execution | Explicit canonical-path grant; require existing Git root for Codex; recheck before execution | A grant is broad workspace permission, not a per-file correctness guarantee |
| Conflicting local execution | One active attempt per session/project; reject overlapping workspace grants and serialize workspace writes | Unrelated local applications can still modify the same files |
| Provider expands policy or integrations | Verify effective cwd/sandbox/reviewer; disable optional integrations, discovered skills and MCP servers | Enforcement ultimately depends on installed runtime/OS; protocol tests cannot prove the sandbox |
| Overbroad approval | Bridge complete in-workspace file changes only; decline command escalation and extra-root permission | Routine sandboxed operations may need no approval; unsupported capabilities remain unavailable |
| Unrelated or malformed provider messages | Match process/thread/turn/item/request identities and bounded JSON frames | A compromised executable remains outside this trust boundary |
| Hung or excessive provider output | Startup/run deadlines, bounded frames/queues/retained output, owned-process cancellation | Host resource isolation and protection from malicious detached processes are not supplied |
| Repeating work after interruption | Pause in-flight runs, retain workspace guard, expire approvals and require explicit reconciliation/retry | Operator must verify provider/child tools stopped; no automatic side-effect reconciliation |
| Reusing stale decisions | Transactional approval state; reject conflicting/expired decisions | Identical decisions are idempotent; approval is limited to the matched request |
| Local data disclosure | Safe storage/protocol errors; provider stderr drained rather than exposed | Prompts, tool content and artifacts can contain private data and remain readable locally |
| Terminal result mutation | Checked transitions; new ID for retry | Direct external database edits are unsupported |
| Mistaking output for verified correctness | Preserve artifact provenance/truncation/hash; independent real acceptance verifier | Provider success or a reported passing command does not prove the resulting code correct |

Observed acceptance and blockers are in [M2 verification](../verification/m2.md) and [M3 verification](../verification/m3.md); historical durable-control evidence remains in [M1 verification](../verification/m1.md). A simulated protocol pass is not real provider execution, a sandbox penetration test or a security certification. Codex-specific effective-sandbox controls in this table do not imply that Claude/OpenCode inherit the Codex sandbox; their narrower tool boundary is described below.

## Workspace authorization and supported approval

Project registration is metadata. A workspace grant confirms an existing absolute canonical directory, and Codex further requires its Git root. Changing a symlink target can invalidate the stored grant. Overlapping canonical grants for different projects are rejected. Revoking a grant blocks future work and requests cancellation of active work; it cannot undo edits already made.

The adapter requests a workspace-write sandbox, tool networking disabled and no implicit temporary-directory writable roots. It verifies effective policy before starting a turn. Codex's supported authentication/provider configuration and managed restrictions remain in place. Optional integrations are disabled for this limited adapter rather than silently exposing inherited tools.

An authorized run can perform routine sandboxed reads, commands and edits without producing a human approval request. When Codex requests approval, the bridge accepts only a file-change request associated with a preceding complete item. Every path and move destination must remain within the granted workspace, the complete diff must fit the review limit, and no broader `grantRoot` is accepted. The same checks run again before sending a one-time acceptance. Number and string JSON request IDs remain distinct, and stale/wrong-turn requests cannot borrow a decision.

Command approval requests are always declined because an `on-request` decision could authorize sandbox escalation and the protocol gives this adapter no enforceable ceiling. Additional permission requests receive no grant. Unknown tool/client capabilities are rejected. A denial applies to the operation; Codex may continue with allowed work or end its turn.

Path resolution checks reduce mistakes and simple escapes but do not eliminate races with another local process changing files or symlinks. The provider/OS sandbox remains the execution boundary. Workspace-write is not a guarantee that the runtime can read only that workspace, and it does not hide host credentials from an already trusted executable. Execvori does not provide a container, separate OS user or secret-filtered environment.

## Process lifecycle and uncertain effects

Execvori launches an operator-selected executable and argv list without a shell wrapper. A prompt cannot select a different binary or arbitrary startup flags. The installed executable is trusted software; this is not a sandbox for a hostile replacement binary. Each attempt gets a fresh app-server process/thread, and temporary provider SQLite/log state is created in an owned directory. Authentication is left to Codex; changing a managed home or copying credentials is not a recovery mechanism.

Cancellation first records a durable request. Terminal cancellation is reported only after cleanup of the owned process and observed descendants. If cleanup cannot be confirmed, the attempt is paused with its durable workspace guard retained. Orderly server shutdown also pauses active external attempts and retains their guards, even if child-process cleanup finishes, because the closing controller stops accepting provider events. Crash recovery keeps the same boundary. Every interrupted external attempt requires explicit reconciliation before further workspace execution. The guard blocks dispatch, new execution, retry and canceling its paused owner; revoked authorization or overlapping new grants do not bypass it. Output and frame limits apply even while clients disconnect. Provider stderr is drained without being returned as an artifact; retained task output still may contain private project data.

Startup does not discover or adopt orphaned processes. Process tracking cannot contain malicious detached descendants or survive loss of the server as an independent supervisor. Guard reconciliation requires the matching paused attempt, no active worker and explicit confirmation that the provider **and child tools** have stopped. A known live original provider PID prevents reconciliation; no automatic kill is attempted. The confirmation remains an operator trust boundary, especially when the provider never emitted a startup identity or children detached. Inspect the workspace and host before confirming. A retry uses a new process/thread and does not roll back or resume the old one.

## SQLite operating boundary

Store the database on local disk. SQLite WAL requires processes to share local state and does not support network filesystems in this deployment. Its `-wal` file can contain committed transactions; preserve the database and sidecars together after a crash and let SQLite recover them. See [SQLite's WAL documentation](https://www.sqlite.org/wal.html).

The ownership lock and WAL solve different problems: the lock prevents multiple Execvori schedulers from claiming the same tasks; SQLite transactions protect committed records. Neither encrypts contents. Do not copy only a live main database file or delete sidecar files as a repair procedure. No automated backup/retention system is included.

## Local trust and explicit exclusions

Loopback binding is not authentication. Local software able to reach the listener can read/create runs, change workspace grants and decide exposed approvals. Execvori does not distinguish separate OS users through an application login or provide team isolation. The authorization API prevents accidental execution of a merely registered path; it does not authenticate local callers. Do not expose the service through a reverse proxy, tunnel or public container port.

The default stub never edits project files. Opting into Codex changes that boundary: the external runtime may execute sandboxed commands, modify the granted workspace and contact its configured model provider. Execvori does not sell tokens or bundle subscriptions. M8 exposes only an explicitly enabled, authenticated Worker protocol on its separate TLS listener. Tool networking being disabled does not disable the provider's own model connection.

The stub's `approval` and `wait` scenarios are control-plane fixtures and do not authorize tools. The Python app-server peer deliberately simulates protocol replies and file changes; its success cannot be presented as a real model result or OS sandbox validation. The real gate must retain an actual code diff and independently executed verifier results, and must remain unpassed if its environment blocks real execution.

## Requirements before broader tools or remote access

Broader tools need an enforceable operation-specific scope and a corresponding approval design. The current file-only bridge is not a basis for blanket command approval or extra host privileges. Stronger host isolation, environment-secret controls and durable external supervision require their own design. A Git worktree separates changes, not host privileges or secrets.

Repository content, model output, tool responses and adapter logs are untrusted input. They must not change authorization or executable settings. Secret storage and redaction need their own design before accepting provider credentials; plaintext prompt/history tables are unsuitable for that purpose. Artifacts should be displayed as data with their source/truncation indicators, never executed or treated as instructions.

External actions with uncertain effects require reconciliation before replay. Explicit retry records a new attempt; it does not make deployments, pushes or destructive commands safe to repeat.

Remote user supervision remains M9 and requires its own authentication, origin/CSRF policy and revocation. M8 implements the separate Worker enrollment, TLS, leases, reconnect and revocation boundary described below; that credential cannot authorize remote user management.

## M3 local browser capability

The browser console is same-origin static content from the packaged server. The filter rejects unrecognized Host/port values to reduce DNS rebinding exposure, rejects cross-origin requests and requires same-origin fetch metadata plus an unguessable process-scoped header for browser writes. Capability acquisition requires the custom browser header and same-origin fetch metadata. The token is held only in page memory and regenerated on restart. No CORS permission, external scripts, embedding, credential persistence or public listener is added. A stale-token mutation fails visibly and is not automatically retried.

These controls address hostile websites, not malicious local programs, which can send native requests or forge headers. Local host trust remains required. Vue escapes provider text and artifacts instead of interpreting them as HTML. The browser cannot automatically reconcile a retained workspace guard. Remote authentication and stronger host isolation remain separate gates.

## M3 Claude Code and OpenCode file tools

The new adapters expose explicit regular-file reads/searches and completely reviewed writes/edits.
They deny shell, arbitrary network tools, agents, directory globbing and unsupported tools. Paths
are canonicalized, aliases/symlinks and protected control paths are rejected, and the current
file must still match the approved snapshot before a mutation is allowed. A broad workspace
grant does not approve each write: supported writes still require a single-use durable decision.
Configured and managed deny rules remain effective. Automatic instructions, custom plugins,
agent overrides and formatter side effects are checked or refused rather than silently exposed.
OpenCode uses guard-owned file implementations to avoid implicit formatter commands and
instruction loading in its built-in file tools. The exact supported subset is in
[external-runtimes.md](../external-runtimes.md).

OpenCode's server can execute scheduled work from its persistent database, while that same
database may supply an organization identity and policy. The adapter therefore refuses ordinary
shared-state mode. An explicitly selected one-shot database mode is accepted only after
read-only schema and account-presence checks against known persistent locations. These queries
do not select credential values, account IDs or task history. Saved identities, legacy credential
files, unknown schemas and unverifiable paths block the mode; their policies are not bypassed
by copying authentication or simply selecting another database. Persistent OAuth integration is
not supported by this milestone. The operator must keep provider account/configuration state
stable for an attempt; this preflight is not a lock against unrelated host-side changes.

Provider executables, their dependencies and their normal model connections remain trusted.
These restrictions do not supply an OS sandbox, container, separate user or protection from
malicious replacement binaries. An independent deadline and owned-process cleanup handle a
provider blocked on protocol input; uncertainty still pauses the attempt and retains its guard.

## M3 worktree and desktop boundaries

Managed worktrees are checkout organization, not privilege isolation. Creation/removal requires
a source grant and records durable intent first. The child project receives no inherited grant.
Git common-directory identity, pointer/backlink, UUID owner marker and lock are checked before
cleanup. Dirty tracked/untracked/ignored files, hidden index flags, dependent work and unresolved
execution state block removal. Checkout filters and executable hooks are refused without
silently removing the user's policies. Branches and history remain after successful removal.
Git process identities are not durably retained; interrupted-operation reconciliation requires
the operator to verify the prior Git process and children stopped before confirming the path.

The desktop package starts only its bundled Java service with private application data and an
OS-assigned first port. Readiness must come from its owned child PID. Later launches preserve
that port for browser preferences and fail if another listener occupies it; they do not attach
to an existing service. Navigation stays at the exact owned loopback origin, native IPC is
disabled and new-window/download requests are rejected. Closing the application requests normal
server shutdown through the parent pipe and waits for cleanup; uncertain shutdown is not
reported as stopped. The separate WebView smoke path is trusted test code, not a production
capability. Packages remain unsigned development candidates.

## M4 native model and host-command boundary

The native profile is disabled by default and has an operator-selected endpoint/model/key-variable
name. Normal endpoints require HTTPS and cannot contain URI credentials, query strings or fragments;
redirects and automatic retries/fallbacks are disabled. Numeric-loopback HTTP is an explicit local
fixture setting, not a general TLS opt-out. Discovery makes no network request. Prompts and selected
tool results are sent only as part of an explicitly enabled, workspace-authorized run.

Native file tools require secure directory-relative operations, verifiable POSIX file identities,
single links and reviewed snapshots. They refuse protected metadata, links and traversing paths.
These filesystem checks do not isolate the program from hostile processes running as the same user.
Named commands are fixed by the operator and each exact invocation requires its own approval. They
run with host account permissions and may access the network or paths outside the workspace. Only
trusted foreground commands fit this profile. Minimal child environment avoids forwarding server
API keys but does not remove the host account's other filesystem authority.

Direct command PIDs and observed descendants are tracked; unconfirmed cleanup retains the guard.
Portable process tracking cannot guarantee capture of unobserved hostile detached daemons. Local
HTTP cancellation does not acknowledge provider-side generation/billing termination. Per-response
reported usage can exceed an allowance before it is known; token thresholds are not exact spending
limits. All these limits are visible in the [native guide](../native-harness.md).


## M5 recovery and idempotency boundary

Checkpoint images contain prompts and selected tool data in plaintext; they do not contain the
provider key. The HTTP checkpoint view and journal events omit the opaque content. Images have
strict structure/size/counter validation and an accidental-corruption checksum. Policy bindings
cover model destination, operator command settings, limits and workspace identity; they are not
cryptographic protection against someone who can rewrite the local database and source files.

A checkpoint cannot make a filesystem/process/provider effect atomic with SQLite. An intent left
in flight after restart permanently blocks continuation from that source; operator reconciliation
releases the workspace guard but does not fabricate an operation result. Explicit fresh retry can
repeat effects and remains a separate action. Stop requests, shutdown evidence suppression and
journal writes share the controller's lifecycle gate so dropped events cannot produce an apparently
complete checkpoint. Cancellation requests prevent recovery even if a nearby checkpoint exists.

Compacted observations and recovery reminders are non-system conversation data. Original task
instructions remain intact. Tool output may contain hostile text, so summaries remain marked
untrusted and incomplete; the earlier tool/approval restrictions apply after recovery as before it.
A restored conversation does not prove that workspace files, command dependencies or remote effects
remain unchanged. The user reviews current workspace state; future effects receive new approvals.

Idempotency keys scope a logical submission and bind canonical valid Unicode input. They do not
authorize execution. Original grants, origin checks, runtime validation and state constraints remain.
The Web console keeps uncertain request bodies/keys in per-tab session storage (plaintext), without
API keys, and never automatically replays POST requests. No exactly-once external-effect claim is
made. See [context-recovery.md](../context-recovery.md) for the complete recovery policy.

## M6 source and MCP trust boundaries

Repository instruction discovery and Skills are opt-in. The loader reads only bounded local
AGENTS.md sources and explicitly selected version/SHA-256-pinned SKILL.md files, with secure
directory access, strict UTF-8 and link/identity checks. An explicit source limit fails the run;
it is not silent truncation. Scoped guidance and loaded skill bodies are subordinate model data.
The precedence policy is supplied to the model, while actual execution authority is enforced by
configured tools, argument validation, workspace grants and individual approvals. This distinction
does not claim that a real model can never be influenced by hostile text. Skill scripts, references,
`allowed-tools`, ancestor/global files and repository MCP configuration cannot enable execution.

Configured MCP servers are trusted host programs, with startup effects before discovery is complete.
The user reviews fixed argv, workspace, executable digest and explicit environment variable names
before process creation. Host filesystem/network permissions remain available to the program; MCP
tool schemas, a tool allowlist and annotations are not an OS sandbox. Every subsequent call requires
approval for its full arguments and definition digest, regardless of read-only or idempotency hints.
Do not put credentials in argv: it is deliberately visible in durable approval records. Explicit
environment values are not stored or logged, but a trusted program can itself read credentials
accessible to the host account or return sensitive data in tool output.

The client implements a pinned stdio subset with correlated bounded JSON-RPC, strict schemas,
bounded pagination, minimal environment and fixed deadlines. It refuses server-initiated capabilities
such as sampling/roots/elicitation and does not follow URLs, icons or resource links. stderr is
discarded under a bound. Canceled or malformed exchanges are not retried; unknown results remain
unresolved operation intents. Cleanup confirms owned processes and pipes, including writers, or
retains the existing workspace guard. Detached malicious processes are outside this host-process
profile, as with the existing named command tools.

Source/configuration changes fail local resume preflight. Executable bytes are checked around
approved startup and included in the next discovered-catalog comparison; they are not continuously
rehashed while the process runs. Changed discovered metadata fails continuation, and
tools/list_changed invalidates an active session. Catalog hashes do not freeze scripts,
dependencies, external services or files used by a trusted MCP program. Source scanning is not a
filesystem transaction against hostile concurrent host mutation; it checks identities while reading
and revalidates at model/tool boundaries. Old native v1 checkpoints are refused rather than granted
implicit M6 authority. See [extensions.md](../extensions.md) and [M6 evidence](../verification/m6.md).

## M8 remote Worker boundary

The independent Worker listener is disabled by default. Enabling it requires a valid private
PKCS12 identity and private password file, TLS 1.2/1.3 and a numeric bind address. The explicit
HTTP fixture option accepts numeric loopback only. Worker clients pin the reviewed leaf certificate,
verify its validity and hostname, follow no redirects and use complete-response time/size bounds.
Their persisted controller origin/pin cannot silently change while retaining the old credential.

A short-lived, single-enrollment token authorizes one independently generated Worker credential.
Both are hashed in the controller store. The Worker writes its credential privately before enrollment;
identical enrollment retransmission can recover a lost response. Its credential grants only hello,
poll, heartbeat and evidence submission for that same identity and owned lease, not management,
approval decisions or arbitrary history. The listener rejects browser context, unknown routes,
duplicate JSON keys, unknown fields, coerced payload types and oversized or slow exchanges.

Remote work requires an explicit local scope-anchor grant and a reviewed Worker workspace/profile
binding. The remote path is Worker-owned metadata, never a controller executable path. The Worker
accepts only configured canonical non-overlapping roots, verifies their identities and keeps its
configuration, enrollment file, identity, SQLite and host-ownership registry outside those roots.
Host commands retain host privileges and individual approvals. No OS sandbox or automatic source
transfer is supplied. M7 local DAG evidence cannot establish remote Git state and rejects that profile.

Where Java does not expose a file key, only an exactly stub-only workspace can use the explicit
canonical-path/creation-time fallback. That check does not establish stable filesystem identity.
Stub cannot run model, file tools or child processes; native/mixed profiles still require a real
file key and the existing supported secure-directory implementation.

Each lease binds Worker, boot, run, project, workspace/profile, reviewed catalogue, generation and
binding revision. Exactly ordered frames are durably acknowledged; retransmission must preserve
the same canonical content. A cleanup-confirmed completion is checked again with current authority
in the terminal-event transaction. A received completion alone cannot free the Worker slot. The
Worker uses an independent monotonic watchdog, persistent local submission identity and one retained
unacknowledged frame. Restart never replays started work, including the journal-pointer crash window.

Revocation, lease expiry, controller/Worker restart or contradictory evidence freezes unfinished
leases and preserves uncertainty. Same-user OS locks plus a persistent active-lease record prevent
another Worker state directory from bypassing an unresolved overlapping workspace after process
loss. Actual stopped-process confirmation is performed on the Worker host first, then recorded on
the controller. Remote PIDs are never looked up in the controller's local process namespace.

These controls assume an operator-enrolled, trusted Worker and local OS user. They cannot prove a
compromised Worker's output, prevent effects on a disconnected host, contain malicious detached
processes, or fence unrelated local applications/different OS users. A host operator who can edit
private state or launch trusted commands retains that authority. Per-process concurrency and input
bounds are not a hostile public multi-tenant DoS defense. Live provider quality, WAN availability,
multi-device user login, checkpoint continuation and remote MCP/Skills profiles remain separate.
