# M12 team governance handoff

## Active M12 work

The user requested M12 after the completed M11 milestone. Branch `milestone/m12-team-governance`
starts from M11 documentation HEAD `8411d70fc6ba35f8259a34bd5c02ca74ba0cac97`. Product versions are
`0.12.0-SNAPSHOT` / `0.12.0`; additive schema 9 retains M11 pre-upgrade snapshot protection.
Implementation and final-source acceptance are in progress on 2026-12-02 (Asia/Kuala_Lumpur).

The scoped feature is single-deployment governance: teams, permanent explicit project/Worker
ownership, member-scoped M9 pairing, revision-checked policy, shared insertion/claim constraints,
quota filtering before queue limits, fixed run attribution, observed incremental usage and audit.
Existing resources stay unmanaged until assigned. There is no toggle to bypass existing policy.
Managed-worktree children inherit ownership; unknown guards/leases remain accountable. M9 cannot
administer teams or mutate engineering; M8 cleanup/evidence remains valid after team suspension.

The local HTTP API and `teams` CLI commands are wired; the English/Chinese four-theme/mobile team
page, backend risk checks and packaged HTTPS/Worker gate are implemented in parallel. Actual
commands, test counts, corrections and final CI evidence must be recorded in
[M12 verification](verification/m12.md) before claiming completion. Existing M11 acceptance below
is the baseline, not a substitute for execution of this new source.

Operating details: [team services](team-services.md), [ADR 0011](adr/0011-team-governance-and-usage.md).
The commercial evaluation records prerequisites for hosted provisioning, external identity and
paid settlement; none is activated by this development phase. Keep the local administrator trust
boundary explicit. No branch merge, payment, cloud resource, release or public deployment is authorized
by a fixture outcome. Provider/account gates and the earlier rejected OpenCode destination remain
separate. Do not start an unrelated feature stage before M12 evidence and handoff close.

## Historical M11 handoff

## Accepted M11 outcome

