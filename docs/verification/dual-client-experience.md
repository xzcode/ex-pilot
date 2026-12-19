# Web and native mobile client verification

Recorded: 2026-12-19 (Asia/Shanghai).

## Source and scope

Baseline: [`f63c84d13f7a08bc5996d8f4c24a347e15a57065`](https://github.com/xzcode/ex-pilot/commit/f63c84d13f7a08bc5996d8f4c24a347e15a57065).
First implementation candidate:
[`acfb98ec69f6ddbd2a7d86126f18a467a0a5a773`](https://github.com/xzcode/ex-pilot/commit/acfb98ec69f6ddbd2a7d86126f18a467a0a5a773).
The final accepted source and CI runs are recorded after observing their outcomes. Until that
record is complete, this is an implementation verification log, not a passed release or
mobile-distribution claim.

This track covers local Web search/filter interaction, remote task/conversation/results/activity
navigation, explicit device task-creation authority, reviewed follow-up, durable submission receipts,
and standalone Android/iOS native connection applications sharing the HTTPS task interface.
It does not replace the earlier EX Agent live-provider gate or claim a cloud execution service.

## Targeted backend checks

On the working tree, 37 focused Java tests passed with zero failures, errors or skipped cases:

| Suite | Cases |
| --- | ---: |
| `RemoteTaskSubmissionTest` | 5 |
| `RemoteTaskMigrationTest` | 1 |
| `RemoteAccessLifecycleTest` | 10 |
| `TeamGovernanceTest` | 10 |
| `RemoteAccessGatewayTest` | 9 |
| `RemoteAccessCliTest` | 2 |

After adding the read-only conversation display metadata, the six affected storage/HTTPS cases
passed again. These focused runs establish regression evidence only; they are not added together
or substituted for the final complete source gate.

An independent review then caught two concrete integration defects: a known pre-dispatch workspace
403 left the composer permanently uncertain, and a locally retried follow-up displayed the expanded
execution input. The client now retains the exact error code and releases only that explicit
pre-dispatch refusal. The display endpoint follows only same-session, identical-input predecessor
records, with a 128-record bound and cycle protection; it never parses the prompt or changes its
audit value. The final six-case submission suite also verifies actual follow-up/retry display after
restart and refuses ambiguous or corrupt predecessor chains.

The checks use real SQLite and HTTPS, scoped devices, expired/revoked authority, stable idempotency
after restart, changed-request conflict, uncertain audit outcome, authorization revoked during
dispatch admission, team revocation and engineering/workflow refusal. Schema-14 history is migrated
to 15 with old capabilities disabled, pre-upgrade snapshot verification, preserved audit sequences
and the SQLite sequence high-water mark.

An initial engineering-session fixture correctly failed the existing immutable-plan gate; the
fixture was corrected to use the actual plan entry point. Real TLS tests also exposed loss of an
early rejection response for a large Chinese prompt. The production repair changes only the two
task POST routes' bounded rejected-body drain to their 64 KiB request limit, retaining the existing
watchdog, route checks and other body limits. No TLS validation or approval rule was disabled.

## Complete implementation gates

| Gate | Status |
| --- | --- |
| TypeScript and production Web build | Passed; local/remote entry points are loaded separately |
| Full Java 21 Maven `clean verify` | Passed on the integrated implementation: 12 modules, 92 suites, 487 tests, zero failures/errors/skips |
| Local packaged smoke scripts | Passed: foundation 5 groups, M1 6, M2 7 and M9 10; 28 total, all exit 0 |
| Complete real-browser HTTPS suite and screenshot review | Pending source CI |
| Four-platform core/package checks | Pending source CI |
| Four-platform desktop native checks | Pending source CI |
| Android policy tests, lint, APK verification and emulator launch | Pending source CI |
| iOS policy tests, simulator app, unsigned device archive and simulator launch | Pending source CI |

The first complete local Java run stopped at a migration-history assertion: it expected version 15
where the preserved version-14 row correctly remained. The assertion was corrected to inspect both
14 and 15 in sequence. The next complete run passed; the final complete run after the display-chain
repair produced the 487-test result above. No subset passes were combined into that result.

### First candidate CI findings

The first candidate's [mobile workflow](https://github.com/xzcode/ex-pilot/actions/runs/50474167541)
found two concrete build/runner integration issues:

- Android's pinned Kotlin 2.3.10 rejected the deprecated `kotlinOptions.jvmTarget` DSL at script
  compilation. The fix uses the typed `compilerOptions` / `JvmTarget.JVM_17` API, retaining the same
  toolchain, tests, lint and package verification.
- iOS passed all seven policy tests and compiled both the simulator app and device archive. Its
  launch script selected an iPod touch because `simctl` also labels it as the iPhone product family;
  that device does not support the installed iOS 26.5 runtime. Simulator selection is corrected to
  a compatible actual iPhone. Installation, launch, process and screenshot gates remain required.

These are failed candidate outcomes, not accepted mobile packages. Subsequent source runs and
their actual artifacts remain independently identified.

### Second candidate CI findings

Candidate [`3da345cf5ea82c862b729b64fb19d887c9ec7a62`](https://github.com/xzcode/ex-pilot/commit/3da345cf5ea82c862b729b64fb19d887c9ec7a62)
retains the first candidate's failure history and the following separate outcomes:

- The [Mac ARM core job](https://github.com/xzcode/ex-pilot/actions/runs/50474659398/job/155743345016)
  found the new engineering test fixture's raw temporary path differed from the canonical workspace
  authorization on macOS. The helper now uses the actual saved, reviewed workspace path. Production
  comparison remains strict. Its six focused submission cases pass after the correction.
- The [mobile workflow](https://github.com/xzcode/ex-pilot/actions/runs/50474659376) passed Android
  configuration after the DSL repair, then Maven Central returned HTTP 429 for the Kotlin standard
  library POM. The dependency/version/repository were not weakened or replaced to bypass that limit.
- iOS again passed seven policy tests and both actual Xcode builds. It created the correct compatible
  iPhone 17 Pro for iOS 26.5, but initial simulator readiness exceeded the 240-second infrastructure
  deadline before the app was installed. This is an unpassed launch gate. The follow-up gives only
  first boot a bounded 480-second budget and retains selected-device and partial boot diagnostics.
  Installation, successful app process launch, process survival and both language screenshots remain
  mandatory; an explicit simulator data-migration failure still fails the gate.

The follow-up also cancels native reload/forget/disconnect confirmations when their screen loses
its lifecycle context, extending the existing JavaScript-confirmation handling. Earlier in-progress
core/desktop workflows canceled by a new source push are not counted as accepted final-source runs.

The fresh local workspace initially lacked a JDK/compiler. The restored toolchain uses the matching
signed Debian `openjdk-21-jdk-headless` package, version `21.0.13.1+2-1~deb13u1`, SHA-256
`25eb699c7897c0cd4c03460723c0e7d0b5a0faeb762628fce069bc452c1567d0`, and the checked-in Maven wrapper.
The provided runtime CA is used normally for proxy trust; no certificate verification is disabled.
The local browser route remains blocked by its sandbox. Rendered acceptance uses the existing CI
browser environment; no sandbox restriction is bypassed.
During a test-list check, npm consumed `--list` instead of forwarding it and began a local test
attempt. It was interrupted immediately; that incomplete attempt is not acceptance evidence.
The direct Playwright CLI's nonexecuting `test --list` then confirmed 46 cases in 16 files.

## Evidence boundaries

Android delivery is a development/debug preview APK. iOS delivery consists of a simulator app and
an unsigned device archive; neither is an Apple-signed installable iPhone/TestFlight release.
Simulator/emulator launch is not physical-device acceptance. Native clients share Web task views
inside system WebViews and have their own connection/back/session lifecycle code.

No model credential was read for this track, and no paid/live provider was called. Fixture task
output is controlled; transport, persistence, browser actions and package builds are real. Public
HTTPS deployment, WAN reachability, background push and signed-store distribution are not inferred
from these checks. Historical passed commits retain their own outcomes and do not count as new
source acceptance.
