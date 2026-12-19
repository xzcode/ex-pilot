# Remote Web and mobile task clients

The separate HTTPS console serves trusted, individually paired human devices. Its default M9
profile supervises existing tasks in explicitly granted projects, including M8 Worker tasks.
The 2026-12-19 client extension adds optional task creation in existing sessions and reviewed
conversation follow-up, enabled explicitly on an OPERATOR invitation. The local console remains
the place to configure execution, grant workspaces, manage Workers and reconcile uncertainty.

The shared responsive Web task interface also runs inside the independent Kotlin Android and
SwiftUI iOS applications, which provide native connection management and lifecycle handling.
See the [mobile guide](mobile-client.md) and [Web/mobile experience](dual-client-experience.md).
There is no hosted relay, VPN, background push service or offline task cache. Historical
[M9 verification](verification/m9.md) and [current client verification](verification/dual-client-experience.md)
retain their separate sources and observed acceptance coverage.

## Three separate access boundaries

| Surface | Default address | Authority |
| --- | --- | --- |
| Local management and desktop console | `http://127.0.0.1:7820` | Trusted local native clients; same-origin capability for local browser mutations |
| M8 execution Worker channel | Separate opt-in TLS listener, port `7830` | Enrolled Worker credential, lease and boot identity |
| Human Web/mobile console | Separate opt-in HTTPS listener, port `7840` | Paired device session, project scope, VIEWER/OPERATOR role and optional explicit task-creation capability |

Changing `server.address` to a non-loopback address is still refused. The human listener calls an
explicit allowlist of supervision operations; it does not forward arbitrary routes to management.
Human credentials cannot enroll or execute a Worker, and Worker credentials cannot sign into the
human console. See [remote Workers](remote-workers.md) for the separate execution channel.

## Configure HTTPS on the controller

The controller needs a PKCS12 identity containing its private key and certificate, a private file
containing that key store's password, and a reachable HTTPS origin. The browser must trust the
certificate and its hostname. Use a dedicated hostname controlled by the operator; do not share
it with untrusted applications. Browser cookies are scoped to a host, not isolated by TCP port.

Keep both TLS files outside execution workspaces. Restrict them to their owner; POSIX permission
checks and Windows owner-only ACL checks apply. The password is read from its file, not supplied
as a command-line secret. Certificate renewal and network reachability remain operator tasks.

For an operator-owned hostname and already prepared private TLS files:

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar \
  --execvori.access.enabled=true \
  --execvori.access.address=0.0.0.0 \
  --execvori.access.port=7840 \
  --execvori.access.origin=https://console.example.com:7840 \
  --execvori.access.key-store=/private/execvori/human-console.p12 \
  --execvori.access.key-store-password-file=/private/execvori/human-console.password
```

These are configuration examples, not a deployment performed by the project. Configure reachable
networking and any necessary firewall policy separately. The listener itself supports TLS 1.2/1.3
and has no plain-HTTP exception. Test fixtures use a temporary certificate trusted only by their
own clients; they do not disable production TLS validation.

| Property | Default / requirement |
| --- | --- |
| `execvori.access.enabled` | `false` |
| `execvori.access.address` | `127.0.0.1`; numeric IPv4/IPv6 bind address |
| `execvori.access.port` | `7840`; explicit port in `1..65535` |
| `execvori.access.origin` | Required when enabled; canonical lowercase HTTPS origin |
| `execvori.access.key-store` | Required private PKCS12 file |
| `execvori.access.key-store-password-file` | Required private password file |

The origin contains no path, query, fragment or credentials. Omit the default `:443`; include any
non-default externally used port. Requests must present that exact Host authority and any Origin
header must match it. Forwarded headers are rejected rather than used to select an origin. A
generic reverse proxy is not an authorization layer or a supported way to expose local management.

The local CLI and Web panel show the configured origin, listening state and certificate SHA-256:

```bash
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar access gateway
```

## Pair a device from the local console

Open the local console's remote access panel. Choose a device name, its role, one or more existing
projects, the pairing-code lifetime and the session lifetime. The generated code is displayed once.
Open the configured HTTPS origin on the intended device and enter that code there. The address
and code are separate: the application never puts a code or credential in a URL.

Equivalent local CLI commands:

```bash
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar access invite \
  --name "Review phone" \
  --role operator \
  --projects PROJECT_UUID,SECOND_PROJECT_UUID \
  --ttl-seconds 600 \
  --session-seconds 86400

