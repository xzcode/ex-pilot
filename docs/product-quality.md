# Product quality, data protection and manual upgrades

M17 uses development application **0.17.0-SNAPSHOT**, with Web/native packages at
**0.17.0** and database schema 12, retaining the M11 package and data-protection contract. Runtime
protocol profiles keep their own versions. This development candidate has no trusted distribution
signature; ad-hoc Mac integrity sealing is separate from Developer ID signing and notarization.
Package replacement is manual; there is no automatic update download or installation.
Current source-specific platform/browser checks and their pending status are recorded in
[M17 verification](verification/m17.md). Earlier M16 acceptance retains its own source identity.
The original quality and task-contract baseline remains in [M11 verification](verification/m11.md).

## Product information

The local console's **About** dialog shows the product version, milestone, build revision, Java,
platform, current database schema and update mode. It fetches this information only when opened.
The copy action explicitly selects the documented fields; it does not include project paths,
database locations, environment variables, prompts, logs, device identities or provider credentials.
The same read-only result is available through:

```sh
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar system info
```

The local endpoint is `GET /api/v1/system/info`. M9 remote devices do not receive this endpoint or
the About entry point. They retain their existing scoped supervision routes.

CI embeds its actual checkout SHA into both Java metadata and the native shell. Local builds
default to `unknown`; an unverified working tree is not represented as a published commit.
The build identity is useful provenance, not a signature or remote attestation. A later
documentation-only commit must remain distinguishable from the source actually tested.

## Manual package replacement

Use one complete package for the intended platform and architecture. The product version,
installer metadata, native shell, CLI and service agree through `scripts/product_metadata.py`.
Before Java starts, the shell checks a bounded inventory of every bundled resource against its
size and SHA-256, verifies required runtime/service/CLI files and rejects missing, extra or
out-of-scope files, mismatched versions, platforms, architectures and recorded build revisions.
This detects incomplete, mixed or corrupted installations. The inventory is unsigned and does
not authenticate a publisher against an attacker who can replace the shell and inventory.

To replace a development package:

1. Finish or pause work and close the application normally. Keep any retained workspace guards
   and follow their existing process/target reconciliation requirements.
2. Confirm that all processes using the selected database have stopped. Use the offline inspect
   and backup commands below, saving the returned snapshot SHA-256 and its manifest.
3. Keep the old package and the verified snapshot. Replace the complete application package,
   preserving its per-user application data directory. Do not mix a new shell with old resources.
4. Start the new application and inspect its About information and retained project/run history.
   If startup reports incompatible data or a package mismatch, preserve the files and investigate
   that explicit failure; do not edit migration versions or remove an ownership lock.

The desktop retains its existing local origin across restart. This preserves browser preferences
when replacing a package without deleting application data. A port conflict remains a startup
failure; the shell never adopts an unrelated listener.

The standalone server's default database is `~/.execvori/execvori.db`, unless configured with
`execvori.database.path`. The native desktop uses Tauri's per-user application data directory for
`io.execvori.desktop`, separate from the standalone default. Always select the actual database
for the instance you stopped. Moving or deleting the application bundle does not select a new
data directory or reconcile an interrupted external operation.

## Offline inspect and backup

Maintenance commands run locally against an explicitly named database. They reject `--server`;
ordinary project/run commands continue to use HTTP. Maintenance cannot bypass an active store's
cross-process lease. Database files must have a verifiable single hard link: aliases can cause
SQLite to read a different WAL name, so multiple or unknown link counts are refused. POSIX uses
its link-count attribute; Windows queries an actual file handle through the narrow JNA binding.
These checks do not create an OS sandbox or protect against a malicious host owner.

```sh
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar \
  storage inspect --database /absolute/path/execvori.db

java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar \
  storage backup --database /absolute/path/execvori.db \
  --output /absolute/path/backups/before-update.sqlite
```

