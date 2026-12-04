# Local and remote Web consoles

The Vue 3 / TypeScript console controls the durable local execution service from a browser or
the Tauri desktop shell. M9 also serves a responsive supervision console from a separately
configured HTTPS origin for individually paired devices. That view has its own project/role
authorization and provides no local administration controls. See [remote access](remote-access.md)
for its configuration and trust boundary. Runtime implementation, desktop packages and live-provider acceptance
are tracked separately in the [M3 verification record](verification/m3.md). The new native API
workflow is documented in [M4 verification](verification/m4.md); checkpoint recovery and idempotent
submission are covered by [M5 verification](verification/m5.md).

## Build and launch

Use Node.js 24 (at least 22.12) and JDK 21. From the repository root:

    cd apps/web
    npm ci --ignore-scripts --no-audit --no-fund
    npm run build
    cd ../..
    ./mvnw -B -ntp clean verify
    java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar

On Windows use mvnw.cmd. Open http://127.0.0.1:7820/ directly in a modern browser. Use the
actual loopback port if overridden. Maven copies the locally built apps/web/dist into the
server JAR's static resources, including bundled dependency attributions. A Java-only build
can omit the frontend and continue to use the API/CLI; both browser consoles require the frontend
resources to be packaged. Do not commit the generated dist. The root view reads
`/api/v1/access/session` from its own origin to select the local or remote console. It does not
probe other hosts or send a device credential to the loopback API.

## Local workflow

- Register a project with a name and absolute local path. Registration is metadata, not an
  execution grant. Choose an available runtime when creating a session. The status panel shows
  supported capabilities as well as the reason a configured runtime is unavailable.
- Create a run from the prompt; the stub explicitly offers normal, approval and wait fixtures.
  For optional Codex, enable it separately using its own supported login, verify runtime status,
  and explicitly type the exact workspace path to grant execution. The Codex integration is
  still a candidate and uses a fresh provider thread per run.
- The selected run shows ordered SSE events and reconnects using event sequence IDs. Browser
  history keeps up to 500 recent events in memory; earlier pages remain available. Very large
  text/output previews are visibly truncated without modifying stored events. The raw API/CLI
  remains available for complete retained evidence. Terminal history is replayed on reopening.
- Review pending approvals individually. Approving a displayed request requires confirmation.
  Cancel requests and retries are explicit and retain the backend's lifecycle semantics.
- For `native-api`, runtime status discloses the operator-configured endpoint/model. Prompts and
  selected tool results are sent there. Native writes show complete before/after content; named
  commands show exact argv, workspace, executable hash and host authority for each approval.
  `MODEL_USAGE` events retain per-turn/cumulative accounting through reconnect and reload.
  [Native configuration](native-harness.md) remains operator-owned; the browser never accepts keys,
  endpoint overrides or model-supplied executable arguments.
- Artifact inspection renders stored text without HTML interpretation, with provenance, byte
  count, truncation and SHA-256 metadata. It does not assert independent code verification.
- Native runs show their committed checkpoint, unresolved operation and recovery eligibility.
  **Pause at checkpoint** stops after the current complete operation; approval decisions are still
  required. Explicit reconciliation is available in the UI after confirming that the previous
  process and its tools have stopped. After reviewing the current workspace, **Resume from checkpoint**
  creates a linked continuation with retained results/budgets. Unknown outcomes block continuation.
  The browser never automatically clears a guard or resumes work.
- New runs, fresh retries and continuations carry idempotency keys. A lost/ambiguous response retains
  the exact request/key in tab session storage; after reload **Check submission** resends it only on
  explicit action. The same key cannot create another attempt. Other task-creating controls remain
  disabled while the result is uncertain. See [context-recovery.md](context-recovery.md).
- Projects, sessions and runs are paginated; there is no new lifetime record limit. Refresh
  the lists to see changes made by another local client. The selected active run is refreshed
  periodically. Language (English, Simplified Chinese or system) and theme (system, black,
  gray, soft white, white) are stored locally; no provider credential is stored by the UI.

## Local browser boundary

The management listener must remain loopback-only. The filter checks the actual listener and the literal
local Host/port, rejects foreign origins and cross-site fetch metadata, and serves the console
with a self-only content security policy, no framing and no CORS grant. Browser mutation
requests require a matching Origin, same-origin Sec-Fetch-Site, the X-Execvori-Browser marker
and X-Execvori-Token. A page obtains the per-process random token from GET
/api/v1/browser/session with the browser marker and same-origin fetch metadata; the token is
held in page memory, never localStorage or URLs. Old tokens fail after restart, and a failed
mutation is not silently retried. Browser security headers do not authenticate local native
programs, whose origin-less CLI calls remain supported.

Use a browser that supports Fetch Metadata and EventSource. Do not expose local management through
a reverse proxy, tunnel or remote bind. Local malicious programs remain outside this boundary.
See the [threat model](security/threat-model.md). The console uses the pinned EX Brand V1.0 icon. The [desktop shell](desktop.md) reuses these
local views and the same origin checks. Remote mobile supervision uses the separate M9 HTTPS
console below; it does not change the desktop listener or provide a native Android/iOS application.

