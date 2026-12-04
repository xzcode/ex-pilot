# Native desktop application

EX Pilot's Tauri 2 shell displays the same Vue console as the local Web interface. A desktop
package includes the Web-enabled server JAR, the offline-capable CLI and a Java 21 runtime built for that platform.
End users do not need Node, Rust, Maven or a separately installed JVM. Linux needs WebKitGTK
4.1; Windows requires Windows 10 1903 or later and uses WebView2. Current packages are unsigned development candidates, not a signed
or notarized public release. M11 supports manual replacement of a complete package and protects
data-format upgrades; signed distribution and an automatic updater are not implemented.

## Local ownership and security

Before starting Java, the shell validates `resources/manifest.json` against its product version,
platform, architecture and embedded build revision. A bounded inventory covers every bundled
resource except the manifest itself, including the runtime, service and CLI. Missing or extra
files, unsafe paths, wrong sizes or SHA-256 values, and mixed recorded builds prevent startup.
This unsigned inventory checks package consistency; it does not authenticate the publisher or
protect against an attacker who can replace the shell and its inventory. Local builds default
to an `unknown` revision and cannot distinguish two unrecorded builds by revision alone.

The shell then starts exactly its bundled Java executable and server JAR through direct process argv.
The server initially binds `127.0.0.1` on an OS-selected port. The shell retains that port in
its private data directory and binds the same port on subsequent launches, keeping the browser
origin and theme/language preferences stable. A busy port causes an explicit startup failure;
the app never attaches to whichever process owns it. The child announces readiness and its
PID on the pipe owned by the shell; the shell checks that the PID matches its own child.
There is no port reservation race, remote URL argument, arbitrary command path or external
server attachment mode. The WebView may navigate only within the resulting exact origin.
New windows and downloads are denied. No native IPC capability or shell/filesystem plugin is
granted to the WebView; the existing same-origin browser token and HTTP access checks apply.

On Windows, the launcher converts Tauri's canonical resource paths to ordinary local drive
paths only when that conversion preserves their exact meaning. This avoids a bundled HotSpot
startup failure with Windows verbatim paths. Special device/UNC paths and canonical paths too
long to convert safely fail with an explicit unsupported-path message before Java starts;
use a shorter local installation and application-data directory with ordinary Windows names.
Spaces and Unicode remain intact in the executable, JAR and database arguments.
The staged Windows Java launcher also receives an application manifest setting for the UTF-8
process code page. Its original execution level, UI access, compatibility and other manifest
settings are preserved and verified. The package carries the original/updated manifests,
source/result hashes and a modification notice. Any embedded source signature is removed with
the Windows SDK before editing resources; the resulting PE certificate directory is checked
to be empty. This modified development runtime is unsigned and is not claimed to retain
vendor-signature validity. The minimum Windows version is a documented compatibility requirement, not an
installer-enforced operating-system gate.

The desktop uses a persistent database in Tauri's per-user application data directory for
`io.execvori.desktop`, separate from the standalone server's default `~/.execvori/execvori.db`.
Opening a second instance never adopts another process or overrides the SQLite ownership lock.
The startup window reports a conflict instead. Provider credentials remain with their own CLIs;
the desktop stores none. Provider opt-in environment settings are inherited by the local server,
so installing a desktop package does not automatically authorize an external runtime or workspace.

Closing the native window closes the parent's stdin pipe. The Java desktop lifecycle component
then closes the Spring context through its existing normal shutdown path. This pauses interrupted
external execution and retains uncertain workspace guards; it does not make cancellation,
cleanup or orphan-process claims. The native shell waits up to 30 seconds for its child to stop.
If stopping is still uncertain, the application remains open and reports that it is still stopping.
There is no forced provider kill or automatic guard reconciliation. An unexpectedly stopped
server is shown as a stopped service; close and reopen the app to replay durable history.

The parent pipe also closes if the native shell crashes. As elsewhere, a hard-killed Java process
or an uncooperative provider can leave an interrupted guard that needs explicit reconciliation.
This desktop lifecycle does not replace the existing execution isolation and recovery boundary.

## Manual upgrades and offline tools

