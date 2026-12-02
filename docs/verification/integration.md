# M3–M12 integration verification

## Outcome and scope

On 2026-12-02 at 21:58:27 Asia/Kuala_Lumpur,
[PR #12](https://github.com/xzcode/ex-pilot/pull/12) merged the complete M3–M12 history and the
EX Pilot branding follow-up into `master`. GitHub subsequently reported each milestone PR #2–#11
as `closed`, `merged: true`, `draft: false`, with base `master`. This was a merge preserving the
original commits; none of the milestone changes was squashed, rebased or represented only by
closing its PR.

The merge settles the previously separate master and milestone histories. It does not relabel
historical failed or unexecuted jobs, establish a live-provider gate, change the product version,
or publish a signed release. M13 preview-distribution work starts from this integrated master;
its implementation and acceptance are separate from the evidence below.

## Source and history identity

| Identity | SHA |
| --- | --- |
| Previous master | `b38e6a90d925ed6e989c0d0c75bdd299414d83f6` |
| Accepted branding implementation | `edc90410e2ea7378ced081e41f6bdfda13c7e655` |
| Accepted branding implementation tree | `83f8ae1748654b52a22a0a411f037e60f745a7ca` |
| M12 documentation HEAD before integration | `9860085161b2230bcfa526d2f54768c6ddba6d38` |
| Prepared integration commit | `3d4bb044af1bdda159763181be352901cbc85d55` |
| Master merge commit | `8987ced11c98816da3b976fac4d1c59e47126c53` |
| M12 HEAD / integration / master tree | `8713c06dfed31a4e37b328177e0c6186c44c95b0` |

The integration commit has parents `9860085` and `b38e6a9`. The master merge has parents
`b38e6a9` and `3d4bb04`. Git object metadata confirms that M12 HEAD, the prepared integration
and the final master merge have identical full trees. Comparing accepted implementation
`edc90410` with integrated master changes only `docs/handoff.md` and
`docs/verification/branding.md`, the previously recorded documentation closeout. Application,
test, workflow, package-script and packaged-guide inputs are unchanged by integration.

The old master's three exclusive commits changed branding text and the foundation CLI smoke
assertion. M12 already contains their behavior. Conflicts were resolved using the current M12
README/branding explanations, native icon/About UI and M12 product metadata/tests, preserving
the EX Pilot names and corrected smoke assertion. No M2-era implementation was restored.

Each original milestone head below, and the previous master head, passed
`git merge-base --is-ancestor <head> 8987ced11c98816da3b976fac4d1c59e47126c53`.
The milestone PRs were retargeted to master and made ready before integration. GitHub records
these as indirect merges through PR #12; the individual merged states were read back rather
than inferred from their closed state. Original milestone branches remain available.

| PR | Milestone | Original head | Confirmed final state |
| --- | --- | --- | --- |
| [#2](https://github.com/xzcode/ex-pilot/pull/2) | M3 discovery/worktrees | `f7bb6a453e4f07d77ce1f0aa749b05243383e910` | Merged into master |
| [#3](https://github.com/xzcode/ex-pilot/pull/3) | M4 native harness | `08004dc7cd4fcfdc5d7368b05914391d2085c0b7` | Merged into master |
| [#4](https://github.com/xzcode/ex-pilot/pull/4) | M5 context/recovery | `a7a657d9927aa745bf64948368eecad8748f5024` | Merged into master |
| [#5](https://github.com/xzcode/ex-pilot/pull/5) | M6 extensions | `160af12b9389c4d29e8fd6de7bd9f3df0e4bb578` | Merged into master |
| [#6](https://github.com/xzcode/ex-pilot/pull/6) | M7 multi-agent | `1067b2a69897434da967de32262ab32df9d1cfd8` | Merged into master |
| [#7](https://github.com/xzcode/ex-pilot/pull/7) | M8 remote Worker | `8f1eff81511f1fc2dbe7b0c808ebbda775171e3c` | Merged into master |
| [#8](https://github.com/xzcode/ex-pilot/pull/8) | M9 remote supervision | `d593cc5f4c7908c5fd27fb618b04f8f4dabd7a80` | Merged into master |
| [#9](https://github.com/xzcode/ex-pilot/pull/9) | M10 engineering automation | `3295389293e8b5096ad85f47a3b0e5a44335696b` | Merged into master |
| [#10](https://github.com/xzcode/ex-pilot/pull/10) | M11 quality/productization | `8411d70fc6ba35f8259a34bd5c02ca74ba0cac97` | Merged into master |
| [#11](https://github.com/xzcode/ex-pilot/pull/11) | M12 team governance | `9860085161b2230bcfa526d2f54768c6ddba6d38` | Merged into master |
| [#12](https://github.com/xzcode/ex-pilot/pull/12) | Complete integration | `3d4bb044af1bdda159763181be352901cbc85d55` | Merged into master |

## Acceptance records remain distinct

The original [M12 record](m12.md) accepts implementation `5e45bd57` and the matching PR checkout
`6c5982fa`. The later [branding record](branding.md) accepts implementation `edc90410` and matching
PR checkout/build revision `23dcafc3`. Those are the identities embedded in their respective
packages, not the later master merge revision.

Branding [core run 46864415308](https://github.com/xzcode/ex-pilot/actions/runs/46864415308)
succeeds on attempt 2 after only the failed Linux job is rerun on the same source; original
Windows/macOS passes are retained. Branding
[native run 46864415282](https://github.com/xzcode/ex-pilot/actions/runs/46864415282) succeeds on
attempt 1. Together they establish the retained implementation's three-platform core/native
acceptance, including the eighteen Linux browser cases and actual package lifecycles. Detailed
counts, explicit platform skips, artifact identities and original failures remain in that record.

The separate old-master [run 46863977706](https://github.com/xzcode/ex-pilot/actions/runs/46863977706)
retains Linux/Windows success and two macOS cancellations without an assigned Runner or executed
steps. It remains incomplete evidence for that older master revision; integration does not change
its result or turn its unexecuted macOS job into a code failure.

## Final-master validation

The push of `8987ced11c98816da3b976fac4d1c59e47126c53` executed one new core/native matrix for
the integrated source. Both workflow APIs now report `completed`, `success`, `run_attempt: 1`,
`event: push`, `head_branch: master` and that exact `head_sha`. All six platform jobs succeeded
in their original attempt; the ten historical milestone matrices were not rerun individually.

| Workflow | Run | Final status |
| --- | --- | --- |
| Build and smoke | [46897314026](https://github.com/xzcode/ex-pilot/actions/runs/46897314026) | Success, attempt 1; all three core jobs passed |
| Native desktop packages | [46897313849](https://github.com/xzcode/ex-pilot/actions/runs/46897313849) | Success, attempt 1; all three native jobs passed |

The following counts were read back from the six final job logs and checked against the job-step
results and Actions artifact metadata. They are fresh evidence for the integration baseline,
separate from the earlier branding runs and from the subsequent M13 source changes.

### Core build, packaged checks and browser acceptance

| Platform | Executed job | Java passed | Explicit Java skips | Packaged groups | Browser cases |
| --- | --- | ---: | ---: | ---: | --- |
| Linux | [143517132716](https://github.com/xzcode/ex-pilot/actions/runs/46897314026/job/143517132716) | 355 | 0 | 92 | 18 passed |
| Windows | [143517132061](https://github.com/xzcode/ex-pilot/actions/runs/46897314026/job/143517132061) | 314 | 41 | 68 | Not scheduled |
| macOS | [143517132606](https://github.com/xzcode/ex-pilot/actions/runs/46897314026/job/143517132606) | 315 | 40 | 68 | Not scheduled |

Each platform discovers 355 Java tests and reports zero failures/errors. The totals above sum the
Maven module summaries once, excluding repeated per-class lines. Forty filesystem-profile cases
are explicitly skipped on Windows/macOS; Windows also skips the POSIX permission check in
`RemoteWorkerGatewayTest`. Those skips do not count as executed passes. All three platforms pass
five Node file-boundary checks, Vue type checking and production bundling. Linux's browser log
reports `18 passed (1.7m)`; browser installation/acceptance is intentionally not scheduled on the
other two platforms.

The packaged group counts are independently visible in these script summaries:

| Packaged gate | Linux groups | Windows groups | macOS groups |
| --- | ---: | ---: | ---: |
| Foundation | 5 | 5 | 5 |
| M1 | 6 | 6 | 6 |
| M2 protocol simulation | 7 | 7 | 7 |
| M4 native loopback fixture | 8 | 1 | 1 |
| M5 local checkpoint fixture | 8 | 2 | 2 |
| M6 local extensions fixture | 9 | 1 | 1 |
| M7 scheduling | 6 | 5 | 5 |
| M8 packaged Worker | 8 | 6 | 6 |
| M9 remote supervision | 10 | 10 | 10 |
| M10 engineering automation | 10 | 10 | 10 |
| M11 product quality | 6 | 6 | 6 |
| M12 team governance | 9 | 9 | 9 |
| **Total** | **92** | **68** | **68** |

The smaller Windows/macOS M4–M8 totals include explicit refusal of the unsupported native
secure-directory execution profile, while portable packaged checks still execute. The native
desktop application checks below are a separate gate. M11's contract evaluator runs eighteen
controlled cases on Linux/macOS and six Codex fixture cases on Windows; deliberately unsuccessful
task outcomes remain unsuccessful even when their contract checks pass. No live provider quality
or manual screenshot-inspection result is inferred from these automated gates.

### Native package execution and staging

| Platform | Executed job | Rust tests passed | Download-handler checks | Bundled M3 / M11 / M12 groups | Actual package execution |
| --- | --- | ---: | --- | --- | --- |
| Linux x64 | [143517131829](https://github.com/xzcode/ex-pilot/actions/runs/46897313849/job/143517131829) | 9 | 3 passed | 3 / 5 / 4 | Extracted Debian application lifecycle and four WebView checks passed |
| Windows x64 | [143517132274](https://github.com/xzcode/ex-pilot/actions/runs/46897313849/job/143517132274) | 10 | 2 passed, 1 explicit skip | 3 / 5 / 4 | NSIS installation and installed native smoke both exit 0 |
| macOS ARM64 | [143517132117](https://github.com/xzcode/ex-pilot/actions/runs/46897313849/job/143517132117) | 9 | 3 passed | 3 / 5 / 4 | Actual application-bundle lifecycle passed |

The Windows download-handler skip is the POSIX executable-bit/symlink archive fixture, not a
failed installer test. All Rust suites report zero failures or ignored tests. Each real package
lifecycle reports loopback access, bundled Java, graceful stop and a stable origin on restart.
Linux additionally passes `browser-token`, `same-origin-mutations`, `stub-run` and
`terminal-sse` in its native WebView. The native workflow's Java packaging step uses
`-DskipTests`; Java test acceptance comes from the separate core workflow above.

All three staging receipts report display name `EX Pilot`, retained installation identity
`Execvori EX` and build revision `8987ced11c98816da3b976fac4d1c59e47126c53`.
The actual staged package sizes and hashes are:

| Download | Bytes | SHA-256 reported by its staging job |
| --- | ---: | --- |
| `EX-Pilot-0.12.0-linux-x64.deb` | 100,465,252 | `4b7210e1fe1468db44875739bce960fe9d1b4df4ae1deeb218e7a9cffec9e72f` |
| `EX-Pilot-0.12.0-windows-x64.exe` | 92,460,841 | `1a7d904161d9acf5078c67898351f6f9de9210b78413695e6fb5eb574faf11c6` |
| `EX-Pilot-0.12.0-macos-arm64.tar.gz` | 96,326,699 | `ebeb8aceb7be76bea242fcafcf6fce1a0cb9b0f4079cf75dd9a007100ba2d8b6` |

These are the master-built candidates. Their identities and hashes must not be replaced with the
earlier `23dcafc3` PR packages merely because the implementation trees match. Package hashes above
come from the staging logs; the archive metadata below comes from GitHub. This record does not
claim a separate local full-package rehash.

### Retained Actions artifacts

All seven artifacts below report `expired: false` and the same master source SHA when checked.
Core evidence retention expires on 2026-12-09; the Java candidate and native artifacts expire on
2026-12-16. These are Actions retention dates, not release dates.

| Artifact ID | Exact Actions artifact name | ZIP bytes | GitHub-reported ZIP SHA-256 |
| --- | --- | ---: | --- |
| [15615217156](https://github.com/xzcode/ex-pilot/actions/runs/46897314026/artifacts/15615217156) | `ex-pilot-m12-team-governance-evidence-ubuntu-latest` | 4,663,017 | `c853bfcc837bae5e22f70f708e79cc65e0b78c7a646b17accd058db70d21393a` |
| [15614842856](https://github.com/xzcode/ex-pilot/actions/runs/46897314026/artifacts/15614842856) | `ex-pilot-m12-team-governance-evidence-windows-latest` | 291,616 | `d1287fc95db68f4772c130bf2e19245f340cdfd50119e69f8d85fa52272b6b14` |
| [15615498134](https://github.com/xzcode/ex-pilot/actions/runs/46897314026/artifacts/15615498134) | `ex-pilot-m12-team-governance-evidence-macos-latest` | 270,551 | `7468a22d6318cb7e4b4da5548b1c7dd9edf7a0a602f693b05371d939a51877c6` |
| [15614562324](https://github.com/xzcode/ex-pilot/actions/runs/46897314026/artifacts/15614562324) | `ex-pilot-m12-team-governance-candidate-java21` | 55,947,714 | `1b6574feef780fa2fd3d0fc41817d28d12c35363b641324c3c624918a1f96ba1` |
| [15615801036](https://github.com/xzcode/ex-pilot/actions/runs/46897313849/artifacts/15615801036) | `ex-pilot-desktop-m12-ubuntu-24.04` | 100,386,787 | `74302c49dd5a74ba58d619532b889fd067d629eab4723582c79c364a6ae891c5` |
| [15614817180](https://github.com/xzcode/ex-pilot/actions/runs/46897313849/artifacts/15614817180) | `ex-pilot-desktop-m12-windows-latest` | 92,507,619 | `d2395fc9a3e2126d577736ee715bb39c717a15986aacd13c7ffe6bf99955bef7` |
| [15612512870](https://github.com/xzcode/ex-pilot/actions/runs/46897313849/artifacts/15612512870) | `ex-pilot-desktop-m12-macos-latest` | 96,316,350 | `5d0f736049175bf4b6491c894dd10861c5558c15e31841346ec5cb10741d1cd7` |

The final master therefore has a complete, first-attempt three-platform core/native acceptance
record, with the original milestone and branding histories preserved separately. This establishes
the M3–M12 integration baseline only. The M13 distribution implementation and review-driven runtime,
workspace and UI fixes are later source changes and require their own exact-source CI; none of
their new tests or changed smoke expectations is claimed as executed by these baseline runs.

## Continuation and release boundaries

M13 develops verifiable preview distribution: an offline artifact verifier/assembler and an
explicit draft-prerelease preparation workflow. Application version `0.12.0-SNAPSHOT`, Web/native version `0.12.0`,
schema 9 and the DEVELOPMENT channel remain unchanged. The work does not claim signing,
macOS notarization, automatic updates or completed M13 acceptance. No public Release is established
by this integration record.

Provider/account-dependent gates remain deferred, including the previously rejected OpenCode
destination. No merge changes provider defaults, mandatory policy, retained execution guards,
installation identities, private data paths, team authority or usage semantics. Hosted services,
paid resources, external identity and monetary settlement remain separate integrations.
