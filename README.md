# EX Pilot

> Formerly Execvori EX. The repository moved in place to xzcode/ex-pilot; application identity, CLI and data paths are unchanged.

<img src="assets/ex-brand/icon.png" width="80" height="80" alt="EX Pilot logo" />

**AI Agent Control & Execution Platform**

*From Intelligence to Execution.*

[简体中文](README.zh-CN.md) · [Development guide](docs/development.md) · [Architecture](docs/architecture.md) · [Roadmap](docs/roadmap.md)

EX Pilot is a local-first platform for running and coordinating AI agents across projects and execution environments. Its long-term direction combines adapters for existing agent runtimes with an independently developed harness.

The optional **EX Agent** runtime connects to the standalone Rust engine through its authenticated
JSON API v1. Enable it in host configuration, then select EX Agent in the conversation workspace.
It preserves exact tool approvals, durable event cursors and paused ownership when service outcomes
are unknown. See the [EX Agent integration guide](docs/ex-agent-integration.md) for setup and scope.

The [naming transition](docs/branding.md) covers the current EX Pilot display text, repository links
and standardized desktop download names. The [branding verification record](docs/verification/branding.md)
tracks the follow-up source separately from the original M12 acceptance below. Existing installation
identifiers and data paths remain compatible; internal installer names may still use Execvori EX.

## Web, Android and iOS task clients

The Web workspace adds Command/Ctrl+K navigation and task search/status filters. The remote client
provides task, conversation, result and activity views with a dedicated phone layout. A locally
issued OPERATOR invitation can explicitly enable `allowTaskCreation` for starting work in existing,
authorized project sessions and following up an eligible conversation after context review. Existing
VIEWER/OPERATOR devices keep their previous authority unless a new invitation grants that capability.

Independent Android Kotlin and iOS SwiftUI application projects provide native connection management,
HTTPS trust/navigation boundaries and lifecycle handling around the shared task client. See the
[Web/mobile experience guide](docs/dual-client-experience.md), [native mobile build guide](docs/mobile-client.md)
and [verification record](docs/verification/dual-client-experience.md).

