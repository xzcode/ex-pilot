# Development guide

## Build and artifacts

Use JDK 21, including `javac`. Set `JAVA_HOME` to the JDK when multiple Java versions are installed. The checked-in wrapper selects Maven 3.9.11 and checks the distribution against the SHA-256 value in `.mvn/wrapper/maven-wrapper.properties`.

```bash
java -version
javac -version
./mvnw --version
./mvnw -B -ntp clean verify
```

On Windows use `mvnw.cmd`. First use downloads Maven, plugins and dependencies. Import the root `pom.xml` in an IDE and select JDK 21. The seven-module reactor produces these entry points:

| Artifact | Use |
| --- | --- |
| `execvori-server/target/execvori-server-0.2.0-SNAPSHOT.jar` | Persistent local HTTP/SSE service |
| `execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar` | Diagnostics, standalone demo and HTTP control commands |

Build from the repository root. For targeted development use `-pl <module> -am`; full reactor verification remains the acceptance command. Do not commit private Maven settings or package credentials.

## Server and database configuration

```bash
java -jar execvori-server/target/execvori-server-0.2.0-SNAPSHOT.jar
```

| Setting | Default | Meaning |
| --- | --- | --- |
| `server.address` | `127.0.0.1` | Must remain a loopback address |
| `server.port` | `7820` | HTTP and health listener |
| `execvori.database.path` | `${user.home}/.execvori/execvori.db` | SQLite database on a local filesystem |
| `execvori.execution.max-concurrency` | `4` | Maximum simultaneously executing runs |
| `spring.codec.max-in-memory-size` | `64KB` | Request-body buffer limit |

Override properties using command-line arguments, for example:

```bash
java -jar execvori-server/target/execvori-server-0.2.0-SNAPSHOT.jar \
  --execvori.database.path=/absolute/local/path/execvori.db \
  --execvori.execution.max-concurrency=2 \
  --server.port=7830
```

A second server cannot own the same database; stop the original process or select another database. Use local disk rather than NFS/SMB. The store uses WAL and versioned migrations. Prompts and workspace paths are stored in plaintext; do not use prompt records as a secret store.

