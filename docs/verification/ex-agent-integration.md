# EX Agent API integration verification

This is the EX Agent M29 integration track, verified on 2026-12-18 (Asia/Kuala_Lumpur).
It does not close the remaining EX Pilot M17 product work or replace native platform acceptance.

## Source and execution identity

| Item | Identity |
| --- | --- |
| EX Pilot baseline | `66b4f59802093736ca9d0398f71cab37d94358ea` |
| Published integration commit | `a7d276d3689d754ac0cf200cd8cbc605ff0b9618` |
| Tested integration source | Baseline plus this change; 500 non-document source inputs |
| Java and real-integration source-input manifest SHA-256 | `d6651e7d006d27cf4665ae1cca5d4e245b5be31c9069a332e8afdfd0a2c01540` |
| Final source-input manifest after browser-only synchronization corrections | `7564ffe3131961c7e8baeb6f10b904208298be6ee6e0d0b5bb0a11dfcad3ba9c` |
| Java | Official Temurin 21.0.13.1+2, normal `--release 21` compilation |
| Maven | Checked-in wrapper, Maven 3.9.11 with the wrapper's verified archive checksum |
| Browser | Official Chrome for Testing Headless Shell 159.0.8154.112, Playwright 1.65.1 |
| Tested Rust service SHA-256 | `a07a9aac96196b2cb68de7bea45ec11e243d2ed4a18514eb01c9f67b6e75ec49` |
| Tested packaged server SHA-256 | `1a6b48fa9d4107f1cbdc780743d8c2ae979d94c9fee7415418de28fae00bd4c6` |
| Tested packaged CLI SHA-256 | `cb2c4921f8a7d876bb77c41df36bb79e5b68b929150ce8351b20bfea74a3f7ea` |

The input manifest hashes sorted `(relative path, SHA-256)` pairs from tracked and unignored source
files, excluding `docs/` and the two READMEs. An isolated source copy was compared byte for byte
before the final clean Maven gate so that cleaning build output could not replace the packaged
JARs under the concurrently running integration and browser checks. The working-source identity
is explicit; the baseline SHA alone does not identify the new adapter. After the Java gate, only
`apps/web/tests/collaboration.spec.ts`, `engineering.spec.ts` and `native.spec.ts` changed to correct
the observed browser synchronization assumptions below. Production Web/Java and all Java test
inputs remained byte-identical, and the tested JARs were not replaced.

## Actual Rust / Java / browser integration

The command uses the real packaged Pilot server, its new Java Runtime SPI adapter, the real Rust
`ex-agent-service`, actual SQLite journals and the actual Linux Office file backend:

```sh
python3 scripts/ex-agent-service-smoke.py \
  --service-binary /path/to/ex-agent-service \
  --java /path/to/jdk-21/bin/java --browser
```

All six groups passed on the final integration source:

1. Host registration, Bearer rejection without a credential, and Pilot's explicit workspace
   authorization. A run is rejected before the project grant is made.
2. Actual Chromium Agent selection, full action review and approval through Pilot's normal dialog.
   The UI observes the Rust task reach its final state.
3. A real Markdown file is absent before approval and written by the Rust tool afterward. Its exact
   contents, structured text/tool events, 60 reported tokens across two model turns, settled Pilot
   operation and released workspace guard are checked.
4. Denying the exact fingerprint never writes the file or replays the model task.
5. Canceling at approval waits for the service's actual stopped outcome. The final receipt, operation
   settlement and terminal event commit together; the operation is no longer pending.
6. Killing the owned Rust service while approval is pending leaves Pilot `PAUSED` with its original
   operation and workspace guard. No terminal success or task replay is reported.

The private random service credential is absent from both process logs and never enters the model
fixture. Model decisions are deterministic loopback responses; execution and file mutation are real.
The generated report is `target/ex-agent-service-smoke/report.json`. Three actual screenshots
(`ex-agent-approval.png`, `ex-agent-completed.png`, `ex-agent-mobile.png`) were individually inspected.
They show the configured Agent, exact-action review, successful state and a 390-pixel mobile layout.
Build output, logs, screenshots and temporary databases are deliberately not committed.

## Contract and transaction regressions

The adapter has ten HTTP tests covering precise approval and denial, failed preflight, lost start
acknowledgements without retries, delayed cancellation cleanup, unknown outcomes, event/schema/scope
substitution, bounded responses, strict JSON, redirects and host-only configuration. A delayed-usage
case requires every prior model event to be delivered before the controller enters approval.

Three actual SQLite tests cover atomic terminal settlement after cancellation, a failed terminal-event
insert rolling back the checkpoint/operation/guard together, and refusal of a late receipt after an
uncertain attempt has already paused. A fourth controller test confirms that shutdown cannot settle
a terminal receipt after preceding evidence was dropped. Both existing M5 cancellation/shutdown
checkpoint tests remain unchanged in their expectations and pass.

