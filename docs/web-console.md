# Local Web control console (M3 candidate)

This slice adds an optional Vue 3 / TypeScript interface to the existing M2 candidate. It does not
close the M2 real-provider gate or the remaining M3 provider, worktree and desktop gates.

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
  execution grant. Choose its session and the runtime that is actually available.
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
- Artifact inspection renders stored text without HTML interpretation, with provenance, byte
  count, truncation and SHA-256 metadata. It does not assert independent code verification.
- Interrupted workspace guards are visible; reconciliation remains a CLI operation requiring
  an actual stopped-process check. The browser never automatically clears a guard.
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
See the [threat model](security/threat-model.md). The initial mark is temporary, not official
EX brand artwork. More languages, desktop packaging, mobile and other runtimes remain future work.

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

## M3: installation discovery and worktree inventory

The runtime status panel distinguishes installed command candidates from executable adapters.
Claude Code (claude) and OpenCode (opencode) are discovered via the server process PATH without
executing them or accessing their configuration or credentials. Their status is unavailable for
execution until the provider protocol and isolation gates pass. A PATH hit is not a verified
version, login, executable health or account capability.

After explicitly granting a registered existing Git worktree root, click Inspect in Git worktrees.
The server runs a bounded read-only Git inventory and returns the registered worktrees, HEAD,
branch, detached/locked/prunable flags and the current worktree. The API is
GET /api/v1/projects/{id}/worktrees. Results describe repository metadata only; other paths are
not new grants. No worktree is created, deleted, switched, unlocked or pruned by this operation.
A revoked grant, nested non-root directory or invalid repository is rejected.
