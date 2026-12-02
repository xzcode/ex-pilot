# ADR 0010: Product metadata, isolated snapshots and independent task evaluation

Status: accepted for the M11 development candidate; execution evidence is tracked separately.

## Context

M10 retains durable actions, unknown effects, workspace guards and separate human authority.
Productization must preserve those boundaries across package replacement and data maintenance.
An old database can contain queued tasks or credentials that were revoked after its snapshot;
ordinary restore-and-start would grant authority from stale state. A successful provider turn
also does not prove the requested code task was completed.

## Decision

1. Use 0.11.0 product/package versions with build-owned metadata shared by Java, CLI and native
   packaging. CI records its actual checkout; local builds report unknown unless identified.
   Keep runtime protocol versions independent. Local diagnostics enumerate non-private fields
   and are not exposed through the M9 human gateway.
2. Continue manual, complete package replacement for unsigned candidates. Verify the native
   resource inventory, required files, size/hash, platform/architecture/version and recorded build
   revision before starting Java. Check the complete resource tree, not only listed entries.
   Unsigned checksums detect consistency problems and do not authenticate a publisher.
3. Run data maintenance offline under the store lease with verified single-link file identity.
   Refuse aliases or unknown identity capability that could select a different SQLite WAL.
   Use the existing POSIX attribute and a narrowly scoped Windows file-handle query, with JNA
   isolated to storage. Do not change the JDK-only domain/SPI/control boundary.
4. Read schema and checksummed migration history before write-open or journal changes. Before a
   nonempty schema upgrade, publish and verify an owner-private consistent SQLite snapshot.
   Keep migrations transactional and preserve their immutable history.
5. Mark backups and recovery copies as non-executable containers while leaving business and
   migration rows intact. Restore only a checksum-selected snapshot to a new path. Do not offer
   automatic activation, overwrite the live database, reconcile unknown actions or restore old
   device authority. Record incomplete publication as failure, with the destination retained.
6. Keep complete EN/ZH localization and four explicit themes consistent through shared preferences.
   Only appearance crosses tabs; authentication and execution state keep their own lifetimes.
7. Evaluate adapter contracts using actual processes, approval decisions, Git changes and an
   independent task verifier. Report contract success, task success, unsupported execution and
   live-provider evidence separately. Default tests never start a production provider.

## Consequences

Users can inspect, back up and extract a verified recovery copy using the bundled Java/CLI.
They cannot inadvertently restart an old snapshot's queue through the supported application.
Safe reactivation and public signed/automatic updating require additional explicit workflows and
are not implied by this candidate. Private snapshots require operator retention management.

JNA adds a small native binding dependency to storage/CLI/server for Windows file identity; it
does not add a runtime to the core domain or accept arbitrary native-library paths from requests.
Windows ACLs and native queries must be exercised on Windows, not inferred from Linux results.

The contract fixtures can reject a provider's false success while remaining account-independent.
They do not establish model capability, live service availability, OpenCode's production guard
behavior or remote deployment completion. Earlier deferred and rejected gates remain explicit.
