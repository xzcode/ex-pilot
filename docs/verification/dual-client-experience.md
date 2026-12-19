# Web and native mobile client verification

Recorded: 2026-12-19 (Asia/Shanghai).

## Source and scope

Baseline: [`f63c84d13f7a08bc5996d8f4c24a347e15a57065`](https://github.com/xzcode/ex-pilot/commit/f63c84d13f7a08bc5996d8f4c24a347e15a57065).
The final implementation commit and its CI runs are recorded below after observing their outcomes.
Until that record is complete, this document is an implementation verification log, not a passed
release or mobile-distribution claim.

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
| TypeScript and production Web build | Passed during integration; final source pending |
| Full Java 21 Maven `clean verify` | Running during integration |
| Packaged smoke scripts | Pending final package |
| Complete real-browser HTTPS suite and screenshot review | Pending source CI |
| Four-platform core/package checks | Pending source CI |
| Four-platform desktop native checks | Pending source CI |
| Android policy tests, lint, APK verification and emulator launch | Pending source CI |
| iOS policy tests, simulator app, unsigned device archive and simulator launch | Pending source CI |

The fresh local workspace initially lacked a JDK/compiler. The restored toolchain uses the matching
signed Debian `openjdk-21-jdk-headless` package, version `21.0.13.1+2-1~deb13u1`, SHA-256
`25eb699c7897c0cd4c03460723c0e7d0b5a0faeb762628fce069bc452c1567d0`, and the checked-in Maven wrapper.
The provided runtime CA is used normally for proxy trust; no certificate verification is disabled.
The local browser route remains blocked by its sandbox. Rendered acceptance uses the existing CI
browser environment; no sandbox restriction is bypassed.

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
