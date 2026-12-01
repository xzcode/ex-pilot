# M9 acceptance and M10 handoff

Development application/package version: `0.3.0-SNAPSHOT` / `0.3.0`; remote Worker profile:
`0.8.0`. Branch: `milestone/m9-remote-supervision`, based on M8 final documentation source
`8f1eff81511f1fc2dbe7b0c808ebbda775171e3c` / draft
[PR #7](https://github.com/xzcode/execvori-ex/pull/7). M9 is published in stacked draft
[PR #8](https://github.com/xzcode/execvori-ex/pull/8). M9 implementation and all scoped
account-independent gates are complete, including exact-source three-platform core CI and
actual native desktop package lifecycles. The next feature milestone is M10.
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

## Acceptance — complete

Accepted implementation source: `3bbf2cfa2559f54f82c3e7286dd717941e93ea4e`, tree
`8e3be324a51fd5c49870446ee502f028e780f1c9`. The PR test merge
`005191623c8c8f40b1b978ff623583877554db1c` has the identical tree, confirmed independently
and recorded in all six actual successful job logs.

[Core run 46695753730](https://github.com/xzcode/execvori-ex/actions/runs/46695753730/attempts/2)
and [native package run 46695753665](https://github.com/xzcode/execvori-ex/actions/runs/46695753665/attempts/2)
both succeed at attempt 2. Linux/Windows are actual attempt-1 successes; only the two macOS jobs
are retried, on unchanged source, after ending without a runner or any execution steps. The
verification record identifies actual executions rather than carried-forward job rows.

| Core platform | Java passed / explicit skips | Packaged groups | Node checks |
| --- | --- | ---: | ---: |
| Linux | 317 / 0 | 67 | 5 |
| Windows | 276 / 41 | 43 | 5 |
| macOS | 277 / 40 | 43 | 5 |

All three platforms pass the Vue build and the ten new M9 HTTPS groups. Linux passes all eight
rendered-browser flows plus three asynchronous client-state checks together. English/Chinese
390-pixel layouts pass overflow assertions and visual inspection. Native acceptance passes the
actual extracted Debian application and four WebView checks, Windows NSIS installation and the
installed lifecycle, and the macOS ARM64 `.app` lifecycle with stable-origin restart. Rust checks
are 3/5/3 respectively; each platform also passes three bundled JVM lifecycle groups. Windows/macOS
interactive WebView behavior is not inferred from application-lifetime checks.

The local full clean Java gate also passes 317 tests with zero failures/errors/skips, all 67 Linux
packaged groups pass, and Vue/Node/browser checks pass. Two CI follow-ups repair test fixtures:
capture CLI help output without waiting on a full pipe, and wait for committed startup events
before direct scope-test artifact injection. They preserve production code, original deadlines
and permission/state assertions. [M9 verification](verification/m9.md) retains the initial failures,
the final successful jobs, source equality, candidate artifact ZIP digests and platform limits.
The final documentation-only follow-up preserves executable and acceptance inputs byte-for-byte.

M9 packaged evidence uses actual HTTPS, hostname/certificate verification, separate device
identities, a controlled file-edit subprocess and observed cancellation, a separate M8 Worker
with both TLS listeners active, bounded streams after revocation, forced controller JVM
loss/restart and server-side logout. The direct Java transport test separately asserts active
revocation/expiry control events. Browser fixture certificate exceptions and deployment trust
remain distinguished; these same-host fixtures do not establish WAN availability or live-provider
quality.

Use `./mvnw -B -ntp clean verify`, the documented account-independent packaged commands through
`python3 scripts/m9-smoke.py`, and `npm test` under `apps/web`. A full JDK 21 supplies `javac` and
`keytool`. The Linux/Windows/macOS core and actual native desktop package lifecycle gates remain
the regression baseline for M10.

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