Three issues were caught by the real integration and corrected before acceptance. API v1 carries core
`RuntimeEvent` version **2**, which is separate from the HTTP version. Also, a terminal cleanup receipt
needs a distinct atomic settlement boundary: normal resumable `complete` continues to reject a
canceled attempt. The later event-page/status race was resolved by draining the durable model events
again before presenting approval, including when cancellation arrives during that approval.

## Packaged baseline checks

`./mvnw -B -ntp clean verify` passed in the isolated, byte-identical source copy: all 12 modules,
89 JUnit suites, **477 tests, zero failures, errors or skips**. The 16 added tests all executed.
The final gate completed at 17:44:54 Asia/Kuala_Lumpur. Local proxy configuration used a private
truststore containing the environment's certificate authorities; certificate verification remained
enabled. The official complete JDK was used without weakening the compiler release target.

`npm run build` (including `vue-tsc --noEmit`) passed before packaging the unchanged Web source.

The existing packaged application checks passed with the same Java 21 runtime:

| Command | Passed groups |
| --- | ---: |
| `python3 scripts/smoke.py --java /path/to/jdk-21/bin/java` | 5 |
| `python3 scripts/m1-smoke.py --java /path/to/jdk-21/bin/java` | 6 |
| `python3 scripts/m2-smoke.py --java /path/to/jdk-21/bin/java` | 7 |

M2 uses the repository's controlled Codex protocol subprocess, as its existing report states. It is
separate from the real Rust service integration and does not establish live-provider quality.

## Complete browser regression and synchronization evidence

The first unchanged 40-case run, overlapping the Maven gate, recorded 36 passes, three failures and
one serial case not run (8.8 minutes). Collaboration preview and engineering CI creation reached the
default five-second DOM assertion deadline; native's lost-response test found that polling had already
replaced the disabled Resume form with its matching existing continuation link. These failures were
retained as failures, independently of the six-group EX Agent acceptance.

A second unchanged, non-overlapping complete run recorded 39 passes and one failure (8.4 minutes).
Engineering and native both passed their full original scenarios. The previously unexecuted collaboration
takeover case timed out waiting for its integration preview. The actual POST returned HTTP 200 with
the correct `PREVIEWED` receipt after 4654.157 ms; a DOM snapshot only 18 ms after the assertion failed
already contained the matching preview. No stale integration-list read was observed to overwrite it.
The first engineering request separately returned a valid CI creation receipt after 5552.016 ms,
about 440 ms after its DOM assertion had ended. This evidence does not establish resource contention
as the cause, nor does it establish an end-to-end five-second performance guarantee.

The final test corrections bind the collaboration previews and reviewed CI creation to their exact
POST method, path and body, with a bounded 30-second response wait. They assert the actual response
status and receipt identity before retaining the original five-second DOM checks and all subsequent
Git, approval, idempotency and external-request assertions. Error responses are inspected, not filtered
out of the response matcher, and no POST is replayed by these helpers. Overall test timeouts and
production implementation are unchanged.

Native's corrected assertion accepts either the disabled Resume form or its replacement with the
read-only link to the already accepted child. It independently requires zero enabled Resume buttons
and the original pending notice. The remainder still verifies explicit submission recovery, identical
idempotency keys and bodies across all three requests, one continuation, persisted usage and the
single approved file mutation. Checkpoint polling does not clear the pending submission by itself.

The next complete run with these corrections recorded 39 passes and one failure (8.5 minutes).
Both collaboration scenarios and native recovery passed. Engineering progressed through exact CI
creation and approval, then the terminal UI check reached its five-second deadline at another
observation boundary. The durable events confirm HTTP 202 and `SUCCEEDED` only 3.360 seconds after
approval. Its 1800 ms UI polling cycle waited for an execution/evidence read group; the final group
completed about 6.4 ms after Playwright's last sample, and the after snapshot already displayed
`SUCCEEDED / REVIEW_REQUIRED`. No unsuccessful CI execution is inferred from that UI timeout.

The last correction moves the existing exact-once CI request and full method/path/body checks
immediately after approval and before the terminal UI checks. This follows the observed external
request, persistence and UI-polling order. All assertion values, their five-second waits, the overall
120-second test bound and the production code remain unchanged; no additional request or retry is made.

The final, single complete run passed **all 40 cases in 7.9 minutes**, with process exit code zero.
Its source-input manifest is the final manifest recorded above. It includes both collaboration
scenarios, reviewed engineering CI, native lost-response recovery and every remaining browser/client
case; no earlier passing subset is used to construct this result. The three preceding complete
attempts remain recorded separately. Seven actual final-run screenshots were individually inspected:
the four workspace themes, Chinese mobile workspace, Chinese mobile conversation inspector and
Agent templates. The template screenshot retains a partially scrolled heading at its top; controls
remain visible. These captures are browser evidence, not native-window or installer acceptance.

## Subsequent CI and bounded HTTPS rejection follow-up

