# Web and native mobile client verification

Recorded: 2026-12-19 (Asia/Shanghai).

## Source and scope

Baseline: [`f63c84d13f7a08bc5996d8f4c24a347e15a57065`](https://github.com/xzcode/ex-pilot/commit/f63c84d13f7a08bc5996d8f4c24a347e15a57065).
First implementation candidate:
[`acfb98ec69f6ddbd2a7d86126f18a467a0a5a773`](https://github.com/xzcode/ex-pilot/commit/acfb98ec69f6ddbd2a7d86126f18a467a0a5a773).
Final accepted implementation and embedded package source:
[`e0e4208d5b2e3d517c9a94a834d58296cc319995`](https://github.com/xzcode/ex-pilot/commit/e0e4208d5b2e3d517c9a94a834d58296cc319995).
All three independent push-to-master workflows completed successfully on attempt 1 for this exact
source. Their ten required jobs passed; subsequent documentation-only commits do not change the
accepted package source or represent another application build.

| Workflow | Final result | Required jobs |
| --- | --- | ---: |
| [Core and Web 50481161629](https://github.com/xzcode/ex-pilot/actions/runs/50481161629) | `completed / success` | 4/4 |
| [Desktop 50481161617](https://github.com/xzcode/ex-pilot/actions/runs/50481161617) | `completed / success` | 4/4 |
| [Mobile 50481161671](https://github.com/xzcode/ex-pilot/actions/runs/50481161671) | `completed / success` | 2/2 |

This is scoped implementation and development-package acceptance. Android has an installable
debug-signed preview APK; iOS has a Simulator app and an unsigned device archive. Public hosting,
physical-phone task execution and signed-store distribution retain the separate boundaries below.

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
| Full Java 21 Maven `clean verify` | Final source: 12 modules, 92 suites per platform; Linux 488 passed, each Mac 429 passed / 59 skipped, Windows 425 passed / 63 skipped; zero failures/errors |
| Local packaged smoke scripts | Passed: foundation 5 groups, M1 6, M2 7 and M9 10; 28 total, all exit 0 |
| Complete real-browser HTTPS suite and screenshot review | Final source `e0e4208d`: all 46 cases passed and 11 screenshots individually reviewed |
| Four-platform core/package checks | Final source `e0e4208d`: all four jobs passed; 15 packaged scripts per platform, Linux 119 groups, each Mac and Windows 85 groups |
| Four-platform desktop native checks | Final source `e0e4208d`: Linux x64, Windows x64, macOS ARM64 and macOS Intel all passed |
| Android policy tests, lint, APK verification and emulator launch | Final source `e0e4208d`: all seven tests, lint, APK checks and actual emulator interaction passed |
| iOS policy tests, simulator app, unsigned device archive and simulator launch | Final source `e0e4208d`: all seven tests, both builds and actual English/Chinese iPhone simulator launches passed |

The first complete local Java run stopped at a migration-history assertion: it expected version 15
where the preserved version-14 row correctly remained. The assertion was corrected to inspect both
14 and 15 in sequence. The next complete run passed; the final complete run after the display-chain
repair produced 487 tests with zero failures, errors or skips. The later final CI source contains
488 tests, including the Windows workspace-admission regression. These local and final CI results
retain their own source identities; no subset passes were combined into an acceptance result.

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

## Final four-platform core acceptance

All four core jobs in the final workflow completed successfully at the accepted source. Each
reported 92 JUnit suites and 488 total cases, with platform-specific skips recorded separately.

| Platform | Passed | Skipped | Failures / errors | Packaged scripts / reported groups |
| --- | ---: | ---: | --- | --- |
| [Linux x64](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/job/155763374229) | 488 | 0 | 0 / 0 | 15 / 119 |
| [macOS ARM64](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/job/155763374115) | 429 | 59 | 0 / 0 | 15 / 85 |
| [macOS Intel](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/job/155763374306) | 429 | 59 | 0 / 0 | 15 / 85 |
| [Windows x64](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/job/155763374317) | 425 | 63 | 0 / 0 | 15 / 85 |

`RemoteTaskSubmissionTest` passed all seven cases without skips on each platform. In particular,
the final Windows job completed both Java verification and the packaged-process checks after the
workspace-admission correction. Earlier canceled Windows jobs are not substituted for this result.

For each Mac and Windows job, the reported groups for Foundation, M1, M2, M4, M5, M6, M7, M8,
M9, M10, M11, M12, M14, M15 and M16 were respectively
**5 / 6 / 7 / 1 / 2 / 1 / 5 / 6 / 10 / 10 / 6 / 9 / 4 / 4 / 9**, totaling 85.
These groups include explicit refusals for unsupported platform capabilities. Refusal checks and
skipped tests do not establish native execution or live-provider acceptance.

### Non-Linux core evidence artifacts

The names, sizes, digests and exact workflow `head_sha` below were checked against GitHub metadata.
Test and packaged-process outcomes were read from the complete successful CI job logs. These
non-Linux archives were not separately downloaded and rehashed locally.

| Platform / artifact | Bytes | GitHub outer ZIP SHA-256 |
| --- | ---: | --- |
| [macOS ARM64 — 17308045318](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/artifacts/17308045318) | 373,490 | `9b5f0300cc266a914ef055845f945194b6c75ae3cba39b69ca05235d51104aea` |
| [macOS Intel — 17307458166](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/artifacts/17307458166) | 373,224 | `d8354d594c79d7ae7b62d6176a1719a80b10ff8c9ee7c74a557ba42e927867dd` |
| [Windows x64 — 17307842834](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/artifacts/17307842834) | 419,275 | `24e7cc0608253644cba616c4e97311f42ce3c9f30d0d97a5256bf9709a64bc9e` |

Artifact names are `ex-pilot-m17-workspace-evidence-macos-latest`,
`ex-pilot-m17-workspace-evidence-macos-15-intel` and
`ex-pilot-m17-workspace-evidence-windows-latest`, respectively. Their recorded retention ends on
2026-12-26. Linux evidence has the separate local integrity and rendered review recorded below.

## Final Linux and Web Acceptance

### Result and source identity

**PASS for the Linux core and Web acceptance scope at source `e0e4208d5b2e3d517c9a94a834d58296cc319995`.** The final Linux job completed successfully, its evidence archive was downloaded and verified locally against GitHub's SHA-256 digest, and all 11 final-source screenshots from this source were opened and visually reviewed.

| Evidence | Recorded value |
| --- | --- |
| Source commit | [`e0e4208d5b2e3d517c9a94a834d58296cc319995`](https://github.com/xzcode/ex-pilot/commit/e0e4208d5b2e3d517c9a94a834d58296cc319995) |
| Source branch | `master` |
| Core workflow | [Run 50481161629](https://github.com/xzcode/ex-pilot/actions/runs/50481161629) |
| Linux job | [Java 21 / ubuntu-24.04, job 155763374229](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/job/155763374229) |
| Final job state | `completed / success` |
| Java result | 92 suites; **488 tests, 0 failures, 0 errors, 0 skipped** |
| Browser result | **46/46 passed**, 3.4 minutes; no failed, skipped, or unrun browser cases |
| Packaged application result | **15 suites passed; 119 reported groups** |
| Vue build and evidence/JAR uploads | Successful |
| Visual review | **11/11 final-source screenshots reviewed** |

The Java totals were calculated from the downloaded `TEST-*.xml` reports. Browser totals and individual case outcomes were checked in the complete Linux job log. The platform-conditional Windows steps were correctly skipped by this Linux job; those conditional steps are distinct from skipped tests, of which the Java and browser reports contain none.

### Browser acceptance and the observed focus regression

The original large-image case, `tests/image-input.spec.ts:102`, passed in **3.7 seconds**. Its final-source regression uses the real attachment dialog's Close button, places focus on the composer synchronously after native dialog closure, waits for the dialog to unmount, and verifies that the composer retains focus. The original `Control+Enter` submission, successful run state, prepared-copy attachment binding, and original-file SHA checks remain in place. The test also verifies zero tasks before submission and exactly one task afterward. The existing success timeout was not increased.

Both remote-access cases passed against the actual independent HTTPS listener, including scoped roles, approval/cancellation, revocation, durable replay, explicit task-creation capability, uncertain-submission receipt reads without automatic replay, reviewed follow-up context, and original user-text display across devices. All seven pure remote-client boundary cases passed. Workspace Finder navigation and draft preservation, the four About themes, and the Chinese mobile About case also passed.

### Packaged smoke results

Every row below was checked against both the complete job log and the suite's downloaded JSON report. M4, M5, and M6 use `report.json`; the other suites use `result.json`. All reports record `PASSED` or `success: true`.

| Script | Passed groups |
| --- | ---: |
| `scripts/smoke.py` | 5 |
| `scripts/m1-smoke.py` | 6 |
| `scripts/m2-smoke.py` | 7 |
| `scripts/m4-smoke.py` | 8 |
| `scripts/m5-smoke.py` | 8 |
| `scripts/m6-smoke.py` | 10 |
| `scripts/m7-smoke.py` | 6 |
| `scripts/m8-smoke.py` | 8 |
| `scripts/m9-smoke.py` | 10 |
| `scripts/m10-smoke.py` | 10 |
| `scripts/m11-smoke.py` | 6 |
| `scripts/m12-smoke.py` | 9 |
| `scripts/m14-smoke.py` | 8 |
| `scripts/m15-smoke.py` | 9 |
| `scripts/m16-smoke.py` | 9 |
| **Total: 15 suites** | **119** |

These are the scripts' own reported groups, not 119 additional JUnit tests. M11's 18 three-adapter contract scenarios belong to its existing evaluation group and are **not counted again** in the total.

### Screenshot review

All images below are original, unmodified PNG files from the verified final-source artifact. Each was opened for review; earlier-source screenshots were not substituted.

The paths are relative to the extracted `apps/web/test-results/` directory. Directory keys used in the table:

- **Remote:** `remote-access-a-granted-mo-ff61d-rsation-text-across-devices/`
- **Finder:** `workspace-workspace-finder-e8ae4--deciding-or-losing-a-draft/`
- **About:** `quality-local-product-info-6a543-r-themes-and-Chinese-mobile/`

| Directory | Original image | Review outcome |
| --- | --- | --- |
| Remote | `dual-client-mobile-composer-short-en.png` | At 390 × 448, the compact brand and tools share a row; the instruction field, Start task button, and bottom navigation remain visible and reachable. |
| Remote | `dual-client-mobile-conversation-en.png` | The original follow-up text, completed task state, assistant result, and bottom navigation render without overlap. |
| Remote | `dual-client-mobile-tasks-zh.png` | Chinese controls, project/session selection, task filters, and bottom navigation fit; the search icon and text field remain on the same row. |
| Remote | `dual-client-web-conversation-en.png` | Desktop task navigation and conversation panes render correctly; the user prompt remains readable across devices. |
| Finder | `workspace-finder-desktop.png` | Search, matching task, and keyboard-help footer are fully displayed; the previous footer clipping is absent. |
| Finder | `workspace-finder-mobile.png` | The mobile dialog fits the viewport with readable results, a visible close control, and an intact footer. |
| About | `m11-about-en-black.png` | Black theme renders correctly with data format v15 and the final source revision. |
| About | `m11-about-en-gray.png` | Gray theme renders correctly with data format v15 and the final source revision. |
| About | `m11-about-en-soft.png` | Soft theme renders correctly with data format v15 and the final source revision. |
| About | `m11-about-en-white.png` | White theme renders correctly with data format v15 and the final source revision. |
| About | `m11-about-zh-soft-mobile.png` | Chinese mobile content is readable; close, Copy diagnostic summary, and Refresh controls are visible. The body uses its scrollable area, and v15 plus the final revision are correct. |

No new visual obstruction or horizontal overflow was observed in these 11 images. The existing browser geometry assertions also passed.

### Web service development package

The successful Linux job also uploaded the executable Java 21 server, which includes the built Web
assets, and CLI in [artifact 17306878815](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/artifacts/17306878815)
(`ex-pilot-m17-workspace-candidate-java21`, 77,652,109 bytes). Its GitHub-reported outer ZIP SHA-256 is
`44024b96de1760cf0663f46e452dcad04fff51e6fd86daad05e826c9ea25f811`; its `head_sha` matches
the accepted implementation. This additional ZIP was not separately downloaded and rehashed locally.
The packaged process/browser checks above executed the actual server built in that job. The package
does not establish a deployed public URL; reachable HTTPS hosting uses the existing remote-access
configuration and remains a separate deployment outcome.

### Artifact integrity and local evidence

| Item | Value |
| --- | --- |
| GitHub evidence artifact | [17307222887](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/artifacts/17307222887) |
| Artifact name | `ex-pilot-m17-workspace-evidence-ubuntu-24.04` |
| Artifact workflow `head_sha` | `e0e4208d5b2e3d517c9a94a834d58296cc319995` |
| Downloaded ZIP size | **4,481,446 bytes** |
| GitHub SHA-256 | `e62b256ddaca09e7f515850d8744ccde6a3c7efe5ca56e1f58763f3198c651cd` |
| Locally calculated SHA-256 | `e62b256ddaca09e7f515850d8744ccde6a3c7efe5ca56e1f58763f3198c651cd` |
| Integrity result | **Exact match, verified before extraction** |

The verified archive retains the complete job reports, packaged smoke JSON, and original browser
screenshots in their artifact paths. The 11 screenshot names and original directories above identify
the corresponding images without relying on an earlier-source artifact.

### Acceptance boundary

This record establishes the final-source Linux build, actual packaged-process tests, actual local HTTPS/device-session browser flows, controlled protocol/model fixtures, and the reviewed Web/mobile viewport layouts. The reports explicitly identify simulated protocol and loopback-model execution. Those fixture outcomes do not establish live-provider quality, public hosting or WAN availability, production signing, or physical-device acceptance. Independent Android/iOS and other desktop-platform gates must be reported from their own evidence.

No source or test files were changed during this final verification, no acceptance assertions or timeouts were relaxed, and no workflow rerun was triggered. This record preserves the successful final-source result separately from earlier-source failures.

## Final desktop package acceptance

All four jobs in [desktop run 50481161617](https://github.com/xzcode/ex-pilot/actions/runs/50481161617)
completed successfully at source `e0e4208d5b2e3d517c9a94a834d58296cc319995`.

| Platform | Rust tests passed | Bundled M11 / M12 / M14 / M15 / M16 groups | Actual packaged-application result |
| --- | ---: | --- | --- |
| [Linux x64](https://github.com/xzcode/ex-pilot/actions/runs/50481161617/job/155763312157) | 10 | 5 / 4 / 8 / 9 / 9 | Extracted DEB desktopBundle passed; all four native WebView checks passed. |
| [Windows x64](https://github.com/xzcode/ex-pilot/actions/runs/50481161617/job/155763312449) | 11 | 5 / 4 / 4 / 4 / 9 | NSIS installation and installed-application smoke both exited 0. |
| [macOS ARM64](https://github.com/xzcode/ex-pilot/actions/runs/50481161617/job/155763312463) | 10 | 5 / 4 / 4 / 4 / 9 | DMG checksum, mount/install, code seal and installed desktopBundle passed. |
| [macOS Intel](https://github.com/xzcode/ex-pilot/actions/runs/50481161617/job/155763312447) | 10 | 5 / 4 / 4 / 4 / 9 | x64 DMG checksum, mount/install, code seal and installed desktopBundle passed. |

These are the platform-appropriate bundled checks, including explicit unsupported-platform
refusals where applicable. The macOS Gatekeeper assessment remains rejected for the unsigned
development preview; successful code-seal and installed-process checks do not establish Developer ID
signing or notarization. User-machine Dock/window-control acceptance remains separate.

### Desktop artifact identities

The outer ZIP digests below are GitHub artifact metadata, with each artifact
checked against this workflow's exact `head_sha`. The installation results above come from the
actual CI job logs. These large desktop ZIPs were not separately downloaded or rehashed locally.

| Platform | Artifact ID | Bytes | GitHub outer ZIP SHA-256 |
| --- | ---: | ---: | --- |
| Linux x64 | [17306618463](https://github.com/xzcode/ex-pilot/actions/runs/50481161617/artifacts/17306618463) | 123,801,223 | `977dad74e1f20ea42436cfcaa2c1fee4dd7dea7cdfda310cd416c48f42a33b39` |
| Windows x64 | [17307845356](https://github.com/xzcode/ex-pilot/actions/runs/50481161617/artifacts/17307845356) | 115,065,385 | `4d6bbcefc55a121d1295fed8279ce782e8a9be7397d4390c4e3176bc1017e93e` |
| macOS ARM64 | [17307880108](https://github.com/xzcode/ex-pilot/actions/runs/50481161617/artifacts/17307880108) | 122,323,041 | `4f4fcabb4ddcda17644a4475ef345d09e23ec37d1ddb6a877821d2cd77af848d` |
| macOS Intel | [17307642197](https://github.com/xzcode/ex-pilot/actions/runs/50481161617/artifacts/17307642197) | 124,046,545 | `866ce29a304d4b993c6fe3ef00dfad79bbfbf109482887be2c18583043a38400` |

## Final native acceptance (2026-12-19)

Both native jobs concluded **success** for the exact source
[`e0e4208d5b2e3d517c9a94a834d58296cc319995`](https://github.com/xzcode/ex-pilot/commit/e0e4208d5b2e3d517c9a94a834d58296cc319995)
in [Native mobile clients run 50481161671](https://github.com/xzcode/ex-pilot/actions/runs/50481161671).
Android job `155763312742` and iOS job `155763312476` completed every mandatory gate.
The downloaded package manifests and embedded build identities refer to this same source;
historical candidates are not substituted for this acceptance result.

| Area | Actual result |
|---|---|
| Android connection and cookie-origin policies | 7 tests passed; 0 failures, 0 errors and 0 skipped tests. |
| Android build and package checks | Kotlin/Android compilation, lint, APK assembly, configuration-cache storage and runtime-artifact export passed. The actual APK manifest, embedded revision and development signature passed verification. Minimum API is 26; target API is 36. |
| Android emulator interaction | The APK was installed and launched. The smoke verified both entered values, tapped Save and connect, observed HTTP-address rejection before any WebView appeared, and checked that the application remained running. A real tap moved focus away from the address; the inline error and original input values remained visible. |
| iOS connection and cookie-origin policies | 7 tests passed with no failures. |
| iOS builds | The actual Simulator app and unsigned device archive compiled successfully. Both have a minimum OS of 16.4; Simulator architectures are `x86_64` and `arm64`, and the device archive is `arm64`. |
| iOS simulator interaction | The app was installed and launched on an owned iPhone 17 Pro simulator running iOS 26.5. English and Simplified Chinese launches remained running and each produced two consecutive frames passing all visibility checks: large brand title, localized page title, localized connection action and absence of the observed system startup banner. |
| Downloaded artifact integrity | All four outer ZIP SHA-256 values matched GitHub artifact metadata. Inner package sizes and hashes matched their manifests; iOS screenshot hashes matched the smoke result. Both copies of the project `LICENSE` and `NOTICE` matched the repository originals byte for byte. Android's runtime inventory contains 29 resolved archives and 8 preserved embedded legal files; the legal-file sizes and hashes were verified. |

Manual review of the original Android `android-connections.png` showed readable startup clock
and battery icons, the brand heading, grouped connection fields and the primary action.
`android-inline-after-blur.png` showed the complete unobscured inline error after the address
lost focus, with the entered name and HTTP address preserved. The original system-error-popup
image and the intermediate UI hierarchies/screenshots are also retained.
The original iOS `ios-connections-en.png` and `ios-connections-zh-Hans.png` showed the complete
brand icon, title, localized content and connection action without the system startup banner.
These are captured simulator/emulator PNGs; they were not cropped, redrawn or otherwise modified.

### Recorded GitHub artifacts

The SHA-256 values below identify the downloaded **outer artifact ZIPs** from this run.

| Artifact | ID | Bytes | SHA-256 |
|---|---:|---:|---|
| `ex-pilot-mobile-android-preview` | [17307501228](https://github.com/xzcode/ex-pilot/actions/runs/50481161671/artifacts/17307501228) | 2,718,956 | `55c7d8775d6c3260adf440ab4cd6f26056f6fdee2b3c2b02fbed233765df42bf` |
| `ex-pilot-mobile-android-evidence` | [17307685250](https://github.com/xzcode/ex-pilot/actions/runs/50481161671/artifacts/17307685250) | 1,173,807 | `760dd116c25020a6c39dad38f07dc52e97c219287962f3a873d35d43e969ed30` |
| `ex-pilot-mobile-ios-development` | [17307422314](https://github.com/xzcode/ex-pilot/actions/runs/50481161671/artifacts/17307422314) | 6,580,830 | `75dcb0095656581dea3f713bf04e9b0980fbc35708efb9e124ea617d372533e2` |
| `ex-pilot-mobile-ios-evidence` | [17307183439](https://github.com/xzcode/ex-pilot/actions/runs/50481161671/artifacts/17307183439) | 1,422,483 | `5cda02cce1db7868f2a767cc5572a1a9a00997b630979106eb4f2ddb027c10da` |

### Inner application packages

The following files are inside the corresponding successful Android preview or iOS development
artifact. Their hashes differ from the outer artifact ZIP hashes above.

| File | Bytes | SHA-256 |
|---|---:|---|
| `EX-Pilot-Mobile-0.1.0-preview.1-android-debug.apk` | 2,753,007 | `bd54e70239c33600c1aefb05e147fe4ab05e673300c2f55589ced8e5124b3524` |
| `EX-Pilot-Mobile-0.1.0-preview.1-ios-simulator.zip` | 3,117,164 | `fd661444ceca7d589e8c41765af04b8458300d1c3e7e81ac60884f8182080a0a` |
| `EX-Pilot-Mobile-0.1.0-preview.1-ios-device-unsigned.xcarchive.zip` | 3,464,239 | `54e72f0f280db9c42cb8661766b544e7618cf86c163dc094c85b682c917fc1d4` |

Both successful package artifacts include `manifest.json`, `mobile-client.md`, and the original
project `LICENSE` and `NOTICE`. Android additionally includes `third-party-notices/manifest.json`
and the original embedded license/notice files found in its actual resolved runtime AAR/JAR
archives, with archive-entry provenance, sizes and hashes. The runtime legal manifest SHA-256 is
`b5d4746adbdb7fa29b2082e1028868c3e0bfd2f145cad2dc97ca84dba64d6536`.
This matches the outer-artifact legal-file description in `docs/mobile-client.md`.

### Signing and acceptance boundaries

Android delivery is a development/debug-signed preview APK. iOS delivery consists of a Simulator
app and a device archive built with `CODE_SIGNING_ALLOWED=NO`; the device archive is unsigned
and is not an installable signed IPA or a TestFlight upload. Both package manifests record
`publicStoreRelease: false` and `physicalDeviceAcceptance: "NOT_RUN"`.

Both native smoke results explicitly record `physicalDevice: "NOT_RUN"`,
`liveProvider: "NOT_RUN"` and `remoteAuthenticatedTask: "NOT_RUN"`.
This native acceptance covers real compilation, package identity, simulator/emulator installation
and launch, connection-page interaction, policy tests and captured UI evidence. It does not
establish physical-phone acceptance, a native-container authenticated phone-to-server task flow,
a live model-provider call, WAN reachability or signed-store distribution. The HTTPS Web/browser
task-flow evidence remains a separate result.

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