Accepted implementation source is
[`e0e4208d`](https://github.com/xzcode/ex-pilot/commit/e0e4208d5b2e3d517c9a94a834d58296cc319995).
All ten required core, desktop and mobile CI jobs passed on that source. The Linux gate passed
488 Java tests and all 46 browser cases; 11 Web screenshots were reviewed. Android and iOS each
passed seven policy tests plus actual emulator/simulator installation and launch checks.

Development downloads: [Java 21 server with Web client](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/artifacts/17306878815),
[Android preview APK](https://github.com/xzcode/ex-pilot/actions/runs/50481161671/artifacts/17307501228),
[iOS development packages](https://github.com/xzcode/ex-pilot/actions/runs/50481161671/artifacts/17307422314),
and [four-platform desktop packages](https://github.com/xzcode/ex-pilot/actions/runs/50481161617).
Mobile version is **0.1.0-preview.1**. Android is debug-signed; iOS includes a Simulator app and an
unsigned device archive requiring signing for physical-phone installation. These are retained CI
artifacts, not a stable/store release. Physical-device task acceptance and public HTTPS deployment
remain separate outcomes.

## Interface and interaction refresh

The shared workspace now uses clearer typography, consistent cards and controls, stronger active
navigation, and coordinated pure-black, gray, white and soft-white themes. Conversation and file
review have direct project shortcuts. The composer separates Agent selection, input tools and
submission; its text area grows with the draft. A visible approval notice leads to the exact
request without deciding it.

Agent settings add local search, keyboard tab navigation and a focused editor. Dialogs keep keyboard
focus inside the active sheet and restore it on close while preserving any newer user focus choice.
Chat supports message, code and tool-output copying plus explicit code wrapping. The remote
supervision page has a reviewed pairing-code reveal control and mobile shortcuts between task lists
and details. Startup, workspace files,
workflow, engineering, memory, Worker, access and team pages share the same visual language.

EX Agent's model connection remains host-configured; its picker identifies the service binding
instead of implying browser-side model configuration. See the [interface guide](docs/interface-refresh.md)
and [verification record](docs/verification/interface-refresh.md) for scope and actual acceptance.

## Current M17: first workspace UI slice

M17's first workspace slice is merged through [PR #22](https://github.com/xzcode/ex-pilot/pull/22),
and **its scoped account-independent acceptance gates have passed**. It reorganizes the existing local console into
project/session navigation, a conversation workspace and an optional execution inspector. Session
tabs retain drafts and reading position within the current page; the side panes can be resized.
Workflows, engineering delivery, context and memory have dedicated entries, while settings groups
appearance, providers/models, Workers, remote access and teams. Chat adds clearer execution states,
tool output, message/code copying and code wrapping, with English/Chinese and the existing four themes.

Open the top-right **Settings → Agent workbench** to configure **Providers, Models and Agent
templates**. Select a saved configuration when creating a session; existing sessions keep their
original model binding. See the [workspace guide](docs/m17-workspace.md).

The macOS icon export removes the extra inset around the existing brand artwork. The native
window hides its title text while retaining the system title-bar drag surface and window buttons.
Actual Dock appearance, title-bar interaction and Gatekeeper behavior still need acceptance on the user's Mac.

The first-slice acceptance below retains its historical scope, **not completion of M17.1–M17.10**.
Subsequent workspace increments provide scoped file browsing, guarded text editing, Git revision
comparison, session attachments and explicitly reviewed document/image input. An interactive PTY
terminal remains open. Output files are recorded task artifacts, while the activity view displays
execution events. See the [workspace guide](docs/m17-workspace.md),
[attachment guide](docs/m17-attachment-storage.md) and [roadmap](docs/roadmap.md).

The accepted first-slice package source and embedded revision are
[`e3042df5be723540256df40cb693120043c8341d`](https://github.com/xzcode/ex-pilot/commit/e3042df5be723540256df40cb693120043c8341d).
Its independent [core/browser](https://github.com/xzcode/ex-pilot/actions/runs/47276601671) and
[native-package](https://github.com/xzcode/ex-pilot/actions/runs/47276601882) push-to-master runs both
passed on attempt 1, with fresh executions on Linux x64, Windows x64, macOS ARM64 and macOS Intel.
All 28 Linux browser cases passed (25 rendered page flows and three client-state checks), and
seven final-source CI screenshots were individually inspected.
The earlier `0321ad3…` candidate was not accepted after a browser navigation assertion read
retained hidden task details. The correction and original failure remain in
[M17 verification](docs/verification/m17.md). The verified
[v0.17.0-preview.1 draft](https://github.com/xzcode/ex-pilot/releases/tag/untagged-1e3961d4e5dd5edc462c)
was prepared by [workflow 47280175278](https://github.com/xzcode/ex-pilot/actions/runs/47280175278)
on attempt 1. All nine assets are uploaded; the four package SHA-256 values match the accepted
native artifacts. It remains `draft: true`, `prerelease: true`, `published_at: null`; public
publication is still pending.
The current development application/package versions are **0.17.0-SNAPSHOT / 0.17.0**, with
milestone **M17**, schema **15** and native protocol **0.7.0 / checkpoint v3**. The separately
prepared M16 preview.3 retains its original 0.16 source and assets. The
[0.17 preview notes](docs/releases/0.17.0-preview.md) describe this first slice and its open gates.

## Accepted M16: Agent collaboration

M16 adds the complete local collaboration path: an objective produces a model-generated task
plan, eligible selected Agents receive distinct worktrees, the operator reviews the graph, and
the durable scheduler enforces dependencies. Queued nodes can be reassigned; fully stopped failed
attempts can be taken over in fresh worktrees while retaining every earlier attempt and its ownership.

Git integration reviews actual source changes, including uncommitted files, in a separate target
worktree. Private indexes preserve worker files and staging. Actual conflicts block application;
source or target changes invalidate an old review. Durable integration intents retain target
reservations after interruption and require explicit observation and retirement before new work.
The English/Chinese Collaboration view includes history, exact pending-request recovery and mobile
layouts. The accepted M16 versions are **0.16.0-SNAPSHOT / 0.16.0**, database schema **12**.

**M16.1–M16.10 implementation and the scoped account-independent acceptance gates are complete**,
merged through [PR #17](https://github.com/xzcode/ex-pilot/pull/17). Accepted package source and
embedded revision
[`52162094f9443106ed13f7345201e4afbdb4a62a`](https://github.com/xzcode/ex-pilot/commit/52162094f9443106ed13f7345201e4afbdb4a62a)
passes independent master [core](https://github.com/xzcode/ex-pilot/actions/runs/47031510486)
and [native](https://github.com/xzcode/ex-pilot/actions/runs/47031510600) gates, both on attempt 1
with fresh executions on all three platforms:

| Accepted package platform | Java tests passed | Explicit Java skips | Packaged groups passed |
| --- | ---: | ---: | ---: |
| Linux | 438 | 0 | 119 |
| Windows | 381 | 57 | 85 |
| macOS | 383 | 55 | 85 |

All 25 Linux browser-suite cases pass: 22 rendered page flows and three client-state checks.
The two new Collaboration flows cover native tool approvals, real local Git integration,
failed-node takeover, exact submission recovery and stale-review refusal. Six final-master
screenshots were individually inspected, covering four themes, Chinese mobile layout and retained
attempt history. Every platform executes all nine M16 packaged groups and its actual native
package lifecycle; the implementation PR additionally passes 39 preview-tooling contracts.
Native secure-directory model/file execution remains unsupported on the tested Windows/macOS
hosts; their portable collaboration and package lifecycle checks remain separately recorded.

This is development work; historical development-version compatibility is not part of M16.
Current-version persistence, execution ownership and uncertain-effect handling remain enforced.
Runner automation does not establish real-provider quality or acceptance on the user's machine.
The [collaboration guide](docs/agent-collaboration.md) explains the workflow; the
[M16 verification record](docs/verification/m16.md) records exact accepted sources, executed gates,
verified artifacts and retained limitations. Documentation-only closeout preserves the accepted
package source and bundled guide bytes. The channel remains **DEVELOPMENT**; packages are unsigned,
macOS packages are not notarized and updates remain manual.
The M16 implementation closeout did not publish a Release. Later preview preparation is tracked
separately; the historical M13 draft/request/assets retain their original identities.

## Accepted M15: Harness enhancement

M15 extends the Agent workbench with persistent project notes, explicit reviewed context selection,
immutable per-run memory snapshots, visible native request budgets/compaction, durable task plans
and bounded correction of confirmed errors. Notes are selected for each task and never grant tool
permissions. Editing or deleting memory does not retarget recorded execution. Lost submission
responses are recovered with the same durable key and frozen context.

The native harness reports model-owned plan progress separately from independent verification.
Correction uses the existing workspace/approval/budget boundaries, stops repeated failures and
never replays an operation with an unknown outcome. English/Chinese desktop and mobile views
show the selected context, plan, request-budget snapshot and correction status.

The accepted M15 application/package versions were **0.15.0-SNAPSHOT / 0.15.0**, database schema **11**.
Native protocol **0.7.0** uses checkpoint **v3**; earlier v1/v2 images remain historical and are
explicitly incompatible with the new runtime. Finish or safely retire older pending work before
upgrading.

**M15.1–M15.10 implementation and the scoped account-independent acceptance gates are complete**,
merged through [PR #16](https://github.com/xzcode/ex-pilot/pull/16). Accepted package source and
embedded revision
[`ef54843bec34a60892521ee02c01d2bf15ad7e0d`](https://github.com/xzcode/ex-pilot/commit/ef54843bec34a60892521ee02c01d2bf15ad7e0d)
passes independent master [core](https://github.com/xzcode/ex-pilot/actions/runs/47011154195)
and [native](https://github.com/xzcode/ex-pilot/actions/runs/47011154213) gates, both on attempt 1
with fresh executions on all three platforms:

| Accepted package platform | Java tests passed | Explicit Java skips | Packaged groups passed |
| --- | ---: | ---: | ---: |
| Linux | 419 | 0 | 110 |
| Windows | 362 | 57 | 76 |
| macOS | 364 | 55 | 76 |

Final-source acceptance also passes all 23 Linux browser cases (20 rendered page flows and three
client-state checks) and actual three-platform native package lifecycles. The three final-source
Harness screenshots were individually inspected. The implementation PR additionally passes
39 preview-tooling contracts. M15 executes nine packaged groups on supported Linux and four
portable groups on Windows/macOS; native secure-directory model/file execution on the latter
hosts remains explicitly `NOT_RUN_UNSUPPORTED_SECURE_DIRECTORY`.

[M15 verification](docs/verification/m15.md) distinguishes the PR Linux retry from the fresh
master executions and records exact sources, platform coverage, artifact checks and screenshot
review. The [Harness guide](docs/harness-enhancement.md) explains usage and upgrade boundaries.
Documentation-only closeout preserves the accepted package source and bundled guide bytes.

The channel remains **DEVELOPMENT**; packages are unsigned, macOS packages are not notarized and
updates remain manual. Live-provider account acceptance stays separately deferred. No M15 Release
is created; the historical M13 draft, request and assets retain their original identity.

## Accepted M14: Agent workbench

M14 adds a graphical workspace for providers, model configurations and reusable Agent templates.
Configure native API credentials or installed Codex, Claude Code and OpenCode executables once;
saved settings survive restart. Native keys are write-only in the UI and stored in private,
authenticated encrypted files with an application-generated local key.

Successfully completed independent local tasks can continue through a reviewed conversation
transcript and an explicit model selection. Each follow-up creates a fresh linked turn with its
source and context hash; it does not restore a provider's private thread. Existing sessions retain
their original model, policy and price snapshot, while interrupted native execution keeps its
separate checkpoint recovery and retained budgets. Native templates support manual review,
automatic validated local reads and read-only execution with durable approval records. CLI
templates remain ASK-only. Chat renders actual streamed Markdown, code and tool events, with
reported token usage, observed calls/timing and optional snapshot-priced estimates.

Accepted M14 application artifacts are **0.14.0-SNAPSHOT**, Web/desktop packages are **0.14.0**, and
the database schema is **10**. **M14.1–M14.10 implementation and the scoped account-independent
acceptance gates are complete**, integrated through [PR #15](https://github.com/xzcode/ex-pilot/pull/15).
Accepted package source [`d82fb304ee3759c1a2f083ff041abaae816445bd`](https://github.com/xzcode/ex-pilot/commit/d82fb304ee3759c1a2f083ff041abaae816445bd)
passes the independent master [core](https://github.com/xzcode/ex-pilot/actions/runs/46962306937)
and [native](https://github.com/xzcode/ex-pilot/actions/runs/46962307020) gates:

| Platform | Java tests passed | Explicit Java skips | Packaged groups passed |
| --- | ---: | ---: | ---: |
| Linux | 393 | 0 | 101 |
| Windows | 345 | 48 | 72 |
| macOS | 347 | 46 | 72 |

Final-source acceptance also passes all 21 Linux browser cases (18 rendered flows and three
client-state checks) and all three native-package gates. The implementation PR additionally passed
39 unchanged preview-tooling tests. On the tested
Windows and macOS hosts, the native secure-directory execution profile is unsupported: configuration
and restart checks pass, while the omitted native execution cases remain explicit. See
[M14 verification](docs/verification/m14.md) for exact PR/master identities, platform coverage,
corrections and evidence. The [workbench guide](docs/agent-workbench.md) explains configuration,
continuation, credential history and backup.

The channel remains **DEVELOPMENT**; packages are unsigned, macOS packages are not notarized, and
updates remain manual. Live-provider account acceptance remains separately deferred; usage estimates
are not provider bills. This milestone does not publish an M14 Release. The accepted M13 draft below
continues to identify its original 0.12 source and assets.

## Accepted M13: verifiable preview distribution

M3–M12 and the EX Pilot branding follow-up are integrated into `master` through
[PR #12](https://github.com/xzcode/ex-pilot/pull/12), preserving the original commits. PRs #2–#11
are merged. The [integration record](docs/verification/integration.md) distinguishes the original
milestone/branding acceptance, source-tree equality and the separate final-master validation.

M13 provides an offline assembler for verified build artifacts and an explicitly invoked workflow
that prepares a draft prerelease. It binds downloads to their recorded source revision, successful build runs and file
checksums. Those M13 artifacts remain **0.12.0-SNAPSHOT**, Web/native packages remain **0.12.0**,
and the release channel remains **DEVELOPMENT**. Packages are unsigned and macOS packages are
not notarized. **M13's scoped development-preview delivery and draft verification are complete.**
The [preview guide](docs/preview-distribution.md) and [bilingual draft notes](docs/releases/0.12.0-preview.md)
describe the delivered draft; the public-distribution dependency attribution review remains incomplete.

The verified [GitHub draft for v0.12.0-preview.1](https://github.com/xzcode/ex-pilot/releases/tag/untagged-2d96b37c7aa76b9edb33)
contains all eight uploaded assets, including the three platform packages and their verification
metadata. GitHub's reported asset sizes and SHA-256 digests match the validated uploads. Its
observed state is `draft: true`, `prerelease: true`, `published_at: null`; no public Release has
been published.

This follow-up also fixes seven reviewed edge cases: worktree aliases during removal, uncertain
native tool/model outcomes, external-process cancellation during cleanup, staged-only Git overlap
evidence, authentication loss while recovering a submission, optional native tool schemas and
larger configured tool catalogs. Their regression coverage and source-specific acceptance are
tracked in [M13 verification](docs/verification/m13.md).
The implementation and corrections are merged through [PR #13](https://github.com/xzcode/ex-pilot/pull/13)
after successful three-platform PR acceptance. Package source
[`6822015c83722303be7708eac919fb492047745d`](https://github.com/xzcode/ex-pilot/commit/6822015c83722303be7708eac919fb492047745d)
also passes the independent master [core](https://github.com/xzcode/ex-pilot/actions/runs/46906353718)
and [native](https://github.com/xzcode/ex-pilot/actions/runs/46906353714) gates on all three platforms.
The [draft preparation workflow](https://github.com/xzcode/ex-pilot/actions/runs/46916597811)
succeeds on attempt 1 at publisher revision
[`b5889846fe99a7ef25a763e938271950c488cc3c`](https://github.com/xzcode/ex-pilot/commit/b5889846fe99a7ef25a763e938271950c488cc3c),
merged through [PR #14](https://github.com/xzcode/ex-pilot/pull/14). That publisher revision and
later documentation-only revisions record the delivery without changing the selected package
source. Public distribution, signing, notarization, automatic updates and deferred real-provider
acceptance remain separate gates.

## Accepted M12 baseline: teams and commercial-service foundations

M12 adds explicit team ownership of projects and existing Workers, member-scoped device pairing,
version-checked policies, actual run admission/scheduling checks and non-monetary usage reports.
The local administrator remains the deployment owner. Team constraints only apply after explicit
resource assignment, and they cannot enlarge M9 human access or bypass M8 Worker/engineering authority.

Application artifacts are **0.12.0-SNAPSHOT**; Web/native packages are **0.12.0**, with additive
schema 9 and M11's verified pre-migration snapshot. **M12 implementation and all scoped
account-independent acceptance gates are complete.** Accepted source
[5e45bd57](https://github.com/xzcode/ex-pilot/commit/5e45bd57451522d1a28ec7db22d9168f50e172fd)
passes [core CI](https://github.com/xzcode/ex-pilot/actions/runs/46826134793) and
[native package CI](https://github.com/xzcode/ex-pilot/actions/runs/46826134795), both on attempt 1:

| Platform | Java tests passed | Explicit Java skips | Packaged groups passed |
| --- | ---: | ---: | ---: |
| Linux | 355 | 0 | 92 |
| Windows | 314 | 41 | 68 |
| macOS | 315 | 40 | 68 |

All platforms execute the original ten M9 HTTPS groups and nine M12 governance groups. Linux
passes all eighteen browser cases: fifteen rendered flows and three client-state checks. The
English desktop, Chinese mobile and four-theme success screenshots are inspected. Actual native
lifecycles pass for the extracted Linux Debian package, installed Windows NSIS application and
macOS ARM64 application; Linux also passes four real native WebView checks. Bundled M12 executes
its four-group subset, with human HTTPS and a separate Worker exercised by core CI instead.

[PR #11](https://github.com/xzcode/ex-pilot/pull/11) was developed on
`milestone/m12-team-governance`, originally stacked on the accepted M11 documentation HEAD, and
is now merged into `master` through PR #12. Its original documentation closeout left the tested
implementation and packaged guides unchanged; see the [integration record](docs/verification/integration.md).
The [team services guide](docs/team-services.md) explains ownership, pairing, policy, usage and
commercial boundaries; [M12 verification](docs/verification/m12.md) records exact source/checkout
identity, platform coverage, earlier corrections and artifact digests. Hosted provisioning,
external identity, pricing/settlement, real-provider acceptance and public deployment remain
separate integrations. Packages remain unsigned development candidates; no cloud resources,
subscriptions, invoices or payments are created.

## Accepted M11 baseline: quality and productization

M11 adds verified package inventories, matching product/build metadata, bundled offline data
inspection/backup/recovery tools and pre-migration snapshots. Recovery copies remain isolated so
old task queues and device authority cannot be reactivated by restoring a file. Shared appearance
preferences keep complete English/Chinese UI and four themes consistent across panels and tabs;
a local About dialog provides a deliberately redacted support summary. A reusable three-adapter
evaluator separates protocol contracts from independently verified task results.

The M11 baseline used **0.11.0-SNAPSHOT / 0.11.0**. **M11 implementation and all scoped
account-independent acceptance gates are complete.** Accepted source
[8ff15d30](https://github.com/xzcode/ex-pilot/commit/8ff15d30fd1f16384d87c3c3ecc53973d245aa3a)
passes [core CI](https://github.com/xzcode/ex-pilot/actions/runs/46805409032) and
[native package CI](https://github.com/xzcode/ex-pilot/actions/runs/46805408890):

| Platform | Java tests passed | Explicit Java skips | Packaged groups passed |
| --- | ---: | ---: | ---: |
| Linux | 342 | 0 | 83 |
| Windows | 301 | 41 | 59 |
| macOS | 302 | 40 | 59 |

Linux also passes all sixteen browser cases and four native WebView checks. Actual package
lifecycles pass for the extracted Linux Debian package, the installed Windows NSIS application
and the macOS ARM64 application. The M11 fixture evaluator passes eighteen contract cases on
Linux and macOS. Windows passes six executed contract cases, records twelve as
`NOT_RUN_UNSUPPORTED`, and passes two actual session-creation refusal checks for unsupported adapters.
Independent task-verifier results remain separate from protocol-contract results.

[PR #10](https://github.com/xzcode/ex-pilot/pull/10) originally tracked
`milestone/m11-quality-productization` on `milestone/m10-engineering-automation` and is now
merged into `master` through PR #12. Its documentation closeout left the accepted implementation
unchanged; historical CI evidence remains bound to that implementation commit. See [product quality and data protection](docs/product-quality.md)
and [M11 verification](docs/verification/m11.md) for scope, jobs and artifact identities.
Real-provider/account acceptance remains separately deferred. Packages remain unsigned development
candidates, and updates require manual replacement of a complete package. M12 acceptance is described above.

EX Pilot has SQLite-backed projects, sessions, runs, ordered events and approvals, with a local
WebFlux API, CLI, Vue console and Tauri desktop shell. Optional Codex, Claude Code and OpenCode
adapters and the new `native-api` harness share workspace grants, durable events, cancellation and
recovery. The native harness adds direct streaming model HTTP, typed file tools, individually
reviewed named host commands, bounded context compaction and explicit checkpoint continuation.
M6 adds optional local MCP tools, version/SHA-256-pinned Skills and scoped repository instruction
precedence, preserving the durable operation journal and idempotent HTTP/CLI submissions.
**All model runtimes and local extensions are disabled by default.** The deterministic stub and
M4/M5/M6/M7/M8/M9/M10/M11/M12 fixture acceptance need no provider account. Remote execution and human HTTPS access are also disabled by default.
M7 adds durable dependency graphs, bounded parallel tasks in independent managed worktrees,
whole-group cancellation and checksummed Git-overlap/tool-evidence reports.
M8 adds a separate authenticated TLS Worker channel, short-lived enrollment, explicit remote
workspace bindings, durable leases, approval/event/artifact forwarding and conservative reconnect,
revocation and crash recovery. The Worker runs as an independent process with its own local store.

**M8 implementation and all account-independent acceptance gates are complete.** Accepted source
[a70acdbc](https://github.com/xzcode/ex-pilot/commit/a70acdbc1cec26154ff43a2e5e8bc7cbd649b319)
passed Linux/Windows/macOS core CI and actual native desktop package lifecycles, including Linux
browser/native WebView flows, the installed Windows NSIS package and the macOS ARM64 application.
The [M8 record](docs/verification/m8.md) identifies the exact source, successful jobs and coverage.
These checks use trusted Workers and same-host TLS/loopback-model fixtures; they do not establish
WAN availability or real-provider quality. Packages remain unsigned development candidates.
M9 adds a separate human HTTPS console, local one-use device pairing, explicit project/role grants,
revocable sessions and responsive mobile supervision of approvals, cancellation, events and text
artifacts. It preserves the local management and Worker credential boundaries.

**M9 implementation and all scoped account-independent acceptance gates are complete.** Accepted
source [3bbf2cfa](https://github.com/xzcode/ex-pilot/commit/3bbf2cfa2559f54f82c3e7286dd717941e93ea4e)
passes Linux/Windows/macOS core CI and actual native package lifecycles. Linux passes 317 Java
tests, 67 packaged groups and all eight browser flows plus three client-state checks; Windows
passes 276 Java tests with 41 explicit skips, macOS 277 with 40, and both pass 43 packaged groups.
All three platforms execute the ten M9 HTTPS groups. The [M9 verification record](docs/verification/m9.md)
retains exact source/tree equality, actual jobs, artifacts, fixture corrections and the macOS
runner retries. [PR #8](https://github.com/xzcode/ex-pilot/pull/8), originally stacked on M8,
is now merged into `master` through PR #12.
M10 engineering automation is implemented below. M9's accepted mobile scope was responsive Web;
the current native-client track is described above. Public WAN deployment and live-provider
acceptance remain separate.

M10 adds an opt-in host catalog of fixed **build → test → review** pipelines, immutable execution
plans, append-only human reviews and revision-checked milestone acceptance. Separate Git commit,
exact-SHA push, CI and deployment actions consume a reviewed source and require fresh local
approval. Unknown effects retain their operation intent and workspace guard; they are never
automatically replayed. M9 human roles do not gain engineering mutation authority.

**M10 implementation and all scoped account-independent acceptance gates are complete.** Accepted
source [39a6876f](https://github.com/xzcode/ex-pilot/commit/39a6876f2a491bc913d2d6d1c3cb559946376fb4)
passes final-source three-platform core CI and actual native package lifecycles. Linux passes 334
Java tests, 77 packaged groups and nine browser flows plus three client-state checks; Windows
passes 293 Java tests with 41 explicit skips, macOS 294 with 40, and both pass 53 packaged groups.
Every platform passes all ten M10 groups. English desktop and Chinese mobile success screenshots
are visually inspected. [PR #9](https://github.com/xzcode/ex-pilot/pull/9), originally stacked
on the final M9 source, is now merged into `master` through PR #12. The [engineering guide](docs/engineering-automation.md) explains
configuration, source binding and reconciliation; [M10 verification](docs/verification/m10.md)
records exact source/tree equality, actual jobs, artifacts and earlier corrections. Product
CI/deployment fixtures establish adapter behavior; live account workflows and completed deployments
remain separate gates. M11 quality and productization is described above.

| Implemented | Later milestones |
| --- | --- |
| Explicit team/project/Worker ownership, scoped members, enforced policy and observed usage | Hosted provisioning, external identity and paid settlement |
| Verified complete packages, local diagnostics, offline snapshots and isolated recovery copies | Signed distribution, automatic updates and reviewed recovery activation |
| Durable projects, sessions, runs, approvals, artifacts and idempotent submissions | Live-provider task-level evaluations |
| Native model API, typed tool loop, reviewed file/command tools and budgets | Broader supported tool profiles |
| Approved local MCP discovery/calls, pinned Skills and scoped repository instructions | Remote MCP transports and wider extension compatibility |
| Local context compaction, checkpoint pause and explicit native continuation | Provider-native session/checkpoint resume |
| Optional Codex app-server, Claude Code stdio and OpenCode ACP adapters | Additional provider profiles |
| Scoped file-change review, cancellation and linked retries | Broader tool execution and approval policies |
| Managed worktrees, reviewed generated DAGs, dynamic assignment, explicit takeover and reviewed local Git integration | Remote Worker DAGs, unreviewed integration and automatic replay of uncertain effects |
| Local Web console, bundled-Java desktop packages, authenticated mobile Web and Android/iOS native client projects | Signed mobile distribution, physical-device acceptance and hosted access services |
| Authenticated remote Workers, pinned TLS, explicit bindings, leases and retained uncertainty | Remote task graphs and broader Worker runtime profiles |
| Fixed engineering pipelines, exact-source Git/CI/deployment actions and explicit milestone acceptance | Additional integration adapters and live account acceptance |
| English/Chinese, system locale and four themes | Signed releases, updates and wider localization |

The [remote Worker guide](docs/remote-workers.md) covers enrollment, TLS, local authority, run
supervision and two-sided recovery; [M8 verification](docs/verification/m8.md) records actual gates.
The [remote human access guide](docs/remote-access.md) covers HTTPS configuration, scoped device
pairing, VIEWER/OPERATOR roles, revocation, mobile operation and audit semantics.
The [multi-agent guide](docs/multi-agent.md) covers task groups, worktree prerequisites, dependency
semantics, crash handling and reviewable evidence; [M7 verification](docs/verification/m7.md) records
its actual gates.

The [native guide](docs/native-harness.md) covers operator configuration, tool scope and budgets.
[M6 extensions](docs/extensions.md) explains MCP startup/call approvals, pinned Skills and source
precedence; [M6 verification](docs/verification/m6.md) records its scoped acceptance evidence.
[M5 context and recovery](docs/context-recovery.md) explains safe continuation, compaction and request
deduplication; [M5 verification](docs/verification/m5.md) records the accepted M5 baseline.
The [M4 record](docs/verification/m4.md) retains the earlier account-independent baseline. Account-dependent
gates were explicitly deferred while implementation proceeds. Implementation and live acceptance
remain separate. The [M3 verification record](docs/verification/m3.md)
records exact results and remaining provider-account/destination-authorization gates. Earlier native
installed-package checks have passed on Linux, Windows and macOS; milestone records identify the
tested source. A version probe, protocol fixture or CLI handshake alone does not prove a successful model task. The earlier
[M2 real Codex gate](docs/verification/m2.md) remains independently tracked; M3 does not erase it.

Prompts, workspace paths and retained output are stored in plaintext SQLite. Enabled providers can
receive project context and edit an explicitly authorized Git checkout. EX Pilot does not copy
provider authentication files, provide subscriptions or store provider credentials. See the
[local execution boundary](docs/security/threat-model.md).

## Web and desktop workflow

The Vue 3 / TypeScript console manages projects, sessions and runs, shows actual runtime
availability and capabilities, follows durable SSE events, reviews approvals and artifacts, and
requests cancellation, checkpoint pause/continuation or linked fresh retries. English and Simplified Chinese follow the system locale
by default. Black, gray, soft white, white and system themes are retained locally. The console uses
the pinned EX Brand V1.0 icon.

For an authorized project, **Inspect context** shows instruction scopes, Skill versions/hashes and
configured MCP tool allowlists. This metadata preview does not start an MCP program or contact a model.

Build the frontend before Maven packaging (Node.js 24 is used in CI):

    cd apps/web
    npm ci --ignore-scripts --no-audit --no-fund
    npm run build
    cd ../..
    ./mvnw -B -ntp clean verify

Start the server JAR and open [http://127.0.0.1:7820/](http://127.0.0.1:7820/).
A Java-only build remains supported for CLI/API use. Browser mutations require the exact local
origin and a process-scoped capability. See the [console guide](docs/web-console.md).

The [Tauri desktop package](docs/desktop.md) includes the same console, server and a platform-specific
Java 21 runtime. Its native window owns an ephemeral loopback service, preserves the database
between launches, and closes the service through its normal lifecycle. No separate Java installation
is needed. Current packages are unsigned development candidates; Linux uses WebKitGTK, and Windows
requires Windows 10 1903 or later with WebView2. The Windows Java launcher's manifest is adjusted
for Unicode paths; its original settings, modification record and hashes are documented in the
[desktop guide](docs/desktop.md). The desktop exposes no native shell/filesystem IPC to web content.

In an authorized Git project, **New worktree** creates a new branch, separate checkout, project
and initial session. The new workspace requires its own execution grant. **Remove worktree**
refuses changed, untracked, ignored or occupied checkouts, and retains the branch and execution
history. Interrupted operations require explicit stopped-process verification and reconciliation.
See the [managed worktree guide](docs/managed-worktrees.md).

## Multi-agent task groups

In the parent project, select separately authorized managed worktree sessions, add task prompts and
dependencies, and choose a concurrency limit. Nodes use the existing run approvals, durable events
and artifacts. A failed or paused node blocks new dispatch; canceling the group freezes its queued
work before cleaning up active tasks. All successful nodes lead to **Ready for review**.

Capture evidence to inspect actual changed paths, conservative overlaps, file/artifact digests and
committed command results. Reports retain their timestamp and history. Dependencies control execution
order; code is integrated and independently verified through an explicit operator step. Graph nodes
cannot use an ordinary detached retry/resume. See [multi-agent workflows](docs/multi-agent.md).

## Remote Web and mobile supervision

Enable the separate `execvori.access` HTTPS listener with a reviewed origin and private PKCS12
identity. From the local console or CLI, issue a short-lived code naming a device, explicit project
IDs and either read-only VIEWER or approval/cancellation OPERATOR access. Pair the intended browser
at that origin; its credential stays in a Secure/HttpOnly/SameSite cookie. An operator device can
start ordinary tasks and submit reviewed follow-ups only when its invitation explicitly includes
the separate `allowTaskCreation` capability, which defaults to false. Existing grants retain their
original scope. Workspace grants, detached retry/recovery and device administration remain local.

The responsive console displays project/session/task navigation, exact approvals, retained logs,
reconnecting SSE and text artifacts. Local device revocation and remote logout invalidate the
server-side session. M7 graph cancellation and M10 engineering approval/cancellation stay local.
The [native Android/iOS clients](docs/mobile-client.md) connect to the same HTTPS task interface.
Public networking, certificate provisioning and offline operation remain separate requirements.

See [remote human access](docs/remote-access.md) and [ADR 0008](docs/adr/0008-authenticated-remote-supervision.md).

## Secure remote Workers

The controller's browser and management API remain loopback-only. An explicitly configured,
separate TLS listener accepts only the Worker protocol. The Worker makes outbound requests,
pins the reviewed controller certificate and persists its private credential before enrollment.
The controller retains credential hashes. The Worker exposes no management HTTP listener.

An operator configures canonical, non-overlapping directories and allowed `stub`/`native-api`
profiles on the Worker host. In **Remote workers**, issue a short-lived enrollment token, review
the connected Worker's workspace catalogue, and bind an authorized local project to one remote
workspace/profile. Start an independent `remote` session and use the existing approvals, event
history, artifacts and cancellation controls. The local project directory is an authorization
anchor; files are not copied or synchronized. M7 local task graphs reject remote sessions.

The same server JAR provides the separate Worker entry point:

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar worker --config /absolute/private/worker.json
```

Each Worker handles one unresolved lease at a time. Heartbeats renew that lease; reconnect only
retransmits identical retained evidence. Expiry, revocation or either process restarting retains
uncertain work for inspection. Same-user host ownership prevents another Worker state directory
from taking over an overlapping unresolved workspace. Recovery explicitly checks and reconciles
the Worker host first, then the controller; it never replays the accepted attempt. See the
[complete setup and recovery commands](docs/remote-workers.md).

Remote `native-api` retains the current Linux secure-file profile and per-operation approvals;
Windows/macOS use the portable `stub` profile. Host commands have host privileges, not an OS sandbox.
Remote provider adapters, MCP/Skills configuration, checkpoint continuation and remote Git DAGs
are outside this M8 profile. Provider credentials stay on the Worker host.

## Native model API and tools

Choose `native-api` for EX Pilot's own model/tool loop. The operator configures an HTTPS Chat
Completions endpoint, a model and an API-key environment variable name. Discovery shows the
destination; prompts and selected tool results are sent there only after explicitly enabling the
runtime and authorizing a workspace. File writes show complete before/after content for review.
Named commands use fixed operator-configured argv and require their own approval; they run with
host permissions and do not have an OS sandbox. No commands are configured by default.

The M4 file profile requires POSIX identities and secure relative directory access. With the Java 21 baseline, Windows and macOS
report this profile unavailable; Linux supplies the required secure-directory support. Complete streams and reported usage are required before tool
execution. Turn/tool/byte/time budgets are enforced, and usage survives replay/restart. The
reported-token threshold is checked after responses, so it is not an exact pre-request spending
cap. See the [native harness guide](docs/native-harness.md) for configuration and supported scope.

Run `python3 scripts/m4-smoke.py` against a packaged build to exercise actual file changes,
command verification, approvals, cancellation and restart with a local model simulator. This
requires no provider credentials and is recorded separately from real-model acceptance.

## MCP, Skills and repository instructions

The native runtime can opt into MCP **2025-11-25 stdio tools** using fixed operator-configured
programs and explicit tool allowlists. Starting each trusted host program requires approval, and
every tool call needs a separate approval showing its exact arguments and frozen definition hash,
including tools advertised as read-only. A stdio program retains host filesystem/network permissions;
there is no OS sandbox, remote MCP transport, OAuth flow or automatic operation retry.

Repository guidance loads from bounded root/nested `AGENTS.md` sources with explicit scope and
precedence below runtime policy and the original user task. Selected local Skills require both a
declared version and an exact SHA-256 pin. Their metadata is available initially; `load_skill`
explicitly loads the selected body and preserves it through compaction/continuation. Prose cannot
grant tools or execute Skill scripts. Source/configuration changes refuse old checkpoint continuation;
live MCP catalog changes are checked after newly approved process startup and before model/tool work.

See the [M6 extension guide](docs/extensions.md) for precise configuration, supported formats,
limits, metadata API/CLI and recovery boundaries. `python3 scripts/m6-smoke.py` exercises real local
MCP processes, approvals, effects and recovery against synthetic peers without provider accounts.

## Enable Claude Code or OpenCode

For Claude Code, install and authenticate with its supported CLI, then explicitly enable the adapter:

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar \
  --execvori.providers.claude.enabled=true \
  --execvori.providers.claude.executable=/absolute/path/to/claude
```

Choose `claude-code` or `opencode` when creating a session and authorize its exact workspace path.
Each run gets a fresh provider session; existing provider history is not resumed. The supported
subset is scoped file reading/editing with individual change approvals. Shell, network tools,
delegation and third-party tools are not enabled by these adapters. Existing mandatory policies
and provider authentication remain in place. OpenCode currently supports the reviewed official
`@opencode/cli` 2.4.3 in an explicitly selected one-shot state mode. Shared database/OAuth mode
is unavailable: its server can run stored automations, while changing databases can omit
organization policy. The adapter refuses one-shot mode when a known persistent identity or
unverifiable account state exists. It neither moves nor copies credentials. An older
`opencode-ai` 1.x installation is not treated as compatible. Follow
[external runtime integration](docs/external-runtimes.md) for settings, protocol versions,
limitations and the separate real-provider acceptance command.

The current Claude/OpenCode file-tool profiles support Linux/macOS and report unavailable on
Windows. Claude additionally requires a direct Git checkout and refuses linked worktrees or
local settings/instruction sources whose policies cannot be preserved by this profile. Desktop
platform packaging and provider support are separate acceptance checks.

## Build

Requirements: **JDK 21** and network access for the first dependency download. The checked-in wrapper selects **Maven 3.9.11**. Smoke scripts require Python 3; external-provider and managed-worktree workflows require Git.

```bash
./mvnw -B -ntp clean verify
python3 scripts/smoke.py
python3 scripts/m1-smoke.py
python3 scripts/m2-smoke.py
python3 scripts/m4-smoke.py
python3 scripts/m5-smoke.py
python3 scripts/m6-smoke.py
python3 scripts/m7-smoke.py
```

On Windows, use `mvnw.cmd` instead of `./mvnw`, and `python` or `py -3` for Python scripts. Packaged smoke scripts use temporary databases and workspaces. Ordinary CI uses simulated peers and needs no provider login. Real-provider results must be recorded separately, including their platform and provider version. The Node guard and browser gates are documented in [development.md](docs/development.md).

## Start and use the local service

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar
```

The server listens on `http://127.0.0.1:7820` and stores data at `~/.execvori/execvori.db` by default. To use another local database or port:

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar \
  --execvori.database.path=/absolute/local/path/execvori.db \
  --server.port=7830
```

In another terminal, use the CLI. Place `--server` before the command; omit it for the default URL:

```bash
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar --help
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar projects list
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar projects create \
  --name "Example" --workspace /absolute/path/to/project
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar sessions create --project PROJECT_ID
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar runs start \
  --session SESSION_ID --prompt "Check the execution flow" --scenario approval
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar approvals list --run RUN_ID
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar approvals approve APPROVAL_ID
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar runs watch RUN_ID
```

Replace the uppercase IDs with values returned by the preceding commands. Persistent CLI commands return JSON; `runs watch` reads SSE. This example uses the default `stub` runtime: its `normal`, `approval` and `wait` scenarios exercise orchestration without a model or workspace tools. The standalone `demo` also remains available without a server and does not persist a run.

## Enable Codex for one workspace

Install Codex separately and authenticate through its supported CLI. Start the server with the adapter enabled and an operator-selected executable:

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar \
  --execvori.codex.enabled=true \
  --execvori.codex.executable=/absolute/path/to/codex
```

Use an existing Git repository root as the project workspace. Project registration alone grants no execution permission. After creating the project, confirm its exact path and create a Codex session:

```bash
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar runtimes status
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar projects authorize PROJECT_ID \
  --workspace /absolute/path/to/project
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar sessions create \
  --project PROJECT_ID --runtime codex
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar runs start \
  --session CODEX_SESSION_ID --prompt "Describe the failing test and implement a focused fix"
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar runs artifacts RUN_ID
```

Codex sessions support `normal` only. Each attempt gets a fresh app-server process and provider thread. The adapter requests a workspace-write sandbox, no tool network access and `on-request` approval, and verifies the effective workspace/policy before starting the turn. Optional inherited integrations are disabled for this narrow execution path.

The supported approval bridge covers one-time file changes whose complete reported paths remain inside the granted workspace. Command approval requests are declined because this protocol does not give the adapter an enforceable ceiling on escalation. Review a pending file request with `approvals list --run RUN_ID`, then approve or deny that specific request. A grant does not authorize unsandboxed execution.

Routine operations already allowed by the sandbox may execute without an approval prompt. A workspace grant authorizes workspace work; it is not a requirement that every edit be approved separately.

`runs cancel RUN_ID` may initially return a nonterminal state with `cancellationRequestedAt`; the final cancellation is recorded after owned process cleanup. `projects revoke PROJECT_ID` removes the grant and requests cancellation of active workspace work. Tool text and provider-reported diffs retain their provenance; they do not independently establish that the resulting code is correct.

## Persistence and recovery

- SQLite migrations initialize the store; a single server process owns each database through a file lock.
- State changes and their ordered events are committed before clients can read or stream them.
- SSE reconnect uses the last received sequence. Events remain queryable after the server restarts.
- Interrupted running or approval-waiting work is paused, and stale pending approvals expire. Already queued work can start after restart when no retained workspace guard blocks its project.
- Completed runs retain their terminal state. Explicit retries create linked new attempts instead of rewriting previous results.
- Native continuation restores only a committed checkpoint with no uncertain in-flight operation. Completed tool results and cumulative budgets are retained; the source can have only one continuation.
- Submission/retry/resume keys deduplicate concurrent and repeated HTTP/CLI requests across server restarts.

Recovered in-flight runs remain `PAUSED`; there is no automatic provider resume or replay of a previously started attempt. **An orderly server shutdown, including Ctrl+C, also pauses active external attempts and retains their workspace guards**, even when child-process cleanup finishes. Crash recovery and unconfirmed cleanup retain the same guard. After an interrupted local provider attempt, inspect `projects guard PROJECT_ID`, confirm the previous provider **and child tools** have stopped, then use `projects reconcile PROJECT_ID --run RUN_ID --confirm-stopped` before further workspace execution or retrying/canceling that paused attempt. This local process check refuses a known live original provider process and performs no automatic kill.

For a `remote` attempt, follow the [two-sided recovery procedure](docs/remote-workers.md#recovery-procedure-worker-first-then-controller): inspect and reconcile the Worker host first, then use `workers reconcile LEASE_ID --confirm-stopped` on the controller. Controller reconciliation does not inspect remote process IDs or release the Worker host's retained workspace ownership.

Use a local filesystem for the database. The management listener enforces loopback binding, matching Host and same-origin browser capabilities; it provides no multi-user authentication, encrypted store or container boundary. Codex's sandbox is delegated to the installed runtime and operating system, with limits described in the [threat model](docs/security/threat-model.md).

## Modules and product direction

| Module | Responsibility |
| --- | --- |
| `execvori-domain` | Project/session/run/approval values, workspace grants and artifact metadata |
| `execvori-runtime-spi` | Capabilities, lifecycle, cancellation and typed events |
| `execvori-runtime-stub` | Deterministic runtime without model or workspace tools |
| `execvori-runtime-codex` | Optional app-server protocol, scoped approvals and owned process lifecycle |
| `execvori-runtime-external` | Claude Code stdio and OpenCode ACP, scoped file tools and process ownership |
| `execvori-runtime-native` | Direct model API, reviewed local/MCP tools, scoped instructions, pinned Skills, compaction and checkpoints |
| `execvori-control` | Execution orchestration and storage contracts |
| `execvori-storage` | SQLite migrations, durable records/events and ownership |
| `execvori-server` | Spring Boot 3.5.16 / WebFlux API and SSE |
| `execvori-cli` | Local diagnostics plus HTTP control commands |

The Web console and Tauri desktop share Vue 3 / TypeScript views, locales and themes. M8 delivers
remote Workers and M9 adds authenticated multi-device/mobile Web supervision. The Android and iOS
native clients reuse the authenticated HTTPS task views and own their connection/session lifecycle.
Additional providers, signed mobile distribution and a general verification service remain later work.

There is no arbitrary product-level project, session or task-count cap. Active execution has a configurable concurrency bound (default `4`), and request, event-page and provider-output sizes are bounded. One attempt owns a session at a time; workspace execution is also serialized to avoid overlapping writes.

## Development and license

See [CONTRIBUTING.md](CONTRIBUTING.md), [the Codex architecture decision](docs/adr/0006-optional-codex-app-server.md), [dependency policy](docs/dependency-policy.md) and [handoff](docs/handoff.md). Historical [M0](docs/verification/m0.md) and [M1](docs/verification/m1.md) validation remain available.

Project source is licensed under the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE) for attribution. Third-party dependencies retain their own licenses.
