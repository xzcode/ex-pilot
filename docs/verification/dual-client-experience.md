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

### Third candidate CI findings

Candidate [`1da6c7a893e139432189ac69d7a666891a3bfdce`](https://github.com/xzcode/ex-pilot/commit/1da6c7a893e139432189ac69d7a666891a3bfdce)
has separate [core](https://github.com/xzcode/ex-pilot/actions/runs/50475453574),
[desktop](https://github.com/xzcode/ex-pilot/actions/runs/50475453600) and
[mobile](https://github.com/xzcode/ex-pilot/actions/runs/50475453604) runs.

- Android compiled the actual application Kotlin and Java sources. Unit-test compilation then
  found `Files.readString` / `writeString` unavailable in the Android compilation API. The fixture
  now uses `readAllBytes` / `write` with explicit UTF-8 and retains all lifecycle assertions.
  Gradle's `--continue` keeps independent diagnostics available after a failure; it still exits
  nonzero and does not bypass any package or emulator gate.
- iOS passed all seven policy tests, both actual Xcode builds, simulator installation and launch,
  process-survival checks, and package identity/architecture verification. The first boot reached
  `Finished` in 4 minutes 52 seconds. Its development and evidence archives were downloaded and
  checked against GitHub's SHA-256 digests and the inner package manifest.
- Visual inspection of those real iOS screenshots found a first-boot system notification covering
  the English header and an incompletely rendered brand region in the Chinese frame. Successful
  process launch therefore does not establish complete visual acceptance. The follow-up screenshot
  gate requires two consecutive frames with the visible large brand title, localized page title
  and action, and no observed system banner. Original early frames and recognition reports remain
  diagnostic evidence, and a failure still blocks successful package publication.
- The [Windows core job](https://github.com/xzcode/ex-pilot/actions/runs/50475453574/job/155745852301)
  exposed a task-admission check using the stricter file-inspection entry point, whose file-identity
  requirement is unavailable on Windows JDK 21. The fix extracts the existing local execution
  grant checks and reuses them for remote preflight and dispatch admission, including current exact
  authorization, canonical/protected paths and managed-worktree readiness. The dispatch lock,
  interrupted-workspace guard and file API's fail-closed identity checks remain intact. Fourteen
  focused submission, execution-lifecycle and file-authorization cases pass after the correction,
  including missing/mismatched grants, a newly protected directory and revocation during admission.
  Windows acceptance still requires the next source's real job.
- Linux completed the real browser suite: 41 passed, four failed and one serial-dependent case did
  not run. The trace showed the navigation helper reading an absent sidebar before asynchronous
  entry loading, then closing the newly mounted, already-open pane. The helper now waits for its
  real control before reading `aria-expanded`; visibility assertions remain required. The About
  check now expects the actual schema 15. The remote lost-response fixture waits for the real
  receipt-check button to become enabled before inspecting the captured response, rather than
  treating the earlier pending banner as proof that the POST has completed. No fixed sleep,
  retry, timeout increase or production request bypass was added.
- Successful finder screenshots exposed a separate visual defect: the application status-bar CSS
  also constrained nested dialog footers to 25 pixels and clipped their hints. The selector now
  applies only to the application's own footer. Both desktop and mobile finder checks require
  the complete hint area to fit without internal overflow. The mobile task composer was also
  visually inspected at 390 × 448; its input and send action were fully visible.

This candidate's individual successes do not replace the subsequent complete source gate.

### Fourth candidate CI findings

Candidate [`7e24b0502cc13ba9db2e05b8256c9149940b5215`](https://github.com/xzcode/ex-pilot/commit/7e24b0502cc13ba9db2e05b8256c9149940b5215)
has [core](https://github.com/xzcode/ex-pilot/actions/runs/50477580549),
[desktop](https://github.com/xzcode/ex-pilot/actions/runs/50477580677) and
[mobile](https://github.com/xzcode/ex-pilot/actions/runs/50477580505) evidence.

- The complete browser run passed 45 of 46 cases. Both real-HTTPS remote flows and all seven
  client-state cases passed, including task creation, reviewed follow-up, original conversation
  text on another device, unknown-outcome recovery and the short mobile viewport. Sidebar
  navigation and both finder hint-layout checks also passed. The remaining About-theme loop
  still expected schema 14 at a second location; it is corrected to 15, and the browser test tree
  was searched for other stale schema expectations.
- Visual review confirmed the finder hints are fully visible. The remote screenshots exposed
  inherited column layout in the search label and compact toolbar; the follow-up explicitly
  preserves their intended horizontal layout and checks the actual element geometry.
- Android passed all seven unit tests and generated the actual APK. Lint rejected the legacy
  back-press override under the current target SDK. The follow-up uses AndroidX
  `OnBackPressedDispatcher` with the existing navigation/cancel behavior and retains lint.
  The exact Google Maven Activity 1.13.0 AAR declares compile SDK 36, extension 0, minimum AGP
  8.9.1 and minimum Android API 23, compatible with this project's 36 / 8.13.2 / 26 settings.
  Resolved runtime archive licenses and repository legal files are retained with the packages.
- iOS compiled the Vision checker and passed its English two-frame visual gate. The Chinese
  gate failed after 18 frames. Direct inspection of the late original frame showed the complete
  brand image and title: the mixed-language recognizer returned the exact `EX Pilot` text with
  confidence 0.5 against a 0.6 requirement. The earlier inference of a persistent application
  rendering defect was incorrect. The follow-up recognizes the fixed Latin brand in a separate
  English request while retaining Chinese recognition for localized controls. Confidence,
  location/size, consecutive-frame and time requirements remain unchanged; both raw OCR results
  are retained. The failed job is not retroactively counted as passed.

All four desktop jobs passed at this candidate's own source. The Windows core job also passed its
complete Java stage after the authorization repair; remaining in-progress core stages are not
counted as complete successes if canceled by the follow-up. The subsequent complete candidate
retains its own results; these outcomes are not substituted for later source acceptance.

### Fifth candidate and isolated native follow-up

Candidate [`a163e2243aeb2e9fe2287007093f4c242f7edc0a`](https://github.com/xzcode/ex-pilot/commit/a163e2243aeb2e9fe2287007093f4c242f7edc0a)
has [core](https://github.com/xzcode/ex-pilot/actions/runs/50478994300),
[desktop](https://github.com/xzcode/ex-pilot/actions/runs/50478994274) and
[mobile](https://github.com/xzcode/ex-pilot/actions/runs/50478994297) evidence.

All four desktop jobs completed successfully. Linux passed 488 Java tests without failures,
errors or skips, and 45 of 46 browser cases. Eleven successful remote, finder and About screenshots
were inspected, including the corrected search/header geometry and complete short-screen composer.
The remaining image-copy case never sent a task POST. Its trace shows the native attachment dialog
already closed while its queued close event had not yet unmounted the Vue component. Source review
found that the late unmount unconditionally restores the attachment button's focus, which can
interrupt the overlapping composer shortcut. The trace does not itself record focus events.
The shared focus helper now restores the opener only while focus still belongs to the dialog or
has fallen to the document body. A newer focus choice is preserved. The existing real-browser
image-copy flow deterministically exercises that close/unmount interval and checks composer focus,
zero tasks before the explicit shortcut, one task afterwards and the unchanged original/copy bytes.
No shortcut replay, extra wait, larger timeout or submission-authority change was added.

Android passed compilation, all seven unit tests, lint, runtime archive export, actual APK identity,
signature and retained-license verification. The emulator installed and opened the app, but the
HTTP-address rejection presentation check timed out. The original smoke captured only its initial
screen, so that failure alone cannot establish whether input, tapping or error-window observation
caused the missing message. The follow-up uses Android's all-windows hierarchy dump, validates the
actual input values and retains each stage plus the final failure screen/tree. HTTP rejection,
absence of a WebView and the app process check remain mandatory.

The actual initial Android screenshot also showed low-contrast system icons and a plain ungrouped
connection form. The native page now has explicit light/dark palettes, brand-colored actions,
rounded cards and fields, and persistent accessible inline validation while preserving the original
parser and `setError`. Native theme changes update existing views and leave the WebView intact.

Native follow-ups can run on the owned `mobile-acceptance/**` branch with the complete existing
mobile workflow. This lets the current master Web/core/desktop runs finish while native fixes are
verified. A successfully verified native commit is then promoted unchanged to master for the final
core and desktop gates; branch results never substitute a different source's code.

The first isolated source [`c8d1ddf83e21aa38c6484b1a91be945f7dfaae5b`](https://github.com/xzcode/ex-pilot/commit/c8d1ddf83e21aa38c6484b1a91be945f7dfaae5b)
passed Android compilation and seven tests, but lint rejected two duplicate navigation-icon XML
attributes because those attributes require API 27 while the app supports API 26. Removing only
those two items leaves the API-26-compatible `WindowInsetsControllerCompat` appearance setting
in place. Minimum/target SDK, lint and all emulator assertions remain unchanged.

The subsequent isolated source [`7661a64d5569e67e2b78ee4e7bb2946c9ddc7e3d`](https://github.com/xzcode/ex-pilot/commit/7661a64d5569e67e2b78ee4e7bb2946c9ddc7e3d)
passed the complete Android job in [run 50480329155](https://github.com/xzcode/ex-pilot/actions/runs/50480329155):
build, seven policy tests, lint, actual package identity/signature and emulator installation/input/
HTTP-refusal checks. Original screenshots show the rounded native form and persistent inline error;
the earliest capture has low-contrast status icons that resolve in later captures. The final
follow-up reapplies the existing system-bar appearance when the attached window gains focus,
without rebuilding views or touching the Web session. The smoke also leaves the address field
using a real tap and verifies that the inline error and original inputs remain visible, retaining
both the original native error-popup image and a separate unobscured error image.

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
