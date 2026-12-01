# M9 acceptance and M10 handoff

Development application/package version: `0.3.0-SNAPSHOT` / `0.3.0`; remote Worker profile:
`0.8.0`. Branch: `milestone/m9-remote-supervision`, based on M8 final documentation source
`8f1eff81511f1fc2dbe7b0c808ebbda775171e3c` / draft
[PR #7](https://github.com/xzcode/execvori-ex/pull/7). M9 is published in stacked draft
[PR #8](https://github.com/xzcode/execvori-ex/pull/8). M9 implementation and local core/packaged
and browser acceptance are complete; exact-source three-platform CI is being finalized.
These development candidates remain unmerged. No release or public network deployment is performed.

## Delivered

- A separate, default-off HTTPS listener for human supervision with an exact configured origin,
  private TLS identity, strict route allowlist and bounded requests, responses and streams.
  The existing management service stays loopback-only and the M8 Worker listener retains a
  separate credential authority.
- Local CLI and Web invitations for individually named devices, with a one-use expiring code,
  explicit nonempty project IDs and an immutable VIEWER or OPERATOR role. Device credentials
  persist as hashes, have an absolute expiry, and support server-side revocation and logout.
- Protected host-only cookies, same-origin metadata and session-bound CSRF. Every operation
  and SSE page rechecks authentication, scope and revocation. Direct session/run/approval/artifact
  identifiers cannot bypass project grants. Dedicated access-gate ordering preserves revocation
  semantics without reversing the existing store/dispatch lock order.
- Scoped projects, sessions, task state, durable events, approval proposals and text artifacts.
  OPERATOR can decide existing approvals and cancel independent tasks through the established
  execution service; VIEWER is read-only. Task creation, retry, recovery, grant changes and
  device/Worker administration remain local operations. M7 graph-node cancellation stays local
  so the graph is frozen before descendants can start.
- English/Chinese responsive remote Web UI, themes, explicit permission labels, live events,
  durable reconnect, mobile approval/cancellation, logout and protected-state clearing. Client
  generations prevent stale responses from restoring or replacing another device identity.
- Attributed audit records distinguish a committed action request from the observed result.
  An unconfirmed or interrupted outcome remains unresolved; cancellation acceptance does not
  claim that runtime cleanup has already completed.
- Migration V007, keeping prior checksums intact, plus lifecycle/concurrency, local administration,
  HTTPS transport, CLI, packaged and browser acceptance coverage.

Read [remote human access](remote-access.md) for operator configuration, pairing, permission and
recovery boundaries, and [ADR 0008](adr/0008-authenticated-remote-supervision.md) for the authority
model. A dedicated trusted hostname and browser-trusted certificate are required for deployment;
browser cookies are host-scoped rather than port-isolated. Project grants cover retained and future
data in those projects. Revocation cannot recall data already transmitted.

## Acceptance checkpoint

The full local clean Java gate passes **317 tests, zero failures/errors/skips**. All **67 Linux
packaged groups** pass: 57 prior regressions and ten new M9 groups. The Vue build and five Node
boundary checks pass. The complete browser run passed the seven existing flows and three focused
client-state checks; the new M9 flow passes its corrected focused rerun, with English/Chinese
390-pixel overflow assertions and visual inspection. An accessible-label correction and a test
interception repair are recorded in the verification document. CI will run all eleven cases
together at the published source. The initial Linux CI does pass all eleven together. Its Windows
job exposes a wait-before-output-drain deadlock in the existing CLI UTF-8 help test; a temporary-file
capture repair passes all six focused CLI tests locally, retaining the original assertions and
deadline. The next Linux CI exposes a scope-test preparation race between startup text and direct
fixture-artifact injection; waiting for both committed startup events repairs it, and all ten
focused access lifecycle tests pass. Both follow-ups preserve production code and its invariants.
Final-source CI remains required; no pending result is counted as a pass.

M9 packaged evidence uses actual HTTPS, hostname/certificate verification, separate device
identities, a controlled file-edit subprocess and its observed cancellation, a real separate M8
Worker with both TLS listeners active, bounded streams after revocation, forced controller JVM loss/restart and
server-side logout. It proves credential/route isolation and durable history under those fixtures;
it does not establish WAN availability or live-provider quality. Browser fixture certificate trust
and actual deployment trust are tracked separately in [M9 verification](verification/m9.md).

Use `./mvnw -B -ntp clean verify`, all packaged smoke scripts through
`python3 scripts/m9-smoke.py`, and `npm test` under `apps/web`. A full JDK 21 supplies `javac` and
`keytool`. Existing Linux/Windows/macOS core CI and actual native desktop package lifecycle gates
remain mandatory. Exact implementation source/tree, actual CI checkout, successful jobs and
artifacts will be recorded in the M9 verification record when those gates complete.

## Preserved prior work and limits

[M8 verification](verification/m8.md) preserves accepted implementation
`a70acdbc1cec26154ff43a2e5e8bc7cbd649b319`, final-source three-platform core results and actual
native package lifecycles. [M7](verification/m7.md), [M6](verification/m6.md),
[M5](verification/m5.md), [M4](verification/m4.md), [M3](verification/m3.md) and
[M2](verification/m2.md) retain their precise historical coverage.

Real-provider/account-dependent gates remain deferred because the user cannot provide the related
accounts. Codex's inspected managed home was read-only; do not change credentials or mandatory
policies. The earlier OpenCode transmission to `models.opencode.ai` was rejected by automatic
approval review; do not retry it through another route. Its reviewable scope remains in
[m3-live-scope.md](verification/m3-live-scope.md). No M9 fixture calls that destination.

Workers and their host users remain trusted execution principals, without software attestation or
an OS sandbox. Windows/macOS exercise portable Worker TLS/stub behavior and explicitly refuse
unsupported native secure-directory file execution. Cancellation does not establish a remote
provider billing-stop acknowledgement. No automatic lease reassignment, uncertain-effect replay,
remote DAG, remote MCP or remote checkpoint continuation is introduced. Desktop packages remain
unsigned candidates. Mobile support is responsive Web; native mobile apps, offline caches, push,
hosted relays, public deployment and WAN availability are outside this gate.

## Next feature milestone

**M10 engineering automation**: build/test/review pipelines, milestone tracking and scoped Git/CI/
deployment integration. Reuse the existing durable run, approval, graph and evidence model. Define
external mutation authority and unknown-outcome handling before adding automation; an interrupted
Git/CI/deployment operation must not be silently replayed. Keep user review and explicit integration
separate from task completion. M10 feature work has not started in this stage.
