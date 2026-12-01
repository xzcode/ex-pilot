# ADR 0008: Project-scoped remote human supervision

Status: accepted for the M9 implementation candidate, 2026-12-01.

## Context

The loopback management API trusts local native callers. The M8 Worker listener authenticates an
execution principal and must not become a browser or administrator login. Multi-device supervision
needs a separate human session, explicit project visibility and independently revocable authority.
Existing run events, approvals and cleanup rules remain the execution source of truth.

## Decision

Keep the local management listener unchanged. Add a default-off HTTPS listener with an explicit
operator-configured origin and an allowlist of human supervision routes. Serve the same packaged
web assets, selecting a dedicated responsive remote console after a minimal mode/session lookup.
Do not forward arbitrary requests to the local API and do not trust proxy forwarding headers.

Only the local operator may issue a pairing invitation. Each invitation names the device, a
VIEWER or OPERATOR role, a nonempty list of existing project IDs, a short pairing lifetime and an
absolute device-session lifetime. Pairing consumes the invitation and persists a new independent
device session atomically. The server retains invitation/session hashes; only the pairing response
sets the session secret in a Secure, HttpOnly, SameSite=Strict, host-only cookie. Role and scope do
not come from the remote request. A lost pairing response requires a new invitation, not token
reuse or automatic retry. Device permission changes require revocation and a new pairing.

VIEWER reads only granted projects and their sessions, runs, approvals, events and retained text
artifacts. OPERATOR additionally decides existing approvals and requests cancellation. No remote
role may create projects, grant workspaces, start/retry/resume work, reconcile uncertain cleanup,
manage Workers or issue further invitations. Project grants are explicit; they do not inherit to
other projects or future worktrees. Direct resource IDs receive the same scope checks as listings.
Cancellation of an M7 DAG node stays with local whole-graph control; a device cannot detach that
node from the graph's freeze/cancellation boundary. Scoped approval review remains available.

Validate the configured Host and exact Origin, reject cross-origin Fetch Metadata and require a
custom header plus a session-bound CSRF value for authenticated mutations. Pairing itself requires
the same-origin browser request contract and its one-use invitation. Tokens never enter URLs or
browser storage. Apply strict JSON validation, body/response limits, bounded concurrency, exchange
deadlines, no-store responses, CSP, frame denial and text-only artifact rendering.

Revalidate expiry, revocation, role and project scope for every operation. A dedicated access-service
gate orders remote authorization/actions against local revocation without holding the SQLite
monitor while entering the execution dispatch gate. Revoke and logout invalidate the server-side
session; deleting a cookie alone is insufficient. SSE uses bounded connections and short epochs,
rechecks authority for each page and reconnects from durable event IDs. It retains no execution
authority between requests. The UI clears protected state and closes its streams after auth loss.

Record local grant changes, pairing, logout, revocation and remote mutations as bounded audit
metadata. Do not include credentials, prompts, artifact bodies or private file contents in that
audit. Persist the requested operation before executing it and record its observed outcome
afterward. A crash may leave REQUESTED or UNCONFIRMED evidence, so audit history does not imply a
transaction spanning every external effect.

## Consequences

This is a responsive browser interface, usable from desktop and mobile browsers, with no mobile
native app, relay service, public hosting, offline mode or background push notification claim.
The operator supplies reachable networking and a certificate trusted by the intended browser.
The human listener should use a dedicated trusted hostname: cookies are host-scoped and are not
isolated by TCP port. Ports and origin checks do not isolate an unrelated hostile application on
the same host name. This stage does not configure public DNS, open a firewall or weaken TLS trust.

A remote operator can approve an already proposed operation in a granted project, including a
Worker operation. That is a meaningful execution permission. Its device session should be treated
as a credential, revoked when no longer needed and replaced after suspected exposure. Existing
native-command, trusted-Worker and uncertain-cleanup boundaries still apply. A web success result
does not establish code correctness, provider quality or remote host attestation.

The implementation follows the relevant controls described in OWASP's
[Session Management Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html)
and [CSRF Prevention Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html).
These references inform individual controls; they are not a claim of external security certification.