`inspect` validates the immutable migration history and database integrity without migrating or
changing journal mode. It reports the actual history schema, supported schema, container header,
snapshot kind and whether the file is quarantined. A missing input is not silently initialized.

`backup` uses SQLite's snapshot API on the inspected transaction, including committed data still
in a crash-surviving WAL. It validates the snapshot, marks it as a non-executable backup container,
and calculates SHA-256 over the final published bytes. The returned JSON includes `file`,
`manifest`, `schemaVersion`, `sha256`, `bytes`, `consistent`, `kind` and `recoveryQuarantined`.
The companion `<snapshot>.manifest.json` retains the same receipt. Existing output, manifest or
SQLite sidecar paths are never replaced.

Snapshots and manifests use owner-only POSIX permissions or a verified owner ACL on Windows.
If private permissions cannot be provided, publication fails explicitly. A snapshot contains
project/run history, prompts, evidence and authentication hashes from the database and remains
sensitive. The operation does not copy provider homes, configuration files, API keys or TLS
private keys. No upload is performed.

If publication fails after creating an output, the operation returns failure and retains that
incomplete destination for inspection. Check the stated output and manifest before choosing a
new destination. The absence of a successful receipt must not be interpreted as a valid backup.

## Schema upgrade protection

The store checks application identity, schema version, ordered migration names and checksums
using a read-only connection before opening for writes. A future schema, changed migration
history or quarantined snapshot is refused before journal-mode changes.

When a nonempty older schema needs migration, startup first creates a verified snapshot under:

```text
<database>.backups/pre-v<old>-to-v<current>-<time>-<unique-id>.sqlite
```

The migration and its history advance transactionally. A SQL migration failure rolls back its
changes and retains the pre-upgrade snapshot. Reopening the same schema does not create another
upgrade backup. M10 and M11 use schema 8; M12 adds schema 9 for team governance, and M14 adds schema
10 for explicitly linked conversation follow-ups; M15 adds schema 11 for project notes and frozen
run-context snapshots. M16 adds schema 12 for reviewed collaboration plans, node-attempt
history and integration intents. The existing migration machinery retains its verified
pre-upgrade snapshot before migrations; development-version compatibility is not an M16 deliverable. A same-schema restart does not create a
backup on every launch. Backups are retained until the operator removes
them; automatic retention pruning is not implemented.