M11 implementation and all scoped account-independent acceptance gates are complete on
2026-12-02 (Asia/Kuala_Lumpur). Application artifacts are `0.11.0-SNAPSHOT`; Web/native packages
are `0.11.0`. Runtime profiles retain their independent versions. Branch
`milestone/m11-quality-productization` is published in
[draft PR #10](https://github.com/xzcode/execvori-ex/pull/10), stacked on
`milestone/m10-engineering-automation` at `3295389293e8b5096ad85f47a3b0e5a44335696b`.
The PR remains open and unmerged; no release or deployment is performed.

| Identity | Accepted value |
| --- | --- |
| Implementation | `8ff15d30fd1f16384d87c3c3ecc53973d245aa3a` |
| Source tree | `fb625cf4ad2fbe30e0b7bc366699222586809f47` |
| Actual CI checkout / embedded build revision | `8924f0a935aba76e2d49d79b5307f4ffed0223c6` |
| Actual checkout tree | `fb625cf4ad2fbe30e0b7bc366699222586809f47` |
| Database schema | `8` |

The [final core run](https://github.com/xzcode/execvori-ex/actions/runs/46805409032) and
[final native run](https://github.com/xzcode/execvori-ex/actions/runs/46805408890) both succeed on
attempt 1 at this implementation. The Git commit API, checkout logs and product metadata confirm
the actual checkout and identical source tree. Earlier-source passes remain historical evidence.

## Delivered behavior

- Java, Web and native package versions agree. Local `system info` / `GET /api/v1/system/info`
  and About expose a deliberate support-field whitelist without private paths, environment,
  prompts, logs or credentials. M9 human HTTPS does not expose this endpoint or About.
- Before starting Java, the native shell verifies the complete bounded resource inventory,
  required runtime/CLI/server files, hashes, sizes, platform, architecture, product version and
  actual build revision. The package includes Java 21, the offline CLI and dependency notices.
- Offline `storage inspect`, `backup` and checksum-selected `restore` share normal cross-process
  ownership. Read-only compatibility checks precede write-open; an older nonempty schema gets
  a private verified snapshot before transactional migration. M10/M11 both use schema 8, so
  replacing that version does not invent a migration or a repeated upgrade backup.
- SQLite snapshots include committed WAL data. Multiple/unknown hard links are refused using
  POSIX identity or a narrow Windows native-handle binding; the actual two-process regression
  verifies that an alias cannot silently omit committed WAL history. Output paths are new and
  private; failures retain an explicit incomplete-output warning rather than a success receipt.
- Backup/recovery containers preserve history but remain non-executable. Restore creates only
  an isolated inspection copy; it never activates old queues, credentials, revoked devices or
  unresolved operations. The original database and verified snapshot remain available.
- Shared English/Chinese and four-theme preferences cover system-language ordering, cross-tab
  synchronization, blocked-storage fallback, localized dates/names and responsive About controls.
  About supports exact keyboard focus cycling, Escape/focus return and redacted diagnostic copy.
- A common three-adapter evaluation catalog combines real disposable Git edits and approvals
  with independent result verification. Protocol-contract completion, positive task success,
  negative-task rejection and unsupported platforms are recorded separately.

The operating contract is [product quality and data protection](product-quality.md); design and
tradeoffs are in [ADR 0010](adr/0010-product-quality-and-data-protection.md). The full execution
record, historical corrections, exact jobs and artifacts are in [M11 verification](verification/m11.md).

## Final-source verification

All core platforms pass the Vue build, five Node boundary checks and all six M11 packaged groups.
Java failures/errors are zero; the existing platform skips remain explicit.

| Platform | Java passed / skipped | Packaged groups | Actual native acceptance |
| --- | --- | --- | --- |
| Linux | 342 / 0 | 83 / 83 | 9 Rust tests; extracted Debian lifecycle and four native WebView checks |
| Windows | 301 / 41 | 59 / 59 | 10 Rust tests; NSIS installation in a Chinese/spaced path and installed lifecycle |
| macOS ARM64 | 302 / 40 | 59 / 59 | 9 Rust tests; application-bundle lifecycle and executable-permission archive |

Every native platform additionally passes three bundled-Java lifecycle checks and all five M11
bundled offline-data groups. Installed/extracted packages verify bundled Java, loopback ownership,
graceful stop and stable-origin restart. Windows' final data cleanup succeeds, and its actual
bundled runtime covers Chinese argument paths and retained Chinese history. The host-JDK core
fixture honestly reports its separate ASCII/spaced argument-path limitation. All 98 Windows
storage tests, including all eight maintenance cases, execute without skips; the 41 skips are
40 existing native secure-directory assumptions and one Worker assumption. macOS retains 40
existing secure-directory capability skips.

Linux passes all sixteen browser cases: thirteen rendered flows and three client-state checks.
Five final-source About screenshots (four English themes and Chinese mobile) are visually
inspected. The original 4.5 contrast threshold, exact focus assertions, clipboard whitelist and
mobile overflow checks pass. Windows/macOS browser execution is not claimed. Local Chromium's
missing binary and previously recorded pinned-download HTTP 403 remain separate from the
successful rendered CI results.

Linux and macOS each pass eighteen fixture contracts: three positive tasks succeed and fifteen
negative tasks are correctly rejected. Windows executes six Codex contracts, with one positive
task and five negative rejections; twelve Claude/OpenCode scenarios remain `NOT_RUN_UNSUPPORTED`.
Two actual Windows session requests verify HTTP 503 / `RUNTIME_UNAVAILABLE` without a session or
provider execution. Every report keeps live-provider calls/accounts at zero and live task quality
`NOT_RUN`. These results do not establish live-model quality.

## Artifacts and documentation closure

[M11 verification](verification/m11.md#final-artifacts-and-evidence-verification) records all seven
final artifact IDs, ZIP sizes and SHA-256 values. API and upload-log digests agree. Complete Linux
and Windows core evidence archives are also downloaded and rehashed; real Windows native report,
manifest and lifecycle entries are read with ZIP CRC checks. Full native archives are not locally
rehashed. Evidence retention is seven days (2026-12-09), candidate retention fourteen days
(2026-12-16), dates in Asia/Kuala_Lumpur.

The documentation-only closure updates only the two READMEs, roadmap, handoff and M11 verification.
It changes no executable source, dependency, test, build resource or workflow input. The packaged
product guide remains at the tested implementation. Keep accepted code
`8ff15d30fd1f16384d87c3c3ecc53973d245aa3a` distinct from the later `[skip ci]` documentation HEAD
recorded in the PR; that HEAD is not represented as a newly tested executable build.

## Preserved prior gates and limits

[M10 verification](verification/m10.md) retains accepted implementation
`39a6876f2a491bc913d2d6d1c3cb559946376fb4`, its final core/native results and all twelve earlier
browser cases. [Draft PR #9](https://github.com/xzcode/execvori-ex/pull/9) remains stacked on M9.
[M9 verification](verification/m9.md) retains implementation
`3bbf2cfa2559f54f82c3e7286dd717941e93ea4e`; [M8](verification/m8.md), [M7](verification/m7.md),
[M6](verification/m6.md), [M5](verification/m5.md), [M4](verification/m4.md),
[M3](verification/m3.md) and [M2](verification/m2.md) retain their precise historical coverage.

Real-provider/account-dependent gates remain deferred because the user cannot provide the related
accounts. Keep provider credentials, managed homes and mandatory policies intact. The earlier
OpenCode request to `models.opencode.ai` was rejected by automatic approval review; do not retry
it through another route. Live CI/deployment accounts and remote completion remain separate gates,
not inferred from a fixture or an HTTP receipt.

M7 graph completion still requires independent integration/acceptance. M8 Worker credentials,
M9 human access and M10 engineering authority remain independent; remote human roles do not gain
engineering mutation authority. Unknown effects retain their operation intents and workspace
guards, without automatic replay, resumption or reconciliation. Offline recovery adds no new
activation or authority path.

Engineering commands run with host permissions; workspace ownership is not an OS sandbox.
Ignored generated files are not automatically verified deployment artifacts. Active Git hooks,
signing and unsupported destination rewrites require the operator's client rather than bypassing
policy. Windows/macOS retain the earlier explicit native secure-directory file-profile refusal.
Desktop packages remain unsigned candidates with manual complete-package replacement; responsive
mobile Web does not establish native mobile apps, public deployment, offline operation or WAN availability.

## Scope after M11

The scoped M11 implementation and acceptance are closed. M12 hosted workers, team access, billing
and enterprise policies remain optional commercial work and have not started. Signing, notarization,
public distribution, automatic updating, reviewed recovery activation and live-account acceptance
retain their own prerequisites and are not inferred from M11 completion.