The pushed integration commit has its own [Build and smoke run 50274231272](https://github.com/xzcode/ex-pilot/actions/runs/50274231272).
Its first Linux attempt failed before compilation when Maven Central returned HTTP 429 for the
existing Spring Boot dependency POM. Only that failed job was retried after the workflow finished;
the other platforms' successful jobs were retained. Their actual results are:

| Platform | Java passed / explicitly skipped | Packaged application checks |
| --- | ---: | --- |
| macOS ARM64, attempt 1 | 418 / 59 | All 85 groups passed |
| macOS Intel, attempt 1 | 418 / 59 | All 85 groups passed |
| Windows, attempt 1 | 414 / 63 | All 85 groups passed |
| Linux, attempt 2 | 477 / 0 | First eight gates passed all 58 groups; M9 failed after its first three groups |

All four platforms compiled the adapter and executed the 16 added M29 tests successfully. The
Linux M9 failure was `Remote end closed connection without response`. Later packaged checks and
the CI browser suite did not run, so this workflow remains failed; the earlier local 40-case pass
does not replace that result. The original Linux failure artifact is
[17219416011](https://github.com/xzcode/ex-pilot/actions/runs/50274231272/artifacts/17219416011),
SHA-256 `1c27a0753ffa207bc44e8e7bbbb646a94a1f3d9f2e7eaadc5b736b1c7c6ba37c`.

The independent [Native desktop packages run 50274231275](https://github.com/xzcode/ex-pilot/actions/runs/50274231275)
first completed with Linux, Windows and Intel Mac successful. Its ARM Mac job was canceled without
ever receiving a runner or executing a step, after 17 minutes and 3 seconds. GitHub did not provide
a cancellation reason. The overall conclusion was `failure`. A single targeted ARM retry was still
queued when this follow-up was prepared; it is not recorded as acceptance. Native packaging uses
`-DskipTests`; its bundled checks remain separate from the Java test counts and actual Rust integration.

### Reproduction and repair

The M9 script now records the failing phase, HTTP method, route with UUIDs replaced and queries
removed, elapsed time, exception type and structured traceback frames. It records no request
headers/body, raw exception messages, source lines, local variables, credentials or query values.
The existing timeouts, requests, permission assertions and fixture effects are unchanged.

One local M9 run against the original tested JARs reproduced `RemoteDisconnected` at the human
HTTPS `POST /api/v1/access/invitations`, where the existing test requires HTTP 404. The original CI
report does not identify its exact failing request; the more precise local receipt is not attributed
retroactively to that CI run. The original local server/CLI JAR hashes appear above; their Java source
matches the integration commit, but those pre-commit local builds embed `buildRevision=unknown`.

The human gateway could reject a POST before consuming its incoming body, then close the HTTPS
exchange while the client was still sending the body in a separate TLS record. The intentionally
zero JVM drain allowance leaves those bytes unread. This premature closure can lose the rejection
response. The [JDK HttpExchange contract](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.httpserver/com/sun/net/httpserver/HttpExchange.html)
describes request consumption and exchange closure. The exact Temurin 21 sources were also checked:
response headers are already flushed, and the SSL output stream's `flush()` is a no-op.

The repair is confined to the human gateway's uncommitted rejection path. Before sending a rejection,
it discards a remainder only when there is one valid Content-Length, no Transfer-Encoding, and a
declared size no greater than the existing 16 KiB limit. It never parses or dispatches that body.
Malformed, duplicate, unknown, chunked and oversized lengths retain their fast-close behavior. The
original ten-second watchdog and global zero drain setting remain in force. Route, role, CSRF,
cookie and already-started SSE handling are unchanged, as is the Worker gateway.

A real TLS regression sends headers, one body byte and the remaining body separately. It failed on
the old implementation and passed after the repair, checking complete 404 and 403 responses and an
unchanged pending approval. The complete affected `RemoteAccessGatewayTest` suite then passed
**8/8 tests, zero skips**, including both normal parsing and early rejection with a stalled body;
the existing absolute watchdog closed both within the original bound and the listener remained usable.
The server was packaged from that tested source. One subsequent complete M9 run passed **all ten
groups**, including denial, actual approved file mutation, separate Worker credentials, SSE revocation,
restart and logout. Independent source review found no blocking issue.

The follow-up's 500-file non-document input manifest is
`78f2058110324c5e99b0c55864f8bc598524999914224af943db4cf842ad834c`.
Its tested server JAR SHA-256 is
`7b640e7be5fe1d96f7801a9eb2137842c99b53d630a427cc0758ff386e39b5dc`;
the original CLI JAR was reused unchanged. These targeted results do not turn the failed integration
CI run green or constitute a new full Java/browser run. A newly pushed repair requires its own exact
commit CI results.

## Scope limits

The Java native Harness, Codex, Claude Code and OpenCode adapters remain available. EX Agent is
disabled unless the operator binds a numeric-loopback service endpoint, credential environment,
connection and profile. Task and browser content cannot redirect that binding.

The adapter intentionally does not advertise checkpoint continuation, image input, PTY interaction,
remote workspace mapping or automatic replay after a lost acknowledgement. Its service session is
new for each Pilot run; explicit follow-ups use Pilot's reviewed conversation context. Current
enforced Rust file/process execution is Linux. No live model account, WAN deployment, macOS/Windows
execution backend, user-Mac interaction or final native installer acceptance is claimed here.
