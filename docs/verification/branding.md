# EX Pilot branding follow-up verification

This record separates the EX Pilot naming follow-up from the M12 implementation accepted at
`5e45bd57451522d1a28ec7db22d9168f50e172fd`. Product versions remain `0.12.0-SNAPSHOT` / `0.12.0`,
and database schema remains 9. No new milestone, account-dependent acceptance, release or deployment
is inferred from a product-name change.

## Observed regression

At source `92d1cdeae79af03852b32aa2127f05674134af26`,
[core run 46838481537](https://github.com/xzcode/ex-pilot/actions/runs/46838481537) fails on Linux,
Windows and macOS after successful Java builds. `scripts/smoke.py` still requires `Execvori` in
CLI `--help`, which now displays EX Pilot. Each job reports
`Foundation smoke FAILED: CLI help did not identify the application`.
The failed foundation script prevents later packaged checks and Linux browser acceptance from running.

[Native run 46838482098](https://github.com/xzcode/ex-pilot/actions/runs/46838482098) succeeds on
all three platforms at that source. It retains the old installer identity and filenames, so it does
not establish acceptance of the follow-up's public artifact names or display metadata.

Master at `15e4a759adbec08e263ae3d833c90a27a495be17` has the same stale assertion in
[core run 46838465826](https://github.com/xzcode/ex-pilot/actions/runs/46838465826).
Its minimal repair is kept separate from the M12 development stack.
The one-line correction is published on master at
[`b38e6a90`](https://github.com/xzcode/ex-pilot/commit/b38e6a90d925ed6e989c0d0c75bdd299414d83f6),
with [core run 46863977706](https://github.com/xzcode/ex-pilot/actions/runs/46863977706) preserving
Linux/Windows passes but incomplete macOS acceptance.
Its first attempt passes Linux and Windows (84 Java tests and 18 packaged groups each, plus one
Linux browser case). The macOS job `143400327973` remains unassigned for about 15 minutes and is
then cancelled without any steps or execution logs. A single retry on the unchanged master source
creates job `143410785211` in attempt 2; carried-forward Linux/Windows results are not described
as repeated executions. The retry also waits about 15 minutes without a Runner and is cancelled
with `runner_name` empty and `steps=[]`. The workflow concludes `failure`, but there is no macOS
compilation/test result. Master macOS remains pending; M12's separately executed macOS gates below pass.

## Correction and scope

- Correct the packaged CLI help assertion to require EX Pilot.
- Finish remaining active UI/CLI/demo/notice text and canonical repository/SCM/navigation links.
- Standardize external native download names using the package version and architecture.
- Use EX Pilot in supported Linux/macOS display metadata while retaining installation identities.
- Keep inventory identity, configuration/protocol keys, data paths, logo and historical evidence intact.

## Local evidence

`npm ci --ignore-scripts --no-audit --no-fund` and `npm run build` in `apps/web` succeed: Vue type
checking and production bundling complete. `git diff --check` succeeds for the changes checked.
`python3 scripts/test_desktop_download.py` passes three focused checks: manifest/target identity,
exact copied package bytes with no overwrite, and macOS archive layout/executable permissions.
These file fixtures do not establish an actual native installation pass. Python compilation checks
pass for the modified smoke, download and Windows-notice scripts.

The attempted `./mvnw -B -ntp clean verify` does not reach compilation: this execution environment
cannot resolve `repo.maven.apache.org` while resolving `spring-boot-dependencies:3.5.16`.
This is recorded as an unavailable local gate, not a Java test pass. The unchanged full acceptance
workflows on GitHub Runner are the authoritative cross-platform gate for the published correction.

## Current-source acceptance

| Identity | Revision |
| --- | --- |
| Published implementation | `edc90410e2ea7378ced081e41f6bdfda13c7e655` |
| Implementation tree | `83f8ae1748654b52a22a0a411f037e60f745a7ca` |
| Actual PR checkout / embedded build revision | `23dcafc38134d5eb29f2081383b2c16bc8a442a3` |

Git commit metadata confirms that the implementation and PR checkout have the identical tree.
[Core run 46864415308](https://github.com/xzcode/ex-pilot/actions/runs/46864415308) and
[native run 46864415282](https://github.com/xzcode/ex-pilot/actions/runs/46864415282) verify this source.
**The M12 naming follow-up passes all three core platforms and all three native platforms.**
Core run `46864415308` concludes success on attempt 2; only Linux is actually rerun.
Native run `46864415282` succeeds on attempt 1.

| Core platform | Executed job | Java passed | Explicit skips | Packaged groups | Execution |
| --- | --- | ---: | ---: | ---: | --- |
| Linux | `143412714025` | 355 | 0 | 92 | Attempt 2, same-source retry |
| Windows | `143401851801` | 314 | 41 | 68 | Original attempt 1 pass |
| macOS | `143401851051` | 315 | 40 | 68 | Original attempt 1 pass |

All platforms have zero Java failures/errors and pass five Node boundary checks. Linux passes all
18 browser cases in approximately two minutes, including the renamed product information,
four-theme/mobile, Worker, team/device, workflow and engineering flows. This is automated browser
acceptance; no additional manual screenshot-inspection pass is claimed for this follow-up.
M11's independent fixture evaluator retains deliberately unsuccessful task outcomes rather than
equating protocol/contract passes with real-provider task quality.

| Core Actions ZIP | Bytes | GitHub-reported ZIP digest |
| --- | ---: | --- |
| [Linux evidence 15598370311](https://github.com/xzcode/ex-pilot/actions/runs/46864415308/artifacts/15598370311) | 4,673,027 | `6c8146b81a0a581e11391a924ae11ee14425b4d4b87fe34491ca1fd6c26eff23` |
| [Windows evidence 15597105506](https://github.com/xzcode/ex-pilot/actions/runs/46864415308/artifacts/15597105506) | 291,166 | `057289173efa02e044316b6b66b9afa90d500ba32b48cef866917e83ba4ef3be` |
| [macOS evidence 15596471828](https://github.com/xzcode/ex-pilot/actions/runs/46864415308/artifacts/15596471828) | 270,506 | `3156ceea9cf1b7e54ab8bba5d2fd4ddef13d1bd12bef768c411109dbc7e2e3cc` |
| [Java candidate 15598330594](https://github.com/xzcode/ex-pilot/actions/runs/46864415308/artifacts/15598330594) | 55,947,714 | `67cb0ee35757ce0ca9c4ec59fa23edde2e644dcb35371a8a49d1d6c5d4a8cf2a` |

### Dependency resolution observation

The first Linux core job `143401851805` fails before compilation: Maven cannot find the existing
`spring-boot-dependencies:3.5.16` BOM from Central after its Maven cache misses. This is distinct
from the original CLI display assertion and is retained as a failed job. The pinned version is a
[public Spring release](https://spring.io/blog/2026/06/25/spring-boot-3-5-16-available-now/), and
[Sonatype Central](https://central.sonatype.com/artifact/org.springframework.boot/spring-boot-dependencies/3.5.16)
exposes the BOM. Subsequent read-only requests to both official Central endpoints return HTTP 200,
97,350 bytes and SHA-256 `b99b1870802b9a652221c99c491678f37773a8c0ad14e80bd6b275ae9201638a`.
The precise cause of the runner's resolution result is unproven. No dependency version, repository,
fixture result or acceptance assertion is changed to resolve it; only that failed job is eligible
for a same-source retry after the complete run ends. That retry is started in attempt 2 after
Windows/macOS complete, and succeeds through clean Java verification, all packaged groups and all
browser cases. The original failure remains recorded; this is not an attempt-1 all-green claim.

### Native download evidence

Native run `46864415282` succeeds on all three platforms on attempt 1. Windows job `143401851928`
passes NSIS installation (exit 0), the installed application's lifecycle
(exit 0), ten Rust tests and bundled M3/M11/M12 checks. macOS job `143401852206` passes the actual
ARM64 `.app` lifecycle, nine Rust tests and all bundled checks. Both confirm loopback access,
bundled Java, graceful shutdown and a stable origin on restart. The new staging step checks the
actual macOS display/identity metadata and publishes the standardized download files.
Linux job `143401852450` passes nine Rust tests, bundled M3/M11/M12 groups 3/5/4, the extracted
Debian application's real lifecycle and all four native WebView checks (`browser-token`,
`same-origin-mutations`, `stub-run`, `terminal-sse`). Staging verifies the actual Debian control
identity, installed desktop display name and packaged inventory. Its operating-system dependency
installation takes about 11 minutes 36 seconds but succeeds without a retry.

| Download | Bytes | SHA-256 reported by the staging job |
| --- | ---: | --- |
| `EX-Pilot-0.12.0-linux-x64.deb` | 100,465,304 | `4c16efbd23de596676bd24cbf1ff4638138afcc005518c5744175204aa960b48` |
| `EX-Pilot-0.12.0-windows-x64.exe` | 92,459,483 | `1f0a931a1d1ff23b080dc716c4b4bed7a11ffdef6096f4e607979e0abab0a9b7` |
| `EX-Pilot-0.12.0-macos-arm64.tar.gz` | 96,326,714 | `82980d5b9ef63a6d009012c10973ac0697553b871db20b3ff779c7a9857a9904` |

| Actions ZIP | Bytes | GitHub-reported ZIP digest |
| --- | ---: | --- |
| [Linux artifact 15594219606](https://github.com/xzcode/ex-pilot/actions/runs/46864415282/artifacts/15594219606) | 100,387,701 | `da06546c71b0366ae298de47fd720dd154052e759bd601a7a5acb07864d32377` |
| [Windows artifact 15596141318](https://github.com/xzcode/ex-pilot/actions/runs/46864415282/artifacts/15596141318) | 92,506,266 | `90876d8fd1d247eb3d02fd8bf267566f3a853ef0603b8752ebfcffdb36edb88f` |
| [macOS artifact 15595302804](https://github.com/xzcode/ex-pilot/actions/runs/46864415282/artifacts/15595302804) | 96,314,815 | `37e89a938074afbce3a882880f9b6e62f2c5fc6eb92b010e0d8a2374aabca85d` |

These candidate hashes come from the actual staging logs; ZIP digests come from GitHub artifact
metadata. A local full-package rehash is not claimed. Windows/Linux binary copies are checked
byte-for-byte within the staging job; macOS archive launcher modes are read back before publication.
No real provider/model task or account-dependent service was exercised. The installer identity and
data paths remain unchanged, and the milestone PR remains draft and unmerged.

## Documentation closeout

The later documentation-only closeout updates this record and the handoff with the completed
results. It uses `[skip ci]` and changes no application, package script, workflow or packaged guide.
The accepted implementation remains `edc90410`, and the downloadable candidates retain their actual
embedded PR build revision `23dcafc3`; the documentation commit is not a newly tested product build.