Close the application normally and confirm the selected database is no longer in use before
inspecting or backing it up. Keep the old package and a verified snapshot, then replace the
complete application package while preserving its per-user data directory. Do not mix a new
shell with another package's resources. The retained local origin keeps language/theme preferences
stable; a conflicting listener still causes an explicit startup failure.

The current database schema is 12.
The store validates data compatibility before opening for writes. When an older schema needs
migration, it first creates a verified snapshot in `<database>.backups/`; the migration and its
history advance transactionally. M10 and M11 both use schema 8, so replacing M10 with M11 at that
schema does not create a migration or a new snapshot on every launch. Incompatible data remains
an explicit startup refusal. Never edit migration history or remove SQLite sidecars to bypass it.

The bundled CLI is `resources/cli/execvori-cli.jar`; run it with the same package's
`resources/runtime/bin/java` (`java.exe` on Windows). It provides offline `storage inspect`,
`storage backup` and `storage restore` without requiring a system JVM. Restore publishes only a
new, quarantined recovery copy for inspection and extraction; it cannot replace the live database
or reactivate old tasks, device sessions or retained operations. Full commands, checksum receipts,
private-file requirements and recovery limits are in
[product quality and data protection](product-quality.md). These commands do not reconcile an
interrupted provider or clear workspace guards.

## Build a package

