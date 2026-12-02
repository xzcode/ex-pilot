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
with [core run 46863977706](https://github.com/xzcode/ex-pilot/actions/runs/46863977706) pending completion.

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

Publication and GitHub Runner results will be recorded after the corrected source is committed.
Until then, neither the original M12 passes nor the partial pre-correction native pass establish
acceptance of the follow-up. No real provider/model task or account-dependent service was exercised.