Stop the server with Ctrl+C. Preserve its database and SQLite sidecar files after a crash. Do not delete a `-wal` file to clear a lock: it can contain committed transactions. SQLite explains the local-filesystem requirement and WAL lifecycle in its [official documentation](https://www.sqlite.org/wal.html).

Non-loopback bind addresses are rejected. An explicit `management.server.port` is also rejected, including when it equals the main port. The service has no remote or multi-user authentication and should not be exposed through a proxy or tunnel.

## CLI modes

The CLI has two modes. `help`, `version`, `runtimes`, `doctor` and `demo` work locally. Project/session/run/approval commands connect to the persistent server. The local demo does not create persisted records, and `doctor` does not check provider access or certify host security.

For another port, place `--server http://127.0.0.1:7830` **before** the command. CLI server URLs must be local loopback HTTP URLs. Persistent commands print JSON responses; `runs watch` prints the SSE stream.

| Command | Purpose |
| --- | --- |
| `help`, `--help`, `-h` | Usage |
| `version`, `--version`, `-V` | Build version and milestone |
| `runtimes` | Local stub descriptor/capabilities |
| `doctor` | Local Java/runtime information and mode explanation |
| `demo [--prompt TEXT]` | Standalone in-memory stub demo |
| `projects list [--limit N] [--offset N]` | List stored projects |
| `projects create --name NAME --workspace PATH` | Register a project |
| `sessions list --project ID [--limit N] [--offset N]` | List a project's sessions |
| `sessions create --project ID [--runtime stub]` | Create a session |
| `runs list [--session ID] [--limit N] [--offset N]` | List runs |
| `runs start --session ID --prompt TEXT [--scenario normal\|approval\|wait]` | Queue a fixture run |
| `runs show ID` | Inspect one stored run |
| `runs cancel ID` | Request cancellation |
| `runs retry ID` | Create a linked new attempt |
| `runs events ID [--after N] [--limit N]` | Read durable events |
| `runs watch ID [--after N]` | Follow retained and future events over SSE |
| `approvals list --run ID` | Read approval records |
| `approvals approve ID`, `approvals deny ID` | Resolve a pending approval |

Exit code `0` means command success, `2` means invalid usage/input, and `1` means an execution, HTTP or transport failure. Starting a run successfully means it was accepted, not that its asynchronous execution has succeeded. Inspect the returned state or watch the run to learn its outcome.

## HTTP API

The base URL is `http://127.0.0.1:7820`. Identifiers are UUID strings. Creation bodies use JSON; strings are validated rather than coercing numbers or booleans. M1 creation and mutation endpoints currently return `200` with a representation.

| Method and path | Body/query and result |
| --- | --- |
| `GET /actuator/health` | Basic application health |
| `GET /api/v1/system` | M1 / SQLITE / external-runtime availability report |
| `GET /api/v1/runtimes` | Available runtime descriptors |
| `GET /api/v1/projects` | Optional `limit`, `offset`; project array |
| `POST /api/v1/projects` | `{ "name": "Example", "workspace": "/absolute/path" }` |
| `GET /api/v1/projects/{id}` | One project |
| `GET /api/v1/sessions` | Required `projectId`, optional `limit`, `offset` |
| `POST /api/v1/sessions` | `{ "projectId": "UUID", "runtimeId": "stub" }` |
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
| `POST /api/v1/demo/run` | Legacy non-persistent `{ "prompt": "text" }` demo |

Project/session/run list pages default to `limit=100`, `offset=0`. Event pages default to `limit=100`, `after=0`. Limits range from `1` to `1000`; offsets/cursors must be nonnegative. Page sizes do not cap the total number of stored records.

`ManagedRun` contains `run` (IDs, state, timestamps), `prompt`, `scenario` and nullable `previousRunId`. Approval status is `PENDING`, `APPROVED`, `DENIED` or `EXPIRED`, with creation/resolution timestamps. Repeating the same approval decision is idempotent; changing it or deciding an expired request conflicts. `runtimeId` defaults to `stub`; `scenario` defaults to `normal`.

### Fixture scenarios and approval

`normal` runs the deterministic stub. `approval` records a control-plane gate, waits for a decision and then continues or rejects the run. `wait` stays active until canceled. These scenarios do not execute user-requested work or grant tool permissions. The control-plane approval fixture does not imply an external provider approval integration.

Only one attempt per session executes at a time. An approval-waiting or `wait` fixture can hold that session's following runs in the queue; resolve/cancel it or use another session for independent work.

Example run submission for a POSIX shell:

```bash
curl -H 'Content-Type: application/json' \
  -d '{"sessionId":"REPLACE_WITH_SESSION_UUID","prompt":"Check the flow","scenario":"approval"}' \
  http://127.0.0.1:7820/api/v1/runs
```

PowerShell can use `Invoke-RestMethod` with the same URI, `-Method Post`, `-ContentType application/json` and JSON `-Body`. Browser-origin mutations are rejected; a browser UI is not yet a supported client.

### Event pagination and reconnect

Event pages contain `events`, `terminal` and `lastSequence`. `lastSequence` is the committed log tail, which may be later than the last event returned in a bounded page. Advance a page cursor to the last **processed event's** sequence; do not jump over unread pages.

SSE frames use the event sequence as `id`, the event type as `event`, and the full JSON envelope as `data`. To reconnect after sequence 5:

```bash
curl -N -H 'Last-Event-ID: 5' \
  http://127.0.0.1:7820/api/v1/runs/RUN_ID/events/stream
```

When both `after` and `Last-Event-ID` are supplied, the larger nonnegative cursor wins. The stream closes after it delivers all committed events for a terminal run. `PAUSED` is not terminal, so watching a recovered paused run can remain open. Stop the CLI watcher with Ctrl+C when appropriate.

### Restart behavior

Queued runs can be scheduled after restart. Previously `RUNNING`, `WAITING_APPROVAL` or `RECOVERING` runs become `PAUSED`, with recovery events; their pending approvals expire. Completed run states and historical event IDs remain intact. No interrupted execution is automatically replayed.

Use `runs retry ID` to create a new linked attempt. It does not resume the provider's internal execution state. The original record remains available and a paused original can be canceled independently.

### Errors and bounds

Prompts are limited to 16,384 UTF-16 code units; the default body buffer is 64 KiB. Project names are limited to 256 code units and workspace strings to 4,096. Request controls do not impose a lifetime task-count cap.

| Status | Typical cause |
| --- | --- |
| `400` | Invalid JSON, fields, scenario, UUID, cursor or page size |
| `403` | An unsafe request includes an `Origin` header |
| `404` | Resource or route does not exist |
| `409` | Action conflicts with state, such as changing a resolved approval decision |
| `413` | Request body exceeds the configured buffer limit |
| `415` | A JSON endpoint receives the wrong media type |
| `500` | Storage operation cannot complete; response omits database internals |

Handled application errors use `code` and `message`. Framework routing errors may have a different envelope. Error responses do not include stack traces or request bodies.

## Verification

After building, run:

```bash
python3 scripts/m1-smoke.py
```

The script uses temporary workspace/database directories, an ephemeral loopback port and packaged JARs. It covers persistent creation and CLI reads, SSE cursor replay, approval, cancellation, force-kill/restart recovery, event preservation, approval expiry and explicit retry. Processes and temporary data are cleaned up; logs and a result summary are written under ignored `target/m1-smoke/`.

CI runs the configured tests and smoke scripts. A committed workflow is not a passing run; observed results belong in [M1 verification](verification/m1.md). Historical M0 evidence remains in [M0 verification](verification/m0.md). See [handoff](handoff.md) for the next implementation slice.

## Troubleshooting

| Symptom | Action |
| --- | --- |
| Compiler unavailable | Install/select a full JDK, not just a JRE |
| Dependency download fails | Check Maven Central connectivity and local proxy/mirror settings |
| Port already in use | Stop the other process or select another loopback port |
| Database already owned | Stop the owning server or use a different database; do not delete active lock/SQLite files |
| Run is paused after restart | Inspect its history and explicitly retry or cancel |
| Stream stays open for paused run | Expected: paused is nonterminal; decide whether to retry/cancel or stop watching |
| Successful fixture made no code changes | Expected: M1 still has no model or workspace tools |
| Local `demo` missing from run history | Expected: it remains an ephemeral contract demonstration |