java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar access invitations
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar access devices
```

The `--projects` list contains 1–100 distinct canonical UUIDs, with no wildcard. `--role` is
explicit: `viewer` or `operator`. Pairing lifetime is 30–3600 seconds (CLI default 600); absolute
session lifetime is 60–604800 seconds (CLI default 86400). The local Web form shows its selected
values before issuing the invitation. Neither activity nor reconnection extends session expiry.

To allow a new OPERATOR device to create tasks, select **Allow this device to start and follow up
tasks** in the local invitation form, or add `--allow-task-creation` to `access invite`. The JSON
property is `allowTaskCreation`; omitted means `false`. Team invitations expose the same option
only for an eligible OPERATOR member under the team's remote-operator policy. The capability is
frozen into the invitation and device. Schema 15 leaves every old invitation and device disabled;
an existing OPERATOR is not silently upgraded. Revoke and pair a new device to change its grant.

An invitation can be consumed once. Pairing atomically consumes it and creates an independent
device session. Invitations and device credentials are stored only as domain-separated hashes.
The browser receives its secret in a `__Host-Execvori-Session` cookie with `Secure`, `HttpOnly`,
`SameSite=Strict`, `Path=/` and an expiry bounded by the server-side session. JavaScript cannot read
that cookie. The interface keeps the separate CSRF value in memory and clears it with its session.

Invitation codes are not retained in browser storage and are cleared on panel closure or expiry.
Do not copy command output containing an unused code into shared logs or issue comments. The
application's device/invitation list and audit views never return the plaintext code again.

### What a project grant includes

A grant covers the existing and later sessions, runs, approval descriptions, task events and
retained text artifacts in that exact project. That content can include source snippets, command
output and paths emitted by the runtime. Grant access only to a device intended to see it.

New projects and new managed-worktree project IDs are not added to earlier grants automatically.
Selecting a parent project does not implicitly grant child worktrees. Scope and role are immutable
for a paired identity; revoke the old device and create a new invitation to change them.

| Operation | VIEWER | OPERATOR | OPERATOR + task creation |
| --- | --- | --- | --- |
| List granted projects and sessions | Yes | Yes | Yes |
| Inspect task state and user conversation | Yes | Yes | Yes |
| Read approvals, ordered events and text artifacts | Yes | Yes | Yes |
| Reconnect and replay retained task events | Yes | Yes | Yes |
| Approve or deny an existing task approval | No | Yes | Yes |
| Request cancellation of an independent task | No | Yes | Yes |
| Create a task in an existing, currently authorized project session | No | No | Yes, ordinary supported sessions |
| Submit a reviewed follow-up to an eligible successful conversation | No | No | Yes, same immutable runtime binding |
| Cancel an M7 workflow node separately | No | No | No; use local whole-graph controls |
| Retry/resume tasks, authorize workspaces or reconcile uncertainty | No | No | No |
| Manage Workers, grants, devices or further invitations | No | No | No |

An OPERATOR approval is meaningful execution authority. It uses the existing single-operation
approval identity and its full description. Read the proposed operation before approving it.
Approval of a task in a granted M7 worktree remains scoped to that task; graph cancellation stays
local. Canceling work whose cleanup is uncertain keeps the existing paused/guarded behavior.

## Use the remote console

Choose a project, then a session and a task. The desktop console keeps task navigation beside
the selected work. On phones, task navigation, conversation, results and activity have dedicated
views with bottom navigation and system/browser back support. Search and status filters apply
to the loaded task page, with pagination retained. Language and theme preferences are available.

The task view includes its current state, prompt, approvals, chronological retained events and
text artifacts. Artifact content is displayed as text rather than executed as HTML. A successful
task or a reported artifact does not replace independent code verification.

Live event streams use durable per-run sequence IDs. A dropped connection reconnects using the
last delivered ID, and earlier event pages remain inspectable. The HTTPS server deliberately
ends a live stream after a short epoch; reconnecting is normal and does not restart the task.
Each new page rechecks the session and project grant. Per-device/global stream limits preserve
capacity for ordinary requests.

Mutations are not automatically retried. If a response is lost or an action reports an unconfirmed
outcome, refresh the task and its approval/cancellation state before deciding what to do next.
The application never turns a lost response into success or starts another run as a recovery step.

### Start and follow up from Web or an app

A task-enabled device can submit a prompt to a preconfigured session. The server rechecks the
device's role, capability, current project scope and workspace authorization at dispatch. The
session supplies the immutable runtime binding; engineering and workflow-owned sessions retain
their dedicated local controls. A successful eligible conversation can be followed up only after
reviewing its retained context and submitting that exact context hash. This creates a new linked
attempt; it does not reopen a provider-private thread or steer a running task.

Each explicit submission has a UUID request identity, namespaced by the authenticated device in
durable storage. A lost response leaves an unconfirmed submission in page memory. **Check receipt**
performs a read-only lookup and validates the returned task/session/prompt identities. A missing
receipt is not proof that nothing ran and never causes an automatic POST. A document reload can
lose the in-memory request identity; inspect the actual task list before explicitly starting work.

Results contain retained task artifacts and text previews. This listener does not expose the local
workspace file browser or a complete Git diff. Resuming from the background rechecks authentication
and reads events; it does not reload the page, discard a draft or repeat an action.

## Revoke, sign out and recover access

The local operator can revoke a device at any time:

```bash
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar access revoke DEVICE_UUID
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar access revoke-invitation INVITATION_UUID
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar access audit --limit 100 --offset 0
```

Revoking an invitation prevents its future consumption. If it was already used, revoke the device
it created as well; invitation revocation does not revoke that independent session retroactively.
Remote sign-out revokes the current session server-side and clears its cookie. A retained copy
of that credential is then unusable. Server restart does not revive revoked sessions or consumed
codes. Unexpired, unrevoked sessions remain valid across a controller restart at the same origin.

Revocation is ordered against remote operations by the authorization service: an already accepted
operation may complete before revocation takes effect, while subsequent operations are refused.
Already delivered data cannot be recalled. Active streams recheck authority within their bounded
epoch, and the UI clears protected state and closes streams after observing lost authentication.
Background-tab timing and network delay can affect when a browser observes that result.

If pairing succeeded on the controller but its response was lost, the code is already consumed.
Use the local device list to revoke the newly created session and issue a fresh invitation. A
repeated code submission does not disclose or reconstruct the earlier credential. Device names
are labels; use the UUID and creation time to distinguish repeated labels.

If the controller origin changes, revoke existing devices and pair them on the reviewed new origin.
Do not transfer a session cookie to another deployment. A compromised browser/device or host user
is outside the session protocol's isolation boundary.

## Audit and transport boundaries

The local audit records invitation creation/revocation, pairing, device revocation, logout,
denied scoped access and remote approval/cancellation/task-creation/follow-up requests. Entries contain fixed action and
outcome names, identifiers and timestamps. They exclude credentials, CSRF values, prompts,
approval descriptions and artifact contents.

For a remote mutation the REQUESTED record commits before the execution operation. The observed
result is then recorded as SUCCEEDED or UNCONFIRMED. A crash or outcome-write failure can leave
REQUESTED evidence; it must not be described as confirmed success. The action and every external
effect are not one transaction. Local pairing/revocation state and their audit event do commit
together in SQLite.
For RUN_CANCEL, SUCCEEDED means the cancellation operation was accepted by the existing control
service. Confirm actual cleanup using the run's terminal state and retained evidence; that audit
outcome alone does not mean a remote runtime or its provider has stopped.

Requests use exact origin validation, same-origin Fetch Metadata, a dedicated browser header and
session-bound CSRF validation for authenticated mutations. There is no CORS permission, URL-token
authentication, Worker-token substitution, remote CLI grant or public administration endpoint.
The API rejects unknown routes, duplicate/unexpected JSON fields, incorrect types and oversized
bodies. Responses and SSE frames are bounded by encoded UTF-8 bytes. Exchanges, request queues
and concurrent streams are bounded; slow or disconnected clients do not gain execution authority.

No-store responses, a same-origin CSP, frame denial, referrer suppression and text rendering reduce
browser exposure. These controls do not protect a compromised endpoint or make an enrolled Worker
honest. The [threat model](security/threat-model.md), [ADR 0008](adr/0008-authenticated-remote-supervision.md)
and [verification record](verification/m9.md) retain the design and exact evidence limits.

## Remote HTTP surface

The responsive UI uses these routes on its own HTTPS origin:

| Route | Method / purpose |
| --- | --- |
| `/api/v1/access/session` | GET; remote mode and current authentication state |
| `/api/v1/access/pair` | POST `{token}`; consume one local invitation |
| `/api/v1/access/logout` | POST `{}`; revoke the current session |
| `/api/v1/projects` | GET; granted project metadata without local workspace paths |
| `/api/v1/sessions?projectId=UUID` | GET; sessions in a granted project |
| `/api/v1/sessions/UUID` | GET; one scoped session |
| `/api/v1/runs?sessionId=UUID` | GET; session ID is required |
| `/api/v1/runs/UUID` | GET; one scoped task |
| `/api/v1/runs/UUID/conversation-context` | GET; original user prompt and explicit source/context identity for display |
| `/api/v1/tasks` | POST `{sessionId,prompt,requestId}`; task-enabled OPERATOR only |
| `/api/v1/tasks/receipts/UUID?operation=start\|follow-up&targetId=UUID` | GET; scoped, device-bound submission receipt; never executes work |
| `/api/v1/runs/UUID/follow-up-context` | GET; complete retained context for explicit review |
| `/api/v1/runs/UUID/follow-up` | POST `{prompt,contextSha256,requestId}`; task-enabled OPERATOR only |
| `/api/v1/runs/UUID/events` | GET; retained events with `after` and `limit` |
| `/api/v1/runs/UUID/events/stream` | GET; bounded SSE with `after` / `Last-Event-ID` |
| `/api/v1/runs/UUID/approvals` | GET; exact approval descriptions and states |
| `/api/v1/approvals/UUID/decision` | POST `{approved: boolean}`; OPERATOR only |
| `/api/v1/runs/UUID/cancel` | POST `{}`; OPERATOR, independent tasks only |
| `/api/v1/runs/UUID/artifacts` | GET; retained artifact metadata |
| `/api/v1/runs/UUID/artifacts/UUID/content` | GET; scoped UTF-8 text content |

List routes use bounded `limit` and nonnegative `offset`. Unauthorized sessions receive 401,
read-only mutations 403, unavailable/out-of-scope resources 404, and conflicting task state 409.
The session lookup reports `authenticated: false` when a previously issued session is no longer
usable. The complete local-only administration surface is under `/api/v1/access`; its routes are
deliberately absent from the remote allowlist.