Build on each target OS with its supported full JDK 21, Node 24 and Rust 1.100.1. Native
prerequisites are listed in the [official Tauri prerequisites](https://v2.tauri.app/start/prerequisites/).
On Linux the required development packages include `libwebkit2gtk-4.1-dev`, `libxdo-dev`,
`libssl-dev` and `librsvg2-dev`; a C/C++ toolchain and `pkg-config` are also required.
Windows builds also require the Windows SDK `mt.exe` and `signtool.exe` tools (normally included with
the C++ desktop build tools). The preparation step fails if the tool or manifest verification
is unavailable. The [Microsoft UTF-8 process-code-page documentation](https://learn.microsoft.com/en-us/windows/apps/design/globalizing/use-utf8-code-page)
describes the per-executable setting and Windows 10 1903 compatibility boundary.
The [SignTool documentation](https://learn.microsoft.com/en-us/windows/win32/seccrypto/signtool)
defines the signature removal operation used on the staged executable.
The official [Tauri resources guide](https://v2.tauri.app/develop/resources/) explains the bundle
resource mapping used by this package. Icon formats are generated from the pinned EX Brand
V1.0 asset, without redesigning it.

From the repository root, on Linux/macOS:

```bash
cd apps/web
npm ci --ignore-scripts --no-audit --no-fund
npm run build
cd ../..
python3 scripts/product_metadata.py
./mvnw -B -ntp clean verify
cd apps/desktop
npm ci --ignore-scripts --no-audit --no-fund
cd ../..
python3 scripts/prepare-desktop.py
python3 scripts/m3-desktop-smoke.py --resources apps/desktop/src-tauri/resources
python3 scripts/m11-smoke.py --resources apps/desktop/src-tauri/resources --skip-evaluations
cd apps/desktop
cargo test --locked --manifest-path src-tauri/Cargo.toml
npm run build -- --bundles deb
```

Set `JAVA_HOME` to the full target-platform JDK, with `cargo` on PATH. Use `mvnw.cmd` and
`python` where appropriate on Windows. The final bundle type is `nsis` for Windows and `app`
for macOS. Linux `.deb`, Windows NSIS `.exe` and macOS `.app` candidates appear under
`apps/desktop/src-tauri/target/release/bundle/`. A macOS `.app` must retain its complete contents
and executable permissions when transferred. The new native download flow produces `EX-Pilot-0.17.0-macos-arm64.dmg` on Apple Silicon and
`EX-Pilot-0.17.0-macos-x64.dmg` on Intel (`macos-15-intel`). Open the matching disk image and
drag `EX Pilot.app` to Applications. Its bundle identifier and data locations are unchanged.
Each native runner checks and, if needed, ad-hoc signs runtime Mach-O files before hashing the
resource inventory, then ad-hoc seals the assembled app. It verifies the recursive signature,
mounts the exact DMG read-only, checks its Applications link, copies the app, verifies signatures
again and exercises the actual lifecycle before staging release evidence. Gatekeeper assessment
is logged separately: ad-hoc signing does not establish Developer ID trust or notarization.
The historical preview.1 archive and preview.2 DMGs are unchanged.

`product_metadata.py` verifies the 0.17.0 product versions across Maven, Web/desktop package files,
locks, Cargo and Tauri. Runtime adapter/profile versions remain independent. CI passes its actual
checkout SHA as Maven's `execvori.build.revision` and Rust's `EXECVORI_BUILD_REVISION`; the staged
service/CLI metadata and native shell must agree. Ordinary local builds leave both at `unknown`.
Do not label an unverified working tree with a published source revision.

`prepare-desktop.py` refuses mismatched service/CLI product metadata or a server JAR without both
the compiled Web console and desktop lifecycle component. It stages a `jlink` runtime, the server
and CLI, Apache license/notices, pinned brand provenance,
published Rust dependency license files and an inventory of bundled files with SHA-256 values.
Java's own runtime license files remain in the `runtime/legal` directory. The build never copies
provider homes, credentials, project files, task histories or local configuration into the package.
On Windows, `runtime-notices/windows-java-launcher` records the launcher manifest adjustment
before the final inventory hashes are generated. Only the staged copy is modified; the build
host's installed JDK remains the source of the runtime.
Java dependency notices are extracted from the exact nested artifacts into `resources/notices/java`.
The generated `resources` directory is ignored by Git and rebuilt for each platform.

For development, prepare resources before `npm run dev` in `apps/desktop`. Rebuild the Web
console and server before refreshing packaged resources; the native shell deliberately uses the
actual server/JAR so its origin checks match production behavior.

## Acceptance

The [native desktop workflow](../.github/workflows/desktop.yml) builds packages on Ubuntu,
Windows and macOS. It runs native origin/readiness checks, the bundled Java lifetime/restart
gate, the M11 bundled-runtime data gate, and a smoke invocation from each real packaged installation. Linux additionally opens
the native WebView under Xvfb and obtains a browser capability, performs actual same-origin
project/session/run mutations, completes a stub run and reads terminal SSE replay. The desktop
binary's developer-only `--smoke-test` and
`--ui-smoke-test` modes use a disposable database and never call a model. The first mode does
not initialize a window and works in a headless build environment; the second requires a native
display and never substitutes a browser for the platform WebView. Ordinary launches
accept no URL or service-path arguments.

`scripts/m3-desktop-smoke.py` starts the real packaged server, creates a project/session/stub
run, closes its parent pipe, checks a normal exit, reopens the same database and verifies its
retained terminal state/events. The native `--smoke-test` also checks the package's own JVM,
server, compiled Vue entry page and stable origin across a full shutdown/restart. The existing Playwright acceptance exercises Vue controls,
SSE, approvals, themes and languages in a real browser; loading a native WebView alone is not
claimed as full platform UI interaction coverage.

Before packaging, `scripts/m11-smoke.py --resources ... --skip-evaluations` uses the staged
bundled Java, server and CLI to check product metadata, stopped-database ownership, consistent
backup receipts, isolated restore, retained history, an actual schema upgrade with a pre-upgrade
snapshot and unchanged data after future-schema refusal. It uses disposable data and makes no
real provider call. Adapter task evaluation runs separately in core CI.

Actual M11 platform/browser results belong in [M11 verification](verification/m11.md); historical
M3 package observations remain in its own record. The commands and workflow define acceptance
gates and do not establish that a pending run has passed.


M16 adds the bundled `COLLABORATION-GUIDE.md` and
`python3 scripts/m16-smoke.py --resources apps/desktop/src-tauri/resources` on every platform.
This verifies portable plan/assignment/replacement and actual Git integration with the bundled
Java/server/CLI. Native file-tool support remains separately reported; portable protocol checks
are not native-model execution. [M16 verification](verification/m16.md) binds the original
collaboration package results. The current M17 UI/icon source uses version 0.17.0 and requires its
own core/native gates, tracked as pending in [M17 verification](verification/m17.md). The revised
Mac icon and hidden title text also require real Dock/title-bar interaction review after installation.