## M9 remote Web and mobile supervision

Configure the dedicated HTTPS origin and browser-trusted certificate using the
[remote access guide](remote-access.md#configure-https-on-the-controller). The local **Remote access**
panel shows that listener's status and origin, and manages pairing invitations, devices and audit
history. Select an existing project or projects and a VIEWER/OPERATOR role before creating a code.
The pairing-code and device-session lifetimes are displayed before issuance. The code appears once,
stays in page memory and is cleared on closure or expiry; invitation lists never reveal it again.
Copy the console address and code separately to the intended device. No URL carries a code or session.

The remote **Connect this device** view consumes the code and displays the device's role and absolute
session expiry. Pairing sets a Secure, HttpOnly, SameSite=Strict host cookie; JavaScript retains only
the separate CSRF value in memory. The server stores hashed credentials and checks expiry/revocation
on every protected operation. Device role and exact project scope are fixed at pairing: revoke and
pair again to change them. Project grants also cover later tasks in those projects, so they should
only be issued to devices intended to read their prompts, events and retained artifacts.

| Remote view or action | Permission |
| --- | --- |
| Project, session and task navigation; original prompt and current state | VIEWER or OPERATOR, within explicit project scope |
| Approval descriptions, ordered event history and retained text artifacts | VIEWER or OPERATOR, within explicit project scope |
| Approve/deny a pending operation; request cancellation of an independent task | OPERATOR only |
| Start/retry/resume, workspace grants, Worker/device administration, recovery reconciliation | Available through local controls only |
| Cancel an M7 graph node independently | Refused remotely; use the local whole-graph controls |

On narrow mobile viewports, project/session/task navigation and task details stack vertically.
The console provides the existing English/Chinese/system language choices and system, black,
gray, soft-white and white themes. Preferences are stored for that browser origin; credentials,
CSRF values and task content are not stored in localStorage/sessionStorage. Artifact previews render
text, including text that resembles HTML, without executing it. Mobile support is responsive Web;
there is no background push service, offline task cache or native mobile package in this milestone.

Live history follows durable event sequence IDs. The HTTPS gateway ends each connection after a
five-second epoch; EventSource reconnects with `Last-Event-ID` without restarting work or discarding
earlier evidence. Earlier pages remain inspectable. Terminal history sends `stream-complete` once
caught up, while lost authentication sends `access-ended`; both close the appropriate stream.
The gateway permits at most eight streams globally and two per device, preserving capacity for
ordinary reads and approval/cancellation requests. Requests use a ten-second absolute exchange
deadline, 16 KiB JSON bodies and 4 MiB encoded-response/full-frame bounds.

The UI rechecks sessions while visible and when returning to the page, closes streams while hidden,
and clears protected selections, events, artifacts and in-memory CSRF on expiry, revocation or
sign-out. Requests from a prior view or identity cannot restore cleared state. A network interruption
disables operation controls until authority is checked again; already delivered data cannot be
recalled, and browser background scheduling can delay observing revocation.

Approvals and cancellations are explicit, with no automatic mutation retries. After an unconfirmed
response, refresh the task before deciding what to do next. Signing out clears the UI immediately
and revokes the server-side session; if the acknowledgement is lost, the local device panel provides
explicit revocation. Invalid/expired/revoked sessions return the device to pairing. Unexpired,
unrevoked sessions can survive a controller restart at the same origin. The complete lost-response,
revocation and audit semantics remain in [remote-access.md](remote-access.md).

## Browser acceptance

After packaging the server:

    cd apps/web
    npx playwright install chromium
    npm test

On Linux, install required browser system dependencies if necessary. The suite starts its own
packaged controllers on selected unused loopback ports, uses disposable databases/workspaces,
and shuts those processes down afterward. Existing local flows exercise actual browser rendering,
creation, approvals, history replay, cancellation, themes and language behavior; later fixtures
also cover native harness operations, context/recovery, extensions, workflows and M8 Workers.

The M9 remote-access flow uses a separate real HTTPS listener and isolated browser contexts to
exercise local invitation issuance, device pairing, scoped task views, permissions, event/artifact
display, session handling and narrow-screen layout. Its temporary TLS identity and browser trust
settings belong only to the disposable fixture. The script is a gate to run, not a claim that every
environment or device has passed. Record actual packaged/browser outcomes and retained limitations
in [M9 verification](verification/m9.md). Historical browser evidence remains in
[M3 Web verification](verification/m3-web.md) and the later milestone records. These model fixtures
do not establish real-provider quality or cross-host WAN acceptance.

## Local provider sessions and managed worktrees

The runtime status panel reports the real configured adapters. All external execution is disabled
by default. Enabling Claude Code or OpenCode opts into supported CLI probes; executable/version
availability alone does not establish model access. Only available runtimes appear in new-session
selection. See [provider configuration and isolation](external-runtimes.md).

After authorizing a Git project, **Inspect** reads existing worktree metadata and a paginated list
of managed worktrees. **New worktree** accepts a project name, new absolute directory under an
existing canonical parent, unused branch, starting commit/ref and available runtime. It creates
a separate checkout, project and initial session, then opens that session. The new directory has
no execution grant until its exact path is explicitly authorized.

Return to the source project to inspect or remove its managed worktrees. Removal requires the
exact recorded path and refuses dirty, untracked, ignored, locked-by-others or occupied checkouts.
The branch and persisted history are retained. A removed checkout can still open its session to
read history; new attempts and new grants for it are refused.

## Local administration of remote Workers

The local console's **Workers** entry shows the separately configured listener, its certificate fingerprint,
enrollment, Worker identity/catalogue, heartbeat, revocation and lease history. Enrollment tokens
are shown once and kept only in page memory until closing or expiry. Follow
[remote Workers](remote-workers.md) to configure and start the standalone Worker.

A project's remote binding selects one enrolled Worker's advertised workspace alias and runtime.
The local authorized project directory remains a controller scope anchor; its path and contents
are not automatically sent to or synchronized with that remote directory. The existing run view
continues to display approvals, streamed events and retained artifacts. Local multi-agent graph
creation excludes the remote runtime.

If a lease becomes uncertain, inspect and reconcile the Worker host first using the standalone
Worker commands. The Web reconciliation action clears the controller guard only after explicit
stopped-work confirmation; it cannot inspect or stop remote processes. Revoke prevents further
authorized protocol work and does not itself prove that remote host actions have stopped.

Interrupted operations show **Recovery required**. Confirm the recorded path and verify that the
prior Git operation and its children have stopped before using **Check interrupted worktree**.
The server checks ownership and repository state and never resets user files or recreates an
execution grant automatically. API routes and detailed conflict cases are documented in the
[managed worktree guide](managed-worktrees.md). Existing unmanaged inventory paths are never
adopted or removed automatically.

## Local M6 source inspection and MCP approvals

After granting the selected project's exact workspace, choose **Inspect context** to read the
configured native sources. The bilingual panel shows instruction paths and scopes, selected skill
versions/digests, configured MCP tool/environment-name allowlists and precedence. It returns
metadata only and never starts a program or model. Source bodies, argv and environment values
are absent. Preview also works when native model execution is disabled or no key is available,
provided the secure-directory source profile is supported. Switching project or revoking the
grant clears the displayed snapshot; choosing **Inspect context** again reads a new digest explicitly.

Configured MCP execution uses the existing durable approval panel. A server start shows exact
argv, workspace, executable digest, environment names and host authority. Each later call shows
its precise arguments and tool-definition digest and requires a separate decision. A read-only
hint does not suppress the gate. The run's artifacts include source and frozen catalog provenance.
Recovery can refuse changed local sources before creating a child, or fail a newly created child
when its freshly approved MCP discovery differs. See [extensions.md](extensions.md) and
[M6 verification](verification/m6.md) for observed coverage and limitations.


## M10 local engineering controls

The project **Engineering** panel selects fixed host profiles and displays ordered step approvals,
actual output, immutable source/evidence digests, review history and milestone acceptance. A
successful pipeline remains **Review required** until the user reviews its exact evidence. New
Git/CI/deployment actions select a reviewed pipeline and require independent approval. They do not
launch when a milestone is accepted. Receipt messages distinguish request acceptance from remote
job/deployment completion.

Execution and milestone submissions retain the exact body and idempotency key before sending.
Unknown review/acceptance decisions first inspect stored revisions and history; explicit repeat
uses the same compare-and-set decision. The recovery form records both stopped processes and
external target inspection. Generic session/run composition does not offer the engineering runtime,
and a retained engineering session links back to its dedicated controls.

English/Chinese and existing themes apply to this panel. The engineering browser fixture drives
the real packaged service and actual child commands, including lost-response submission recovery,
manual review, milestone acceptance and a separately approved HTTP CI receipt. M9 remote human
roles retain read scope but cannot approve, cancel or administer engineering operations.


## M16 Agent collaboration

The project **Collaboration** view starts a planner from a written objective, previews allocation
within selected Agent sessions and requires an exact graph review. The task board shows current
states, dependency blocking, runtime names and append-only attempt history. Queued reassignment
and stopped-failure takeover use fresh reviewed worktrees. Separate integration controls show
actual Git snapshots/conflicts and bind apply to the reviewed target and source identities.

Pending execution requests are retained with their exact bodies and original keys. Navigation
and reload preserve the recovery action, while ordinary task, Harness, workflow, engineering and
collaboration starts remain blocked until the uncertain request is resolved. Displaying an earlier
successful attempt does not permit it to bypass workflow ownership. The panel supports English,
Chinese, mobile layouts and all four themes. See [Agent collaboration](agent-collaboration.md).
