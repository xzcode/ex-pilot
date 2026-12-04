# Development guide

## Build and artifacts

Use JDK 21, including `javac`. Set `JAVA_HOME` to the JDK when multiple Java versions are installed. The checked-in wrapper selects Maven 3.9.11 and checks the distribution against the SHA-256 value in `.mvn/wrapper/maven-wrapper.properties`.

```bash
java -version
javac -version
./mvnw --version
python3 scripts/product_metadata.py
./mvnw -B -ntp clean verify
```

On Windows use `mvnw.cmd`. First use downloads Maven, plugins and dependencies. Import the root `pom.xml` in an IDE and select JDK 21. The ten-module reactor produces these entry points (the optional Web console is built separately before Maven packaging; see [web-console.md](web-console.md)):

| Artifact | Use |
| --- | --- |
| `execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar` | Persistent local HTTP/SSE controller, optional separate Worker TLS and human HTTPS listeners, or standalone `worker --config FILE` process |
| `execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar` | Diagnostics, standalone demo, HTTP control and explicit offline storage maintenance |

Build from the repository root. For targeted development use `-pl <module> -am`; full reactor verification remains the acceptance command. Do not commit private Maven settings or package credentials.

The Maven application version is `0.17.0-SNAPSHOT`; Web/native package versions are `0.17.0`,
with product milestone M17.
The current database schema is 12.
`scripts/product_metadata.py` checks Maven parent versions, package/lock roots and Cargo/Tauri
metadata together. Adapter and runtime-profile versions have their own contracts and are not
advanced with the product version. CI records its actual checkout through
`-Dexecvori.build.revision=FULL_CHECKOUT_SHA`; native builds use the matching
`EXECVORI_BUILD_REVISION`. Both default to `unknown` locally. Do not assign a source revision to
unverified local edits. The recorded build identity is provenance, not a signature.

JUnit and browser tests isolate their disposable repositories from host Git configuration so
preinstalled Git LFS filters or hooks do not change the fixture. Explicit repository-local
filter/hook refusal tests still run. This isolation is limited to test subprocesses: production
worktree operations and the explicitly opted-in live-provider gates preserve operator settings.
The OpenCode file-tool boundary also has a Node gate:

```bash
npm ci --prefix execvori-runtime-external --ignore-scripts --no-audit --no-fund
node --test execvori-runtime-external/src/test/js/opencode-guard.test.mjs
```

Native packages, bundled Java preparation and package/UI acceptance are described in
[desktop.md](desktop.md). Historical M3 gates remain in [verification/m3.md](verification/m3.md);
M9 and M10 results remain in their own verification records. Current UI/source gates are tracked
in [M17 verification](verification/m17.md); the original productization contract is recorded in
[M11 verification](verification/m11.md) and described in
[product quality](product-quality.md). A new milestone does not complete earlier live-provider gates.

## Server and database configuration

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar
```

| Setting | Default | Meaning |
| --- | --- | --- |
| `server.address` | `127.0.0.1` | Must remain a loopback address |
| `server.port` | `7820` | HTTP and health listener |
| `execvori.database.path` | `${user.home}/.execvori/execvori.db` | SQLite database on a local filesystem |
| `execvori.execution.max-concurrency` | `4` | Maximum simultaneously executing runs, range `1..256` |
| `spring.codec.max-in-memory-size` | `64KB` | Request-body buffer limit |
| `execvori.codex.enabled` | `false` | Explicitly enable the optional external runtime |
| `execvori.codex.executable` | `codex` | Operator-selected executable name or absolute path |
| `execvori.codex.arguments` | Empty list | Optional argv prefix, useful for a controlled protocol fixture |
| `execvori.codex.model` | Unspecified | Use installed provider configuration unless explicitly selected |
| `execvori.codex.startup-timeout-seconds` | `20` | Bounded runtime startup/preflight, range `1..300` |
| `execvori.codex.run-timeout-seconds` | `300` | Bounded execution, range `1..86400` |
| `execvori.codex.max-output-chars` | `65536` | Retained provider output bound, range `1024..16777216` |

Override properties using command-line arguments, for example:

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar \
  --execvori.database.path=/absolute/local/path/execvori.db \
  --execvori.execution.max-concurrency=2 \
  --server.port=7830
```

A second server cannot own the same database; stop the original process or select another database. Use local disk rather than NFS/SMB. The store uses WAL and versioned migrations. Prompts and workspace paths are stored in plaintext; do not use prompt records as a secret store.

