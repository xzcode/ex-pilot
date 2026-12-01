# Local Web control console

The Vue 3 / TypeScript console controls the durable local execution service from a browser or
the Tauri desktop shell. Runtime implementation, desktop packages and live-provider acceptance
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
    java -jar execvori-server/target/execvori-server-0.3.0-SNAPSHOT.jar

On Windows use mvnw.cmd. Open http://127.0.0.1:7820/ directly in a modern browser. Use the
actual loopback port if overridden. Maven copies the locally built apps/web/dist into the
server JAR's static resources, including bundled dependency attributions. A Java-only build
can omit the frontend and continue to use the API/CLI. Do not commit the generated dist.

## Workflow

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

The server must remain loopback-only. The filter checks the actual listener and the literal
local Host/port, rejects foreign origins and cross-site fetch metadata, and serves the console
with a self-only content security policy, no framing and no CORS grant. Browser mutation
requests require a matching Origin, same-origin Sec-Fetch-Site, the X-Execvori-Browser marker
and X-Execvori-Token. A page obtains the per-process random token from GET
/api/v1/browser/session with the browser marker and same-origin fetch metadata; the token is
held in page memory, never localStorage or URLs. Old tokens fail after restart, and a failed
mutation is not silently retried. Browser security headers do not authenticate local native
programs, whose origin-less CLI calls remain supported.

Use a browser that supports Fetch Metadata and EventSource. Do not expose the service through
a reverse proxy, tunnel or remote bind. Local malicious programs remain outside this boundary.
See the [threat model](security/threat-model.md). The console uses the pinned EX Brand V1.0 icon. The [desktop shell](desktop.md) reuses these
views and the same origin checks. Mobile controls and wider localization remain future work.

## Browser acceptance

After packaging the server:

    cd apps/web
    npx playwright install chromium
    npm test

On Linux, install required browser system dependencies if necessary. The test starts its own
packaged loopback server on an ephemeral port, uses a disposable SQLite database/workspace,
and shuts down that process afterward. It exercises real browser rendering, creation, approval,
reopening, SSE replay, cancellation, persisted theme and language switching using the stub.
No real model is invoked. See [verification](verification/m3-web.md) for actual observed outcomes.

## Provider sessions and managed worktrees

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

## Remote Worker supervision

The **Workers** entry shows the separately configured listener, its certificate fingerprint,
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

## M6 source inspection and MCP approvals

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
