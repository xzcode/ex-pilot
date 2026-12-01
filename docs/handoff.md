# M8 secure remote Worker handoff

Development application/package version: `0.3.0-SNAPSHOT` / `0.3.0`; remote Worker profile: `0.8.0`.
Branch: `milestone/m8-remote-worker`, based on M7 final documentation source
`1067b2a69897434da967de32262ab32df9d1cfd8` and draft
[PR #6](https://github.com/xzcode/execvori-ex/pull/6). Earlier candidates remain unmerged.
This stage does not publish a release or alter the existing account/destination deferral.

## Delivered

- A separate, opt-in TLS Worker listener with one-use, expiring enrollment, hashed credentials,
  certificate pinning, revocation and strict bounded protocol messages. The existing management
  and browser service remains loopback-only.
- An outbound-only standalone Worker using the packaged server JAR, explicitly configured
  canonical workspace aliases and the existing `stub` or Linux `native-api` execution core.
  Private identity, configuration, state and journals remain outside execution workspaces.
- Explicit project-to-Worker workspace/runtime bindings. Durable leases preserve the existing
  controller run/session/workspace claim, with one unresolved lease per Worker and no automatic
  reassignment, source copying or Git integration.
- Ordered, acknowledged evidence and artifact forwarding; exact pending-frame replay; existing
  per-operation approvals; monotonic heartbeat deadlines and bounded cancellation. Terminal
  state publication requires the final cleanup proof and processed cursor to commit together.
- Conservative restart and disconnect handling. Worker-local run guards and persistent host
  workspace claims survive process loss; changing state directories cannot bypass an unresolved
  host claim. Recovery inspects/reconciles the Worker host before the controller guard.
- HTTP/CLI and English/Chinese Web enrollment, Worker/catalogue/binding/lease views, run
  navigation, revocation and explicit controller reconciliation. Existing approval, SSE,
  artifact, language and theme behavior is retained.
- Deterministic tests for authentication, lease/terminal races, strict framing, full-response
  deadlines, wrong TLS identities, and actual cross-process workspace ownership. The package
  runtime now includes `jdk.httpserver` for the separate listener.

The complete configuration and operator recovery sequence are in
[remote Workers](remote-workers.md). Migration V006 adds remote identity, binding, lease and
frame tables without changing earlier migration checksums. The design is recorded in
[ADR 0007](adr/0007-authenticated-remote-worker.md). M7 DAGs continue to be local; remote
checkpoint continuation and MCP are outside this remote profile.

## Acceptance

The M8 local account-independent gates passed: 294 Java tests, 57 packaged groups, five Node
checks, Vue build and all seven browser flows (the new flow passed its focused corrected rerun).
Exact-source three-platform acceptance is in progress. [M8 verification](verification/m8.md)
records each observed result, correction and exact
accepted source when available; pending gates must not be described as passed.

Use `./mvnw -B -ntp clean verify`, then all packaged smoke scripts through
`python3 scripts/m8-smoke.py`, and `npm test` under `apps/web`. CI also performs the existing
Linux/Windows/macOS native package lifecycle gates. A full JDK 21 supplies `javac` and `keytool`.
The Worker TLS fixtures and browser test use disposable private identities and separate actual
processes on one host; these do not establish WAN availability or real-provider quality.

## Preserved prior work and limits

[M7 verification](verification/m7.md) preserves all prior three-platform core and actual native
package evidence at `efb7deaa6571831af9e34abfa7250e9fc6343dc9`. Earlier
[M6](verification/m6.md), [M5](verification/m5.md), [M4](verification/m4.md),
[M3](verification/m3.md) and [M2](verification/m2.md) records retain their precise coverage.

Real-provider/account-dependent gates remain deferred because the user cannot provide the related
accounts. Codex's inspected managed home was read-only; do not change credentials or mandatory
policies. The earlier OpenCode transmission to `models.opencode.ai` was rejected by automatic
approval review; do not retry it through another route. Its reviewable scope remains in
[m3-live-scope.md](verification/m3-live-scope.md). No M8 fixture calls that destination.

Workers and their host users are trusted execution principals. Credentials identify a Worker;
they do not attest its software or prove an honest cleanup report. Private files, alias checks,
database guards and host registry ownership are not an OS sandbox, protection from the host
administrator or coordination with arbitrary tools outside this product. The Worker profile
retains full native file execution only on the Linux secure-directory implementation;
Windows/macOS exercise portable TLS/stub behavior and explicitly refuse unsupported native file
execution. Cancellation does not establish a remote provider billing-stop acknowledgement.
There is no automatic lease retry, recovery replay, certificate rotation, shared remote DAG,
remote MCP or remote checkpoint continuation. Desktop packages remain unsigned candidates.

## Next feature milestone

**M9 remote/Web/mobile control**: authenticated multi-device supervision, approvals, logs,
artifacts and cancellation. Keep the local management boundary and distinguish a human control
identity from Worker execution credentials. Reuse durable run/approval/lease evidence and retain
conservative uncertainty semantics when introducing remote human access.