Stop the server with Ctrl+C. An orderly stop pauses active external attempts and retains their workspace guards, even if owned-process cleanup finishes; reconcile those interrupted attempts before further workspace execution. Preserve the database and SQLite sidecar files after a crash. Do not delete a `-wal` file to clear a lock: it can contain committed transactions. SQLite explains the local-filesystem requirement and WAL lifecycle in its [official documentation](https://www.sqlite.org/wal.html).

Non-loopback management bind addresses are rejected. An explicit `management.server.port` is also rejected, including when it equals the main port. The management API has no multi-user authentication and should not be exposed through a proxy or tunnel. M8's separately configured `execvori.remote` listener exposes only authenticated Worker operations; see [remote-workers.md](remote-workers.md).

M9 adds a third, independent surface under `execvori.access.*`: a default-off HTTPS console for
paired human devices. It uses an explicit canonical HTTPS origin, a private PKCS12 identity and
password file, and a separate numeric bind address/port (defaults `127.0.0.1:7840`). Use an
operator-controlled dedicated hostname and a certificate the intended browsers trust. Its
allowlisted project supervision routes do not expose the local management API or Worker protocol.
The complete settings, local pairing flow and role boundaries are in [remote-access.md](remote-access.md).

### Optional Codex setup

Install Git and Codex separately. Authenticate using Codex's supported CLI, then enable the adapter:

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar \
  --execvori.codex.enabled=true \
  --execvori.codex.executable=/absolute/path/to/codex
```

Execvori runs supported `--version` and `login status` probes and leaves credential access to Codex. It does not parse/copy login files or replace the provider home. A passing availability report means those local probes passed; app-server initialization, model access, quota and effective-policy compatibility are checked later or can still fail. Availability results are cached briefly.

The executable and optional arguments are operator settings, never fields supplied by a run prompt or API request. They are an argv list without shell interpolation. For the deterministic test peer, the smoke script selects Python as the executable and passes `--execvori.codex.arguments[0]=/absolute/path/to/codex_app_server.py`. That peer is a simulation, not a Codex substitute or an AI execution result.

Codex workspaces must be existing Git repository roots. Register the project, explicitly confirm its absolute path with `projects authorize ID --workspace PATH`, create a `--runtime codex` session, and submit a `normal` run. A session can exist before authorization; a run cannot start without a matching current grant. Conflicting grants for overlapping workspaces are rejected. Revocation blocks future work and requests cancellation of active execution.

The adapter requests workspace-write, no tool networking and `on-request` approvals, validates the effective policy, and disables optional inherited integrations for this execution path. A pending approval can authorize one validated in-workspace file change; command escalation requests are declined. See the [runtime contract](runtime-contract.md) and [threat model](security/threat-model.md) for the precise supported subset.

### Optional Claude Code and OpenCode setup

These adapters use `execvori.providers.claude.*` and `execvori.providers.opencode.*` operator
properties and runtime IDs `claude-code` and `opencode`. Both are disabled by default. They
expose a restricted file-tool workflow, retain one-time scoped approvals and start a new
provider session for each attempt. Configuration, supported CLI versions, account/policy
restrictions and live gate commands are documented in [external-runtimes.md](external-runtimes.md).
Enabling a provider does not grant a workspace or certify model access.

## CLI modes

The CLI separates local utilities, online control and explicit offline maintenance. `help`,
`version`, bare `runtimes`, `doctor` and `demo` work locally. `system info`, `runtimes status` and
project/session/run/approval commands connect to the persistent server. `storage inspect|backup|restore`
opens only an explicitly named offline database through the maintenance service. The local demo
does not create persisted records, and `doctor` does not check provider access or certify host security.

For another port, place `--server http://127.0.0.1:7830` **before** an online command. CLI server
URLs must be local loopback HTTP URLs. Persistent commands print JSON responses; `runs watch`
prints SSE, and `runs artifact` writes exact retained text without adding a newline. Online
control uses JDK HTTP and does not directly open SQLite. The explicit `storage` commands use
local maintenance, reject `--server`, and refuse an active database's cross-process lease.

| Command | Purpose |
| --- | --- |
| `help`, `--help`, `-h` | Usage |
| `version`, `--version`, `-V` | Build version and milestone |
| `runtimes` | Local stub descriptor/capabilities |
| `runtimes status` | Server runtime availability, including disabled/unavailable external providers |
| `doctor` | Local Java/runtime information and mode explanation |
| `demo [--prompt TEXT]` | Standalone in-memory stub demo |
| `system info` | Online, read-only product/build/data compatibility summary; no paths, environment values or credentials |
| `storage inspect --database PATH` | Offline integrity and migration-history inspection without migration |
| `storage backup --database PATH --output NEW_PATH` | Offline consistent snapshot and checksum manifest; existing outputs are refused |
| `storage restore --backup PATH --sha256 SHA256 --output NEW_PATH` | Verify the source checksum and publish a new quarantined recovery copy; never activate or overwrite a database |
| `projects list [--limit N] [--offset N]` | List stored projects |
| `projects create --name NAME --workspace PATH` | Register a project |
| `projects authorization ID` | Inspect the workspace execution grant |
| `projects authorize ID --workspace PATH` | Confirm the project's canonical workspace for execution |
| `projects revoke ID` | Revoke authorization and request active cancellation |
| `projects guard ID` | Inspect durable workspace ownership or JSON null |
| `projects reconcile ID --run RUN_ID --confirm-stopped` | Confirm provider and child tools stopped; release a matching paused guard |
| `sessions list --project ID [--limit N] [--offset N]` | List a project's sessions |
| `sessions create --project ID [--runtime stub\|codex\|claude-code\|opencode\|native-api\|remote]` | Create a session using an available configured runtime, default `stub` |
| `runs list [--session ID] [--limit N] [--offset N]` | List runs |
| `runs start --session ID --prompt TEXT [--scenario normal\|approval\|wait]` | Queue a run; external providers accept `normal` only |
| `runs show ID` | Inspect one stored run |
| `runs cancel ID` | Request cancellation |
| `runs retry ID` | Create a linked new attempt |
| `runs events ID [--after N] [--limit N]` | Read durable events |
| `runs watch ID [--after N]` | Follow retained and future events over SSE |
| `runs artifacts ID` | List retained artifact metadata |
| `runs artifact RUN_ID ARTIFACT_ID` | Write a retained artifact's UTF-8 text |
| `approvals list --run ID` | Read approval records |
| `approvals approve ID`, `approvals deny ID` | Resolve a pending approval |
| `access gateway` | Inspect the separate human HTTPS listener and reviewed origin |
| `access invitations\|devices\|audit [--limit N] [--offset N]` | List invitation metadata, paired devices or fixed-content audit records |
| `access invite --name NAME --role viewer\|operator --projects ID[,ID...] [--ttl-seconds 600] [--session-seconds 86400]` | Issue a one-use code for explicit projects and an immutable role; return the secret once |
| `access revoke DEVICE_ID` | Revoke a paired device and its server-side session |
| `access revoke-invitation INVITATION_ID` | Prevent an unused invitation from being consumed |

Exit code `0` means command success, `2` means invalid usage/input, and `1` means an execution, HTTP or transport failure. Starting a run successfully means it was accepted, not that its asynchronous execution has succeeded. Inspect the returned state or watch the run to learn its outcome.

The `access` commands also use the local loopback HTTP client. They administer human access from
the controller host; the CLI does not accept remote browser cookies or become a remote management
client. Do not retain an invitation's one-time output in shared logs. See [remote access](remote-access.md)
for expiry, lost pairing responses, scope changes and the distinction between invitation/device revocation.

Stop the application using the selected database before maintenance and preserve its SQLite
sidecars after a crash. Backup includes committed WAL data and emits a private snapshot/manifest;
these contain sensitive stored history. Restore preserves business rows in a non-executable
container and offers no activation switch. It cannot authorize replay, restore old remote access
or release workspace guards. See [product quality](product-quality.md) for complete commands,
automatic pre-migration snapshots, output ownership requirements and recovery limits.

## HTTP API

The local management base URL is `http://127.0.0.1:7820`. Identifiers are UUID strings. Creation bodies use JSON; strings are validated rather than coercing numbers or booleans. Creation and mutation endpoints currently return `200` with a representation. This table describes the loopback surface; M9 exposes only its separate [remote supervision allowlist](remote-access.md#remote-http-surface), with device authentication and project/role checks.

| Method and path | Body/query and result |
| --- | --- |
| `GET /actuator/health` | Basic application health |
| `GET /api/v1/system` | M11 development candidate / SQLITE / external-runtime preflight availability report |
| `GET /api/v1/system/info` | Read-only product version, build revision, Java/platform, current schema/compatibility and manual update mode; local management only |
| `GET /api/v1/runtimes` | Available runtime descriptors and implemented capabilities |
| `GET /api/v1/runtimes/status` | `{id, available, version, message}` entries, including unavailable runtimes |
| `GET /api/v1/projects` | Optional `limit`, `offset`; project array |
| `POST /api/v1/projects` | `{ "name": "Example", "workspace": "/absolute/path" }` |
| `GET /api/v1/projects/{id}` | One project |
| `GET /api/v1/projects/{id}/runtime-context` | Authorized local metadata preview; optional `runtimeId=native-api`, no MCP process/model request |
| `GET /api/v1/projects/{id}/execution-authorization` | Current grant, default unauthorized with null update time |
| `POST /api/v1/projects/{id}/execution-authorization` | `{ "workspace": "/absolute/path", "authorized": true }`; `false` revokes |
| `POST /api/v1/projects/{id}/execution-authorization/revoke` | No body; revoke the stored workspace grant |
| `GET /api/v1/projects/{id}/execution-guard` | `{runId, projectId, workspace, acquiredAt}` or JSON null |
| `POST /api/v1/projects/{id}/execution-guard/reconcile` | `{ "runId": "UUID", "confirmedStopped": true }`; cleared-guard receipt |
| `GET /api/v1/projects/{id}/worktrees` | Authorized Git worktree inventory |
| `GET /api/v1/projects/{id}/managed-worktrees` | Authorized managed records with `limit` and `offset` |
| `POST /api/v1/projects/{id}/managed-worktrees` | New checkout/branch/project/session; [request fields](managed-worktrees.md) |
| `POST /api/v1/projects/{id}/managed-worktrees/{worktreeId}/remove` | `{ "confirmedWorkspace": "/exact/path" }`; clean owned checkout removal |
| `POST /api/v1/projects/{id}/managed-worktrees/{worktreeId}/reconcile` | Exact path plus `confirmedStopped: true`; explicit interrupted-operation recovery |
| `GET /api/v1/sessions` | Required `projectId`, optional `limit`, `offset` |
| `POST /api/v1/sessions` | `{ "projectId": "UUID", "runtimeId": "stub" }`; external providers require availability |
| `GET /api/v1/sessions/{id}` | One session |
| `GET /api/v1/runs` | Optional `sessionId`, `limit`, `offset` |
| `POST /api/v1/runs` | `{ "sessionId": "UUID", "prompt": "text", "scenario": "normal" }` |
| `GET /api/v1/runs/{id}` | Managed run snapshot |
| `POST /api/v1/runs/{id}/cancel` | No body; run snapshot |
| `POST /api/v1/runs/{id}/retry` | No body; a new attempt with `previousRunId` |
| `GET /api/v1/runs/{id}/approvals` | Approval array |
| `POST /api/v1/approvals/{id}/decision` | `{ "approved": true }` or `{ "approved": false }` |
| `GET /api/v1/runs/{id}/events` | `after` sequence and `limit`; event page |
| `GET /api/v1/runs/{id}/events/stream` | SSE, with `after` and optional `Last-Event-ID` |
| `GET /api/v1/runs/{id}/artifacts` | Metadata array with stored-content size, SHA-256 and provenance |
| `GET /api/v1/runs/{id}/artifacts/{artifactId}/content` | UTF-8 `text/plain`, `X-Content-Type-Options: nosniff` |
| `POST /api/v1/demo/run` | Legacy non-persistent `{ "prompt": "text" }` demo |
| `GET /api/v1/access/session` | `{ "mode": "local" }`; identifies this loopback console, without a human session credential |
| `GET /api/v1/access/gateway` | Separate human listener status, configured origin and certificate digest |
| `GET /api/v1/access/invitations` | Paginated invitation metadata; never returns a plaintext code |
| `POST /api/v1/access/invitations` | `{name, role, projectIds, ttlSeconds, sessionSeconds}`; one-use code and reviewed metadata |
| `POST /api/v1/access/invitations/{id}/revoke` | `{}`; revoke that invitation |
| `GET /api/v1/access/devices` | Paginated paired-device metadata and project scope |
| `POST /api/v1/access/devices/{id}/revoke` | `{}`; revoke the paired device session |
| `GET /api/v1/access/audit` | Paginated fixed action/outcome identifiers and timestamps |

Project/session/run list pages default to `limit=100`, `offset=0`. Event pages default to `limit=100`, `after=0`. Limits range from `1` to `1000`; offsets/cursors must be nonnegative. Page sizes do not cap the total number of stored records.

Project `workspace` is a plain absolute path string, not a `file:` URI. `ManagedRun` contains `run` (IDs, state, timestamps), `prompt`, `scenario`, nullable `previousRunId` and nullable `cancellationRequestedAt`. Approval status is `PENDING`, `APPROVED`, `DENIED` or `EXPIRED`, with creation/resolution timestamps. Repeating the same approval decision is idempotent; changing it or deciding an expired request conflicts. `runtimeId` defaults to `stub`; `scenario` defaults to `normal`.

Workspace grants contain `projectId`, the confirmed `workspace`, `authorized` and `updatedAt`. Artifact metadata contains `id`, `runId`, `name`, `mediaType`, `byteCount`, `sha256`, `truncated`, `provenance` and `createdAt`. An artifact ID identifies retained event content, not an arbitrary host file. Its hash describes the stored bytes, including any declared truncation.

### Fixture scenarios and approval

For `stub`, `normal` runs a deterministic fixture, `approval` records a demonstration gate and `wait` stays active until canceled. These scenarios do not execute user-requested work or grant tool permissions. The stub does not advertise provider `APPROVALS`. For external providers, only `normal` is valid and the prompt reaches the configured runtime after authorization and provider-specific preflight.

Only one attempt per session executes at a time. An approval-waiting or `wait` fixture can hold that session's following runs in the queue; resolve/cancel it or use another session for independent work.

A supported Codex file request enters the same durable approval API after the adapter validates its complete in-workspace change list. Approving it authorizes that request only. Denying a provider operation returns a refusal to Codex; the provider may continue the turn or fail it. Unsupported command escalation requests are declined without exposing a broader approvable grant.

Example run submission for a POSIX shell:

```bash
curl -H 'Content-Type: application/json' \
  -d '{"sessionId":"REPLACE_WITH_SESSION_UUID","prompt":"Check the flow","scenario":"approval"}' \
  http://127.0.0.1:7820/api/v1/runs
```

PowerShell can use `Invoke-RestMethod` with the same URI, `-Method Post`, `-ContentType application/json` and JSON `-Body`. Browser-origin mutations are accepted only with the local same-origin checks and process-scoped capability described in [web-console.md](web-console.md). Origin-less local CLI commands remain supported.

### Cancellation and result evidence

Cancellation of an executing external attempt first records a request. The response can remain nonterminal with `cancellationRequestedAt` set. Poll or watch for the final outcome after the adapter interrupts and cleans up its owned processes. Unconfirmed cleanup pauses the attempt and retains its workspace guard. A completed terminal result cannot be reopened. Revoking a workspace grant requests the same active cancellation and prevents new execution; it does not bypass an unresolved guard.

`RUNTIME_STARTED` records provider version, process/thread identity and selected model. `TOOL_UPDATED` records typed item status and bounded output. `ARTIFACT` retains text such as provider-reported diffs/output, with provenance and a truncation marker. These are runtime observations; they do not independently verify a coding result. The real smoke's separate verifier provides acceptance evidence for its disposable task only.

### Event pagination and reconnect

Event pages contain `events`, `terminal` and `lastSequence`. `lastSequence` is the committed log tail, which may be later than the last event returned in a bounded page. Advance a page cursor to the last **processed event's** sequence; do not jump over unread pages.

SSE frames use the event sequence as `id`, the event type as `event`, and the full JSON envelope as `data`. To reconnect after sequence 5:

```bash
curl -N -H 'Last-Event-ID: 5' \
  http://127.0.0.1:7820/api/v1/runs/RUN_ID/events/stream
```

When both `after` and `Last-Event-ID` are supplied, the larger nonnegative cursor wins. The stream closes after it delivers all committed events for a terminal run. `PAUSED` is not terminal, so watching a recovered paused run can remain open. Stop the CLI watcher with Ctrl+C when appropriate.

### Restart behavior

Queued runs can be scheduled after restart if no retained workspace guard blocks their project. Previously `RUNNING`, `WAITING_APPROVAL` or `RECOVERING` runs become `PAUSED`, with recovery events; their pending approvals expire. Completed run states and historical event IDs remain intact. No interrupted execution is automatically replayed.

Orderly shutdown stops accepting provider events while the controller closes. It conservatively pauses any active external attempt and retains its workspace guard, including when process cleanup finishes. Crash recovery and unconfirmed cleanup use the same retained-guard boundary. After any interrupted external attempt, its project is excluded from dispatch and new execution/retry is refused until explicit reconciliation. The guard also prevents canceling its paused owner merely to clear uncertainty. Inspect `projects guard PROJECT_ID` and verify that the original provider and all child tools have stopped. Then run:

```bash
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar projects reconcile PROJECT_ID \
  --run PAUSED_RUN_ID --confirm-stopped
```

The flag is a positive operator assertion; do not issue it merely because a run says paused. The server requires the matching paused attempt and no active worker, and refuses a known live original provider PID. It does not kill unknown processes or prove that every detached child is gone. Revocation or an overlapping new project cannot bypass a retained paused guard.

After reconciliation, use `runs retry ID` for a linked new attempt or cancel the original paused record. Retry creates a fresh provider process/thread; it does not resume internal provider state. Restart recovery does not discover or adopt orphaned child processes after an external hard kill.

### Errors and bounds

Prompts are limited to 16,384 UTF-16 code units; the default body buffer is 64 KiB. Project names are limited to 256 code units and workspace strings to 4,096. Request controls do not impose a lifetime task-count cap.

| Status | Typical cause |
| --- | --- |
| `400` | Invalid JSON, fields, scenario, UUID, cursor or page size |
| `403` | Invalid Host, cross-origin/unauthorized browser mutation, missing/revoked/mismatched workspace grant, or unresolved interrupted execution |
| `404` | Resource or route does not exist |
| `409` | Conflicting approval/state/guard operation, overlapping grant, or a known provider still running during reconciliation |
| `413` | Request body exceeds the configured buffer limit |
| `415` | A JSON endpoint receives the wrong media type |
| `500` | Storage operation cannot complete; response omits database internals |
| `503` | Selected runtime is disabled, unavailable or lacks usable local login |

Handled application errors use `code` and `message`. Framework routing errors may have a different envelope. Error responses do not include stack traces or request bodies.

## Verification

After building, run:

```bash
python3 scripts/smoke.py
python3 scripts/m1-smoke.py
python3 scripts/m2-smoke.py
python3 scripts/m4-smoke.py
python3 scripts/m5-smoke.py
python3 scripts/m6-smoke.py
python3 scripts/m7-smoke.py
python3 scripts/m8-smoke.py
python3 scripts/m9-smoke.py
python3 scripts/m10-smoke.py
python3 scripts/m11-smoke.py
```

Python 3 is required; the M2 and worktree fixtures also require Git. These use temporary workspace/database directories, selected unused loopback ports and packaged JARs. M1 covers persistent CLI reads, SSE reconnect, approval, cancellation and true kill/restart recovery. M2 launches a deterministic Python protocol peer and covers runtime availability, authorization refusal/grant/revocation, correlated file approval, command denial, API/CLI artifact retention, process cancellation, unexpected exit and hard-kill/restart with an unreleased guard. It confirms its controlled peer stopped before explicitly reconciling that guard and permitting a new attempt. The peer's file change is simulated. Evidence goes under ignored `target/m1-smoke/` and `target/m2-smoke/`.

The later milestone sections below describe their additional lifecycle and integration scenarios.
M8/M9 TLS fixtures require the full JDK's `keytool` and private disposable identity files. M9 tests
the real HTTPS listener and separate device sessions; same-host fixtures do not establish deployed
WAN connectivity or browser trust configuration on a user's device. Run `npm test` in `apps/web`
after packaging for the browser suite. Commands here define the gates; only completed executions
recorded in the corresponding verification document count as passes.

The real-provider gate is an explicit separate command using an installed, authenticated Codex:

```bash
python3 scripts/m2-codex-smoke.py \
  --codex /absolute/path/to/codex \
  --run-real-provider
```

It creates a disposable Git repository containing a defective `merge_intervals` function and a separate verifier outside that workspace. The baseline must fail, actual Codex must change only the designated source, and the unchanged verifier must then pass. Further runs verify cancellation and injected death of actual owned Codex processes. It records the executable version, packaged JAR hashes, prompt, run/events/artifacts, real diff, independent before/after output and overall result under ignored `target/m2-codex-smoke/`. It uses the existing supported login and never reads or copies authentication files. It does not blanket-approve real provider requests; an encountered pending approval is saved for inspection and leaves the gate unpassed.

A real startup/authentication/policy blocker must be reported separately from fixture success. Do not change managed provider permissions, replace its home or copy credentials to manufacture a pass. Ordinary CI has no real-provider requirement or login. A committed workflow is not a passing run, and passing protocol fixtures is not real Codex evidence. Record observed commands/platforms/results in [M2 verification](verification/m2.md); historical [M0](verification/m0.md) and [M1](verification/m1.md) evidence remains unchanged. See [handoff](handoff.md) for remaining acceptance work.

## Troubleshooting

| Symptom | Action |
| --- | --- |
| Compiler unavailable | Install/select a full JDK, not just a JRE |
| Dependency download fails | Check Maven Central connectivity and local proxy/mirror settings |
| Port already in use | Stop the other process or select another loopback port |
| Database already owned | Stop the owning server or use a different database; do not delete active lock/SQLite files |
| Run is paused after shutdown/restart | Inspect its history; reconcile any workspace guard before retrying or canceling |
| Paused Codex workspace remains blocked | Inspect its guard, verify provider/child-tool termination, then explicitly reconcile before retry/cancel |
| Stream stays open for paused run | Expected: paused is nonterminal; decide whether to retry/cancel or stop watching |
| Successful stub made no code changes | Expected: the stub does not use a model or workspace tools |
| Codex not listed by `runtimes` | Use `runtimes status`; enable/configure the runtime and inspect its reason |
| Codex preflight passes but run fails | Inspect retained events; app-server policy/startup/model access can still fail |
| `WORKSPACE_NOT_AUTHORIZED` | Confirm the exact registered existing workspace with `projects authorize` |
| Command approval is declined | Expected for this scoped adapter; it cannot authorize sandbox escalation |
| Cancel request still says `RUNNING` | Observe `cancellationRequestedAt` and wait for process cleanup/terminal events |
| Managed Codex home cannot initialize | Record the real gate as blocked and use a supported writable environment without changing managed restrictions |
| Local `demo` missing from run history | Expected: it remains an ephemeral contract demonstration |

## Native harness development

The `execvori-runtime-native` module owns direct model HTTP, typed tool messages and the sequential
execution loop. Domain/SPI/control remain JDK-only. [Native configuration and boundaries](native-harness.md)
and [M4 evidence](verification/m4.md) distinguish local model fixtures from real-model acceptance.
The fixture script performs real file/command work using synthetic inputs and never needs an account.


## Native checkpoint workflow and idempotent submissions

M5 adds `GET /api/v1/runs/{id}/checkpoint`, `POST /api/v1/runs/{id}/pause` and
`POST /api/v1/runs/{id}/resume`. Resume requires JSON `{"confirmWorkspaceReviewed":true}` after
explicit stopped-workspace reconciliation. It creates one linked attempt from a safe stored image,
retains budgets/results and refuses uncertain in-flight operations. It does not reopen a terminal
run or resume Codex/Claude/OpenCode internal threads. CLI commands are `runs checkpoint ID`,
`runs pause ID`, and `runs resume ID --confirm-workspace-reviewed`.

Start, retry and resume accept `Idempotency-Key`; their CLI equivalents accept
`--idempotency-key KEY`. Matching key/input returns the original attempt, conflicting input is 409,
and records survive restart. Native context compaction is controlled by
`execvori.native-api.max-context-bytes` (default 262144, no greater than `max-request-bytes`).
Read [context-recovery.md](context-recovery.md) before changing journal order or restore semantics.
The packaged M5 smoke and expanded browser recovery test are account-free; their actual model
responses are synthetic while files, commands, storage and process interruption are real.

## M6 extension development

The native module implements opt-in bounded AGENTS.md discovery, exact-pinned local Skills and
MCP 2025-11-25 stdio tools. Configuration remains operator-owned; see [extensions.md](extensions.md)
for properties, schema/source limits and complete trust boundaries. Inspect the authorized local
configuration with `projects context PROJECT_ID [--runtime native-api]`; this never starts MCP or
contacts a model and does not require model credentials.

`python3 scripts/m6-smoke.py` exercises actual synthetic stdio processes, paginated allowlisted
catalog discovery, startup/call denial, real file effects, partial-batch pause/continuation, source
and catalog changes, cancellation and forced JVM loss. It uses a deterministic numeric-loopback
model and deliberately owns/reaps its orphan fixture after killing its child JVM. The existing
Java tests additionally cover malformed protocols, strict schema/Unicode validation, bounded
blocked-pipe cleanup, source link/size constraints and loaded-skill retention across compaction.
The new browser context flow uses actual files and verifies metadata inspection has no process
side effect. Raw output stays under ignored build/test directories.

M6 originally introduced `execvori-native-v2`, profile `0.6.0`, without a database migration.
The current runtime retains M15 checkpoint v3 and native profile `0.7.0`; M17 application/package versions are
`0.17.0-SNAPSHOT`/`0.17.0` with schema 12. Earlier v1/v2 checkpoints remain historical and cannot be
continued by the new profile. See [Harness enhancement](harness-enhancement.md). Windows/macOS continue to
run generic control/storage and the standalone stdio protocol tests; the native execution/source
profile explicitly refuses unsupported Java 21 secure-directory filesystems. Exact accepted
platform evidence is recorded in [verification/m6.md](verification/m6.md).


## M7 local workflow development

Read [multi-agent workflows](multi-agent.md) before extending graph scheduling or result integration.
The controller is `WorkflowController`; domain graph snapshots and V005 storage preserve immutable
run bindings, dependencies, idempotent submissions and append-only evidence. Queue filtering and
transactional claiming both enforce graph capacity/dependencies. The same execution gate protects
submission, grants and actual Git evidence capture.

Run `python3 scripts/m7-smoke.py` after packaging, plus the workflow browser flow through `npm test`
in `apps/web`. Existing M1–M6 lifecycle tests and packaged gates remain required because graph runs
reuse the dispatcher, cancellation and workspace guard paths. Actual observed scope belongs in
[verification/m7.md](verification/m7.md), including explicit unsupported native-profile results.

## M8 remote Worker development

The standard server JAR supports either the controller or `worker --config /absolute/worker.json`.
Worker mode starts no Spring Web server. Default controller management remains local; set
`execvori.remote.enabled=true` only with the reviewed separate TLS configuration described in
[remote-workers.md](remote-workers.md). The bundled JDK includes `jdk.httpserver` for that listener.

Run `python3 scripts/m8-smoke.py` after packaging. It uses real independent processes, TLS and
private temporary credentials, with separate explicit protocol fixtures. Linux additionally runs
the existing native loopback model/file/command profile on the Worker host. Browser acceptance
enrolls and executes the actual Worker. No account-dependent provider gate is implied.

The CLI adds `workers gateway/list/show/enroll/revoke/binding/bind/leases/lease/reconcile`. Worker
host recovery uses `worker inspect` and `worker reconcile --lease UUID --confirm-stopped`; perform
the controller's separate reconciliation only after the remote host has been inspected. No recovery
command automatically kills an unknown process or replays an accepted task.

## M9 human supervision development

Read [remote access](remote-access.md) and [ADR 0008](adr/0008-authenticated-remote-supervision.md)
before extending human permissions. `RemoteAccessService` owns the shared authorization/action
gate; V007 stores hashed one-use invitations, hashed device sessions, explicit project grants and
fixed-content audit records. Local invitation/device administration uses `RemoteAccessController`.
`RemoteAccessGateway` serves the responsive console and a separate HTTPS allowlist; it does not
forward requests into the loopback controller. Local browser capabilities, human device sessions
and Worker credentials remain separate authority types.

VIEWER can inspect granted projects, sessions, tasks, approvals, events and retained text artifacts.
OPERATOR also decides existing approvals and requests cancellation of independent tasks. Remote
task creation, retry/resume, workspace grants, Worker administration and uncertainty reconciliation
are unavailable. Remote cancellation of individual M7 graph nodes is refused; use local whole-graph controls.
Every resource ID is resolved back to its project, including approval and artifact reads. Device
revocation is serialized against remote actions, and each SSE page rechecks current authority.

Human JSON bodies are bounded to 16 KiB; responses and complete SSE frames are bounded to 4 MiB
of encoded bytes while serializing. An exchange has an absolute ten-second deadline. Live SSE
uses five-second epochs with durable `after`/`Last-Event-ID` replay, at most eight concurrent
streams globally and two per device. These transport bounds do not limit total retained tasks.
Mutations are never automatically retried after an ambiguous response. Read current run/approval
state to determine the observed outcome, and preserve REQUESTED/UNCONFIRMED audit evidence.

Run `python3 scripts/m9-smoke.py` against the packaged JAR and the remote-access browser flow
through the ordinary `apps/web` suite. Focused Java tests cover actual trusted TLS, exact origin,
CSRF, one-use pairing, scoped permissions, expiry/revocation, bounded streams, encoded output and
stalled request closure. Keep disposable certificates and test credentials out of Git. Browser,
packaged, native desktop and real-provider results remain separate evidence categories in
[verification/m9.md](verification/m9.md); the mobile feature is responsive Web, not a native app.


## M10 engineering development

Configure `execvori.engineering.*` on the local host; the default is disabled. The
[engineering guide](engineering-automation.md) gives fixed pipeline/Git/HTTP profile examples and
the `/api/v1/engineering` API and CLI. Engineering profiles are immutable inputs to each execution,
not commands accepted from HTTP bodies or model instructions.

Run `python3 scripts/m10-smoke.py` against the packaged JARs and the engineering browser flow
after rebuilding the frontend. The portable fixture executes real child processes, exact-index Git
commit, exact-SHA push to a disposable bare remote, and single requests to local HTTP peers. It
checks lost responses, forced JVM loss, retained pending operations, explicit reconciliation and
M9 authority refusal through real HTTPS. It does not contact live CI/deployment accounts.

Keep `DURABLE_OPERATIONS` distinct from `RESUME`: engineering has durable intents without
continuation/replay support. Creation atomically binds the plan, dedicated session and run.
Successful automatic work still needs human review; milestone acceptance and integration dispatch
are separate actions. A newer source review makes a formerly accepted milestone require review
without deleting its historical acceptance.

## M11 productization development

Read [product quality and data protection](product-quality.md) and
[ADR 0010](adr/0010-product-quality-and-data-protection.md) before extending upgrades or recovery.
Product information is available through local `system info`, `GET /api/v1/system/info` and the
console's on-demand About dialog. The diagnostic summary uses a field allowlist; it must not
grow into a dump of paths, environment variables, credentials, prompts or logs. M9 supervision
does not expose this endpoint or local maintenance.

Validate old-schema identity and migration history before a writable connection or journal-mode
change. A required schema migration first publishes a verified pre-upgrade snapshot; migration
and history updates remain transactional. M11 keeps schema 8, so compatible M10 data does not
need a fabricated migration. Backup/recovery containers must remain unusable for normal startup;
old queues, grants and revocation history cannot become current execution authority through restore.

`python3 scripts/m11-smoke.py` exercises the actual packaged service and CLI, product identity,
database ownership, consistent backup/restore, schema-upgrade protection and adapter task evaluation.
The native counterpart uses the bundled JVM and CLI for its data gate:

```bash
python3 scripts/m11-smoke.py --resources apps/desktop/src-tauri/resources --skip-evaluations
```

The default core gate runs the task evaluator; do not count the bundled invocation as a second
adapter evaluation.

Use `python3 scripts/m11-evaluate.py --list` to inspect the task catalog without starting a provider.
Its fixture mode checks actual protocol peers and an independent task verifier; `contractPassed`
and `taskSucceeded` are separate outcomes. Unsupported scenarios are recorded as not run.
Live-provider mode remains explicitly opted in and subject to the existing account, policy and
destination prerequisites. See the [evaluation guide](../scripts/evaluations/README.md).

After rebuilding and packaging the frontend, the ordinary browser suite includes system-language
selection, explicit preferences and cross-tab appearance, blocked storage, localized dates/labels,
four themes and the local About dialog's keyboard, metadata-copy and retry behavior. Native package
integrity checks, bundled data checks, rendered browser checks and live-provider tasks are separate
gates. Record their actual source, commands, platform results and artifacts in
[M11 verification](verification/m11.md); pending workflows are not passes.


## M16 collaboration development

Read [Agent collaboration](agent-collaboration.md) before changing decomposition, assignment,
replacement history or integration. `WorkflowController` exposes plan preview/submit and node
replacement; `WorkflowIntegrationController` exposes the separate preview/apply/reconcile path.
V012 stores immutable plan provenance, append-only node attempts and integration intents. Common
admission and claiming retain team policy, historical workflow ownership and target reservations.
The model proposes task text and dependencies; the operator-selected pool supplies authority.

Run `python3 scripts/m16-smoke.py` after the normal frontend/Maven package build. The native gate
also runs it with `--resources apps/desktop/src-tauri/resources`. This portable fixture uses the
real Codex protocol adapter, stub execution, SQLite, current-version restart and actual Git
worktrees. It labels its controlled planner output and fixture-authored edits explicitly. The
browser collaboration cases separately exercise a loopback native model with actual approved
file writes, review/application, loss of accepted responses and stale-input refusal.

The development stage does not require old checkpoint adapters or additional historical-version
compatibility. Preserve current-version receipts and recovery. Only actually executed Runner
checks establish the automated gate; none establish live-provider or user-machine acceptance.