M14's Agent workbench also keeps private encrypted provider/model/template configuration beside
the database. That configuration and its local encryption key are separate from a SQLite snapshot;
a database-only backup does not include provider credentials. Retain the configuration and key
together using the [workbench backup procedure](agent-workbench.md#configuration-and-backup).
Never place either file in an authorized project workspace or source control.

Do not use a previous binary on a database written by an incompatible schema. A previous binary
may perform writes before its eventual version refusal; M11's reordered preflight does not
retroactively change that older executable.

## Restore into an isolated recovery copy

A database snapshot cannot establish what happened after it was taken. Activating an old copy
could repeat queued work or restore an older device-revocation state. M11 therefore provides
**restoration for offline inspection and extraction**, with no automatic reactivation:

```sh
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar \
  storage restore --backup /absolute/path/backups/before-update.sqlite \
  --sha256 FULL_64_CHARACTER_SNAPSHOT_SHA256 \
  --output /absolute/path/recovery/inspection-copy.sqlite

java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar \
  storage inspect --database /absolute/path/recovery/inspection-copy.sqlite
```

The source checksum must match the copied private bytes. Restore publishes only to a new path,
preserves the original database and snapshot, retains all migration and business rows and returns
a new receipt for the recovery copy. No activation flag is available. Do not manually clear its
container marker or relabel it as a current database.

Backup and recovery files have distinct `application_id` markers (`EXBK` / `EXRQ`) and the
deliberately non-executable `user_version = 2147483647`. Their original `schema_migrations` rows
are unchanged. The maintenance reader understands this container and reports the actual schema;
normal startup rejects it. The older M10 version check also refuses the header, preventing old
queues from starting, although that old binary can change journal metadata before refusing.
Use disposable copies for any old-binary diagnostic, preserving the verified backup separately.

M11 does not provide automatic disaster recovery, merge a snapshot with later effects, reactivate
old invitations/devices/Workers, release unknown workspace guards or resume historical operations.
Those facts must be reviewed against current hosts and external targets before a future recovery
workflow could safely grant new execution authority.

## Bundled offline tools

Native packages include the same CLI at `resources/cli/execvori-cli.jar`, alongside their own Java.
You can use these tools after closing the application; a separately installed JVM is unnecessary.
For example, with `EX_RESOURCES` set to the installed package's `resources` directory:

```sh
"$EX_RESOURCES/runtime/bin/java" -jar "$EX_RESOURCES/cli/execvori-cli.jar" \
  storage inspect --database /absolute/path/execvori.db
```

On Windows use `runtime\bin\java.exe`; in PowerShell invoke a quoted executable path with `&`.
Use this bundled Windows runtime when command arguments contain Chinese or other characters
outside the host's active code page. An unmodified Windows JDK launcher can lose those characters
before Java receives its arguments; changing Java's file encoding cannot reconstruct them.
The bundled launcher already carries the documented UTF-8 process manifest. Core host-JDK tests
therefore report ASCII argument-path coverage on Windows, while the bundled data gate requires
actual Chinese/spaced database, backup and recovery paths. Both verify Unicode stored history.
Keep the entire package available, including runtime libraries and notices. Java dependency
notices are copied from the exact nested artifacts into `resources/notices/java`; the package
also retains Java runtime and Rust dependency notices.

## Languages, themes and accessibility

The fully supported UI locales remain English and Simplified Chinese. System mode uses the
browser's preferred-language order, selects the first supported language and falls back to
English. An explicit choice persists across reloads; switching back to system mode responds to
language changes. All panels share the same preference state. Cross-tab synchronization carries
only language and theme, never credentials or execution state. If browser storage is blocked,
the current page remains usable with in-memory preferences.

Dates follow the selected language. Language/theme selectors and action labels are localized;
raw provider evidence and event identifiers keep their original provenance. System appearance
and four explicit themes—black, gray, white and soft white—share keyboard focus, readable semantic
colors and responsive controls. About supports keyboard opening, Escape, focus return, error
retry, selected-field copying and manual selection if clipboard access is unavailable. These
features and scoped contrast checks do not constitute an exhaustive accessibility certification.

## Adapter contracts and task evaluation

Run `python3 scripts/m11-evaluate.py --list` to inspect the versioned catalog without starting a
provider. The default fixture gate uses the actual packaged service and real temporary Git
repositories for Codex, Claude Code and OpenCode protocol peers. Each supported adapter receives
the same defective interval-merging task and six scenarios: repair, false success, faulty repair,
denial, crash and cancellation. Only an approved peer writes its proposed edit; the evaluator
does not install the answer. An independent verifier outside the workspace checks the result.

The machine-readable report distinguishes `contractPassed` from `taskSucceeded`, records the
package/source/verifier identities, actual diff/events/approvals and separates unsupported cases
from passed ones. A runtime `SUCCEEDED` with unchanged or incorrect code is a failed task.
Windows' unsupported external file profiles are actively refused before provider execution and
reported as not run; their missing task cases are not counted as successful contracts.

These deterministic cases validate adapter wiring and evaluation behavior, not model quality or
a live-account success rate. The explicitly opted-in live mode reuses the prior M2/M3 task and
verifier and keeps all account, policy and destination prerequisites. It is not executed by the
default suite or this milestone's account-independent gate. The previously rejected
`models.opencode.ai` request must not be retried through another path.

See the [evaluation guide](../scripts/evaluations/README.md), [runtime contract](runtime-contract.md)
and [M11 architecture decision](adr/0010-product-quality-and-data-protection.md).
