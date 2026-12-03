# Verifiable preview distribution

## Scope and current boundary

M13 prepares a reviewable preview from existing successful master builds. It does not rebuild,
re-sign, repackage or execute downloaded application packages. The product stays
`0.12.0-SNAPSHOT` / `0.12.0` on the DEVELOPMENT channel, with unsigned packages and no macOS
notarization. **M13's scoped delivery and draft acceptance are complete** for `v0.12.0-preview.1`.

The **Prepare preview release** workflow, defined in `.github/workflows/preview-release.yml`,
creates only a GitHub **draft** with `prerelease: true`. There is no public-publish option.
The actual dependency-graph attribution review for public distribution remains incomplete;
checking required license/notice files is a consistency gate, not completion of that review.
The first delivery is a verified draft with three-platform downloads and review metadata.

[Integration verification](verification/integration.md) records the integrated source and its CI;
[the bilingual release notes](releases/0.12.0-preview.md) describe the application, compatible
installation identities and manual replacement procedure. M13 work and draft preparation do not
silently complete the deferred real-provider gates.

## Verified first draft

[Prepare preview release 46916597811](https://github.com/xzcode/ex-pilot/actions/runs/46916597811)
completes successfully on attempt 1 after the explicit request is merged through
[PR #14](https://github.com/xzcode/ex-pilot/pull/14). The actual prepare job downloads and checks
the selected official native ZIPs, then assembles the original packages unchanged. The publisher
uploads eight assets and checks each reported server size/SHA-256 against its validated local
file. Independent review of the completed logs and release/assets API confirms those matches.

| Identity / observation | Verified value |
| --- | --- |
| Package source / embedded build revision | `6822015c83722303be7708eac919fb492047745d` |
| Trusted publisher revision | `b5889846fe99a7ef25a763e938271950c488cc3c` |
| Draft Release | [466524689](https://github.com/xzcode/ex-pilot/releases/tag/untagged-2d96b37c7aa76b9edb33) |
| Tag name / target | `v0.12.0-preview.1` / `6822015c83722303be7708eac919fb492047745d` |
| Observed release state | `draft: true`, `prerelease: true`, `published_at: null` |
| Uploaded assets | Eight, all with matching server-reported size and SHA-256; the three package hashes match the selected master-native receipts |

Use the observed draft link above to review this delivery. The preview has not been publicly
published. The publisher revision supplies the trusted workflow/request/notes and is distinct
from the source of the reused packages. Later documentation-only revisions record the completed
delivery without changing the package revision or the already uploaded release-note asset.
Detailed run, archive, manifest and asset identities remain in [M13 verification](verification/m13.md).

## Inputs and two explicit entry points

The selected `source_sha` is the full 40-character lowercase revision actually built by both the
core and native workflows. It need not be the newer revision containing the distribution tooling.
Do not replace it with a documentation or workflow commit merely to make the revision look current.
The selected build must come from this repository's `push` to `master`; PR merge builds, forks,
other branches and run/source mismatches are refused.

The completed first candidate selects the corrected M13 master merged through
[PR #13](https://github.com/xzcode/ex-pilot/pull/13). It contains the seven follow-up corrections
recorded in [M13 verification](verification/m13.md). Both exact-source master runs below finish
successfully before draft preparation; the earlier integration packages are not used for this delivery.

| Input | Value |
| --- | --- |
| Package source | `6822015c83722303be7708eac919fb492047745d` |
| Core run | [46906353718](https://github.com/xzcode/ex-pilot/actions/runs/46906353718), success on workflow attempt 2 |
| Native run | [46906353714](https://github.com/xzcode/ex-pilot/actions/runs/46906353714), success on workflow attempt 3 |
| Preview tag | `v0.12.0-preview.1` |

A successful request requires both selected runs to have completed successfully. Historical
integration results remain in [integration verification](verification/integration.md).
The selected source also contains the trusted release workflow; this avoids requesting a tag
at an older revision with different workflow contents using the workflow's limited token.
GitHub documents this additional permission check in its
[Create a release API](https://docs.github.com/en/rest/releases/releases#create-a-release).
For this candidate, core succeeds on workflow attempt 2 and native succeeds on attempt 3;
only the initially unassigned macOS jobs are retried, with successful Linux/Windows executions
retained. All three package revisions are the exact source above.

The input values and invocation examples below record this completed first request. A draft with
this tag name now exists, so submitting it again is refused. A later preview requires its own verified source builds
and a new tag; existing drafts/assets are never replaced by these tools.

### Run workflow manually

On GitHub Actions, select **Prepare preview release**, select the trusted `master` workflow revision,
and provide the four `workflow_dispatch` inputs: `source_sha`, `core_run_id`, `native_run_id`, and
`tag`. The run validates all supplied values and retrieves the evidence before creating any draft.

### Commit a reviewable draft request

A push to master changing the exact file `.github/preview-request.json` can request draft
preparation. The complete request used for the first delivery is:

```json
{
  "formatVersion": 1,
  "mode": "draft-preview",
  "sourceSha": "6822015c83722303be7708eac919fb492047745d",
  "coreRunId": 46906353718,
  "nativeRunId": 46906353714,
  "tag": "v0.12.0-preview.1"
}
```

Unknown keys, any other mode, invalid source/tag values and non-positive run IDs are rejected.
Reviewing and merging this request authorizes creating the described draft; it does not request
public publication. Ordinary application pushes without a changed request file do not request a
new draft. Reusing a tag is refused; a retry must first inspect any existing draft and tag state.

## Retrieval and validation stages

`scripts/fetch_preview_inputs.py` obtains the requested run, job and artifact metadata from the
official GitHub API and downloads the corresponding native artifact ZIPs. It distinguishes the
trusted workflow revision from the selected package source. In request-file mode the workflow uses:

```sh
python3 scripts/fetch_preview_inputs.py \
  --request .github/preview-request.json \
  --trusted-revision "$GITHUB_SHA" \
  --output target/preview-inputs
```

Manual dispatch supplies the equivalent `--source`, `--core-run`, `--native-run`, and `--tag`
arguments, together with the trusted revision and output destination.

The offline `scripts/release_candidate.py` consumes saved evidence and ZIPs. It does not contact
GitHub, use credentials, start a package or run downloaded code. Its required input documents are
the original GitHub REST objects for:

| Evidence | API resource |
| --- | --- |
| Core run | `/repos/xzcode/ex-pilot/actions/runs/{core_run_id}` |
| Core jobs | `/repos/xzcode/ex-pilot/actions/runs/{core_run_id}/jobs` |
| Native run | `/repos/xzcode/ex-pilot/actions/runs/{native_run_id}` |
| Native jobs | `/repos/xzcode/ex-pilot/actions/runs/{native_run_id}/jobs` |
| Native artifacts | `/repos/xzcode/ex-pilot/actions/runs/{native_run_id}/artifacts` |

The job and artifact collections must be complete. Each native ZIP is named `<artifact-id>.zip`
in the artifact directory. A local invocation, using already retrieved evidence, is:

```sh
python3 scripts/release_candidate.py \
  --source 6822015c83722303be7708eac919fb492047745d \
  --core-run /absolute/path/evidence/core-run.json \
  --core-jobs /absolute/path/evidence/core-jobs.json \
  --native-run /absolute/path/evidence/native-run.json \
  --native-jobs /absolute/path/evidence/native-jobs.json \
  --artifacts /absolute/path/evidence/native-artifacts.json \
  --artifact-directory /absolute/path/evidence/artifacts \
  --output /absolute/path/new-candidate
```

The output directory must not already exist. The assembler requires:

- The expected repository identity, `push`/`master`, exact source SHA, original core/native
  workflow paths and completed successful run conclusions.
- All three expected platform jobs, assigned Runners and successful required steps. A missing,
  cancelled or unexecuted gate cannot become a pass because the workflow has a success label.
- The complete three-platform native artifact set from the selected native run, unexpired ZIPs,
  expected artifact names and official size/SHA-256 metadata matching the downloaded bytes.
- Bounded, unambiguous ZIP members with safe paths; the expected download and inventory must
  exist exactly as selected. Unexpected downloads, links, duplicate paths and unsafe entries are refused.
- Matching inventory product/version/platform/architecture/build revision and the required
  license/notice inventory entries. These inventory declarations do not constitute a full review
  of every dependency's license obligations.

The assembler copies the selected original package bytes to a new output directory, calculates
package checksums and writes `release-manifest.json` plus `SHA256SUMS`. It does not extract or
modify the macOS application archive, Debian payload or NSIS executable. The release manifest
retains actual source/run/job/artifact identities and evidence-input hashes. The supplied JSON
and GitHub-reported digests are evidence inputs, not independent publisher authentication.

## Draft creation and assets

`scripts/publish_preview.py` accepts the verified candidate directory, exact source, unique preview
tag and trusted Markdown notes. The first delivery uses these values; its existing draft prevents
this invocation from creating another draft:

```sh
python3 scripts/publish_preview.py \
  --candidate /absolute/path/new-candidate \
  --source 6822015c83722303be7708eac919fb492047745d \
  --tag v0.12.0-preview.1 \
  --notes docs/releases/0.12.0-preview.md
```

The publisher validates its inputs and always requests `draft: true` and `prerelease: true`.
The notes must be a bounded regular UTF-8 Markdown file identifying EX Pilot, the selected
release version and DEVELOPMENT status. The publisher adds the trusted repository's `LICENSE`
and `NOTICE`; a downloaded artifact cannot supply replacement release notes or repository notices.

The draft contains exactly these eight assets:

| Asset | Purpose |
| --- | --- |
| `EX-Pilot-0.12.0-linux-x64.deb` | Original Linux x64 package |
| `EX-Pilot-0.12.0-windows-x64.exe` | Original Windows x64 installer |
| `EX-Pilot-0.12.0-macos-arm64.tar.gz` | Original macOS ARM64 archive |
| `SHA256SUMS` | SHA-256 of the three packages and release manifest |
| `release-manifest.json` | Source, build evidence and file identities |
| `RELEASE-NOTES.md` | English/Chinese scope, upgrade instructions and limitations |
| `LICENSE` | Repository project license |
| `NOTICE` | Repository project attribution |

An existing tag or Release with the requested tag is refused; the tool does not overwrite it or
replace existing assets. If creation or an upload fails after a draft exists, the draft is retained
for inspection and the operation remains failed. Do not assume a missing success response means
that no draft was created. Inspect the GitHub draft and uploaded asset list before deciding on a
new request. Automatic public promotion and automatic cleanup of partial drafts are not provided.

## Review and installation

Before treating the draft as complete, confirm its target source, `draft`/`prerelease` flags, all
eight assets and each package's size and SHA-256 against the manifest. Confirm that the source
and evidence links resolve to the selected completed runs, and that DEVELOPMENT, unsigned and
non-notarized status remain visible in both the notes and manifest. Complete the separate actual
dependency-graph attribution review before any future public-distribution decision.

To verify downloaded package bytes locally, use the supplied `SHA256SUMS` with a trusted local
SHA-256 tool and retain the manifest with the downloads. The checksum proves a match with the
selected files; it does not turn unsigned downloads into authenticated signed software.

For manual installation or replacement, close the complete application/service first and confirm
that every process using the chosen database has stopped. Follow the existing
[offline inspection/backup procedure](product-quality.md#offline-inspect-and-backup), retain the old
package and verified snapshot, then [replace the complete package](product-quality.md#manual-package-replacement)
while preserving application data. This guide adds no new database commands or restore activation.

Preserve the full macOS `Execvori EX.app` bundle, symlinks and executable permissions. Windows
retains its existing installation/uninstall and shortcut identity; the external EX Pilot filename
is not an installation-identity migration. Linux retains the existing package/resource identity.
See [branding](branding.md) and [desktop packaging](desktop.md) for those compatibility decisions.

## M16 four-target DMG follow-up

The historical M13 examples and M16 preview.1 are retained as evidence, not current inputs.
The current release tooling requires Linux x64, Windows x64, macOS arm64 DMG, and macOS x64 DMG
from one exact accepted master revision. Core and native job collections and native artifacts must
contain all four targets; both macOS jobs must execute the DMG installation gate. The next M16
candidate uses a new preview tag (for example `v0.16.0-preview.2`), never replacement of an existing
draft. It has four packages and five metadata/notice assets, nine in total. Public promotion remains
separate from the existing redistribution review.
