# Dependency and attribution policy

## Current baseline

Project-owned source is Apache-2.0. The [LICENSE](../LICENSE) is the canonical full text published by the [Apache Software Foundation](https://www.apache.org/licenses/LICENSE-2.0.txt); the project [NOTICE](../NOTICE) records attribution. Third-party packages keep their own licenses and notices.

| Area | Current dependency boundary |
| --- | --- |
| Domain, runtime SPI, stub and control | JDK only at runtime; the control module defines storage interfaces without importing an implementation |
| SQLite storage adapter | `org.xerial:sqlite-jdbc:3.54.1.0`, BOM-managed Jackson for known records, and `net.java.dev.jna:jna:5.19.1` for Windows file-link identity |
| Optional Codex adapter | Runtime SPI plus BOM-managed `jackson-databind` for bounded JSON-RPC messages; installed Codex is an external executable |
| Claude Code / OpenCode adapters | Runtime SPI, BOM-managed Jackson for explicit stdio/ACP frames, and the existing SQLite JDBC version for read-only OpenCode account-presence checks; provider executables and authentication remain external |
| CLI | Project modules and JDK HTTP client for online control; the storage adapter and its dependencies for explicitly offline data maintenance |
| Server | Spring Boot / WebFlux / Actuator and their managed dependencies |
| Unit tests | JUnit Jupiter; server tests also use Spring's test facilities |
| Build | Maven Wrapper, centrally pinned Maven plugins and Spring Boot dependency BOM |

The exact dependency graph is determined by POMs and the resolved Maven artifacts, not this summary. This implementation does not claim a completed automated vulnerability scan or exhaustive transitive-license audit. The build and smoke checks verify compilation and behavior, not the security or license status of every dependency.

## M1 storage dependencies

The root POM pins Xerial SQLite JDBC to `3.54.1.0`. The storage module owns JDBC connections, migrations and the local database lock; other core modules depend on `ExecutionStore`, not the driver. Online CLI commands communicate with the server over JDK HTTP. M11 adds explicit offline storage commands which acquire the same database lease and refuse a running owner; they cannot be combined with `--server`.

Jackson Databind follows the explicitly versioned Spring Boot BOM. `EventCodec` maps each known event type to a specific payload record. It does not enable arbitrary class-name polymorphism or accept a class name from stored JSON. Changes to payload types or codec behavior need migration/compatibility consideration and a relevant round-trip test.

The JDBC package includes platform-specific native components. Verify supported packaged targets when upgrading it, preserve its notices, and distinguish the driver's redistribution terms from those of the SQLite engine it embeds. Keep it out of domain, SPI and control. M11's CLI includes storage only for offline maintenance. M3's external adapter reuses this same version only for read-only schema/account-existence checks; it never selects credential values. Do not copy native binaries into the source repository.

## M11 identity and packaged notices

The JDK exposes `unix:nlink` on the supported POSIX filesystems but no equivalent public Windows
basic/DOS link count. Path canonicalization alone does not distinguish hard links, which can
select a different SQLite WAL name. Storage therefore pins JNA core `5.19.1`, without
`jna-platform`, for a small Windows `CreateFileW`/`GetFileInformationByHandle`/`CloseHandle` binding.
Only the Windows branch loads Kernel32. It accepts no request-provided native library or function.
Unknown or multiple links are refused before SQLite opens that source. Domain/SPI/control retain
their JDK-only production dependency boundary.

[JNA's upstream license](https://github.com/java-native-access/jna/blob/master/LICENSE) permits
Apache-2.0 or LGPL-2.1-or-later for JNA's own code; this project uses the Apache-2.0 option and
retains the upstream notices for bundled third-party code. The pinned dependency and its native
resource loading must be exercised on the actual Windows package. This records a scoped API and
dependency review, not an exhaustive vulnerability or redistribution audit.

The native inventory verifier directly uses `sha2 = 0.11.3`, already present at that exact version
in the locked Tauri dependency graph; no transitive version is upgraded. Preparation also copies
license/notice files from the exact nested Java artifacts and records their SHA-256, covering the
bundled shaded CLI as well as the service. Embedded upstream metadata remains in the server's
nested JARs. The explicit notice inventory identifies artifacts without embedded notices rather
than claiming an exhaustive release-level attribution audit.

## Adding or updating a dependency

M2's Codex adapter reuses the BOM-managed Jackson dependency for explicit JSON tree decoding;
it does not enable class-name polymorphism. The adapter uses the installed Codex executable's
app-server interface, adds no Codex Java SDK, and bundles neither that executable nor provider
credentials. The provider's own license, service terms and authenticated access remain separate.

1. Explain the required capability and why the JDK or an existing dependency is insufficient.
2. Prefer an upstream-maintained package and its official repository/artifact. Pin a version, or use an explicit centrally managed BOM version. Avoid dynamic ranges and third-party snapshot dependencies in a distributable build.
3. Inspect the direct and relevant transitive licenses, copyright notices and redistribution requirements. Record additional notices when needed; do not assume all dependencies share the project's license.
4. Review maintenance status, advisories and runtime permissions relevant to the use case. Record compatibility tradeoffs when an upgrade changes behavior.
5. Verify the affected contract or workflow and document the observed result. Keep framework/vendor dependencies outside the domain and runtime SPI.

Maven distribution updates must update the wrapper distribution URL and checksum together. See the [official Maven Wrapper documentation](https://maven.apache.org/wrapper/) for supported wrapper configuration.

## Source and distribution rules

Do not copy code, branding, fixtures or assets from reference products without recording their origin and applicable terms. Studying an interface or architectural pattern does not require importing that product's implementation. The M1 baseline imports no source from Codex, T3 Code or other agent products.

Preserve applicable `LICENSE`, `NOTICE` and copyright files when packaging project source and dependencies. The server's nested dependencies retain their own embedded metadata. Before publishing a distributable release, review the resolved runtime graph and ship additional attributions required by the actual packaged artifacts. Source licensing does not settle trademarks, model-service terms or subscription authentication rules.

Generated outputs, local caches, downloaded SDKs and private package credentials do not belong in Git. Builds must not depend on an undocumented private artifact repository. Any future commercial integration needs its own documented interface and redistribution review.

## M3 Web console dependencies

Vue 3.5.46 is the UI runtime; Vite 8.4.0, its Vue plugin 6.0.11, TypeScript 5.9.3, vue-tsc 3.3.14 and Playwright 1.65.1 are development/build/test tools. The npm lockfile pins the resolved graph and integrity values. Vue is MIT-licensed; Vite generates third-party-licenses.md alongside the browser assets, which is packaged into the JAR. The build does not load a remote CDN at runtime. Build tools and the test browser are not shipped. A complete release-level license/advisory audit remains required.

## M3 native desktop and external providers

The native shell uses Tauri 2 with the exact Cargo dependency graph in `apps/desktop/src-tauri/Cargo.lock`
and a pinned Rust toolchain. Its npm lockfile pins the Tauri build CLI. The desktop preparation script
copies published Rust dependency license/notice files and records package versions, license identifiers
and source repositories. The platform JDK's `jlink` output retains its runtime legal notices; the Java
server retains its existing nested dependency metadata. Unsigned candidates are build/acceptance
artifacts; this does not claim a complete release-level redistribution or advisory audit.

The Claude Code and OpenCode integrations implement protocol adapters without bundling either
provider executable, SDK runtime, auth home or credentials. The small OpenCode guard plugin is
project-owned code staged in a private per-attempt directory and removed after confirmed cleanup.
Its job is to narrow the provider's exposed tools and approval behavior. Provider CLI versions and
official interface references are recorded in [external-runtimes.md](external-runtimes.md).

The guard's test-only npm workspace pins `diff` 8.0.4 (BSD-3-Clause) to check patch reconstruction
against the reviewed ACP behavior. It is not imported by the production guard or shipped in the
Java/native runtime. Its lockfile is checked in alongside the protocol tests.

## M17 native terminal candidate

The server-only PTY transport candidate pins JetBrains pty4j 0.14.0 (EPL-1.0), Kotlin stdlib
2.4.20 (Apache-2.0), and JNA platform at the existing 5.19.1 version. The JDK process pipes
do not supply a real PTY or resize operation. No PTY authority is exposed by this slice.
[Terminal transport](m17-terminal-transport.md) records the explicit integration and native
redistribution prerequisites; no candidate package may be promoted on transport tests alone.

The local terminal console uses pinned MIT packages @xterm/xterm 6.0.0 and
@xterm/addon-fit 0.11.0; the web build's third-party license output includes
their notices. The private pty4j EPL/native redistribution review remains a
release gate; successful package builds are not a legal review.

## M17 PTY artifact provenance and Windows directory identity

The packaged notice inventory now supplements the exact pty4j 0.14.0 JAR with
upstream EPL-1.0 license/NOTICE, pinned source references and a per-native-file
digest inventory. The build refuses an unreviewed artifact version or digest.
See [supplementary materials](third-party/pty4j-0.14.0/SOURCE-AND-NATIVE-REVIEW.md).
The remaining native-component attribution review is still required for release.

The Windows directory-identity candidate uses the storage module's existing JNA
dependency to query a local directory handle without following final reparse
points. GetFileInformationByHandleEx(FileIdInfo) supplies a volume serial and
128-bit file identifier; creation time is also retained. The helper rejects
non-fixed drives and unverifiable/reparse components. Domain/control remain
JDK-only; no new native library is introduced. This extends, rather than weakens,
the existing workspace identity boundary.
