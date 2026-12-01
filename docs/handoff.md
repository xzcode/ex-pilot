# M8 acceptance and M9 handoff

Development application/package version: `0.3.0-SNAPSHOT` / `0.3.0`; remote Worker profile: `0.8.0`.
Branch: `milestone/m8-remote-worker`. Draft [PR #7](https://github.com/xzcode/execvori-ex/pull/7)
is stacked on `milestone/m7-multi-agent` / draft
[PR #6](https://github.com/xzcode/execvori-ex/pull/6), whose final documentation source is
`1067b2a69897434da967de32262ab32df9d1cfd8`. These development candidates remain unmerged.
M8 implementation and all account-independent acceptance gates are complete; the next feature
milestone is M9. This stage does not publish a release or alter the existing account/destination deferral.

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

Accepted implementation source:
`a70acdbc1cec26154ff43a2e5e8bc7cbd649b319`, tree
`2db011a70943c64a6f16c031c77abf52ed459744`. The PR test merge
`03dd8c0c64ebd4988f3289f231dbe5a92c7b750d` has the same source tree.
[Core run 46649922092](https://github.com/xzcode/execvori-ex/actions/runs/46649922092/attempts/2)
and [native package run 46649922115](https://github.com/xzcode/execvori-ex/actions/runs/46649922115/attempts/2)
both succeeded at attempt 2.

| Core platform | Java passed / explicit skips | Packaged groups | Node checks |
| --- | --- | --- | --- |
| Linux | 294 / 0 | 57 | 5 |
| Windows | 253 / 41 | 33 | 5 |
| macOS | 254 / 40 | 33 | 5 |

All three platforms passed the Vue build; Linux also passed all seven browser flows. Native
package acceptance passed the actual extracted Debian lifecycle and four native WebView flows on
Linux (three Rust and three JVM checks), NSIS installation and the actual installed lifecycle on
Windows (five Rust and three JVM checks), and the macOS ARM64 `.app` lifecycle including stable-origin
restart (three Rust and three JVM checks).

Linux core retried unchanged source after an external font-mirror download failure; macOS native
retried unchanged source after runner allocation failed. [M8 verification](verification/m8.md)
retains the exact successful job IDs, artifacts, corrections and platform limits.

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
