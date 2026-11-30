# M3 native desktop verification

This record describes actual local results from the desktop implementation checkpoint on
2026-11-30 UTC. It does not replace the final integrated commit's CI results or the provider gates.

## Implemented and observed locally

Environment: Debian 13 x86-64, Temurin JDK `21.0.13.1+2`, Rust/Cargo `1.100.1`, Node
`24.22.3`, Tauri CLI/Rust `2.13.0`, Tauri build `2.8.0`. Native GTK/WebKit development
dependencies were unpacked into a scratch sysroot; no host security restriction was disabled.
The full official Temurin archive was verified against the checksum returned by Adoptium.

| Gate | Observed result |
| --- | --- |
| Rust native boundary tests | **3 passed**: owned-PID readiness, exact-origin navigation, stable port state/concurrent overwrite rejection |
| Java parent-pipe unit checks | Two tests added; the integrated Maven gate owns their final result |
| `prepare-desktop.py` | **Passed**; staged a real jlink runtime, Web-enabled server, licenses, brand provenance and file hashes |
| `m3-desktop-smoke.py --resources apps/desktop/src-tauri/resources` | **3 groups passed** with the bundled JVM: real API stub execution, EOF shutdown/SQLite release, durable-history restart |
| `npm run build -- --bundles deb` | **Passed**; produced a real optimized native Debian package |
| Extracted `.deb` executable, `--smoke-test` | **Passed**; actual installed resource resolution, bundled JVM/server, compiled Vue entry page, normal shutdown, same-origin restart |
| Native WebView `--ui-smoke-test` | **Blocked locally before UI startup**: Xvfb cannot establish its listening Unix sockets under this execution host's access boundary |
| Windows/macOS packages and native Linux UI CI | Workflow implemented; not claimed passed by this local record |

The local native package checkpoint is `Execvori EX_0.3.0_amd64.deb`, 80,724,310 bytes,
SHA-256 `94c07dcb81c61beda31b54ebfc425fec19e262560e3011fd1f87aac6479aeaac`.
It is an unsigned development candidate. Rebuild staged resources from the final integrated
server JAR before publishing a final candidate; this checksum identifies the tested checkpoint.
Generated packages, runtime resources and logs are ignored by Git.

The extracted package returned:

```json
{"desktopBundle":"passed","loopback":true,"bundledJava":true,"gracefulStop":true,"stableOriginOnRestart":true}
```

The native package was tested from its extracted installation directory, not by attaching to an
existing server or relying on a system JVM. No provider/model call took place. The smoke uses
only disposable data and the offline stub. Its successful second startup proves the first child
released the database and that the native launcher retained the same browser origin.

## Remaining native UI proof

The headless package smoke deliberately does not initialize GTK or a WebView. It therefore
cannot stand in for the native UI gate. Xvfb locally reported `Cannot establish any listening
sockets`; GTK then could not initialize. The host's socket policy was preserved.

The [desktop CI workflow](../../.github/workflows/desktop.yml) runs on ordinary GitHub-hosted
Ubuntu, Windows and macOS. Linux `--ui-smoke-test` opens the actual Tauri WebView and executes
trusted smoke code only in its owned loopback page: obtain the browser capability, perform
same-origin project/session/run mutations, complete a stub run and read its terminal SSE stream.
The test returns failure for a missing Fetch Metadata capability, rejected token/write, incomplete
run, replay failure, startup failure, early exit or timeout. It grants no production native IPC.
The separate Playwright suite exercises the shared Vue controls and preferences in a browser.

Record final workflow run IDs and conclusions after observing them; creating a workflow file
does not count as passing native UI or another platform's packaging acceptance.

## Hosted Linux native UI accepted

The desktop/worktree checkpoint at commit `24fbcf9162f3b3df617a874a4cee786b507c2bbc`
was tested by [Native desktop packages run 46462036781](https://github.com/xzcode/execvori-ex/actions/runs/46462036781).
The [Ubuntu 24.04 job 142000575177](https://github.com/xzcode/execvori-ex/actions/runs/46462036781/job/142000575177)
completed **successfully**. Its logs were inspected, including all three Rust boundary tests,
bundled-Java lifecycle checks, optimized `.deb` packaging, extracted native executable startup
and stable-origin restart. The actual Tauri WebView under Xvfb returned:

```json
{"nativeWebview":"passed","checks":["browser-token","same-origin-mutations","stub-run","terminal-sse"]}
```

This closes the previously blocked Linux native UI proof for that source checkpoint. It does
not mean Windows/macOS or a later integrated source commit were tested by that job.

In the same run, Windows job `142000574403` failed while Python decoded Cargo's UTF-8 JSON
metadata with Windows cp1252. The preparation script now requests UTF-8 explicitly; a focused
local reproduction with non-ASCII metadata passes, and a new Windows CI run is still required.
The macOS job was still queued when this observation was recorded.

## Follow-up platform results

At commit `d32db6a8f440cc0e9a6571546d12a76776ce6433`,
[run 46464451006](https://github.com/xzcode/execvori-ex/actions/runs/46464451006) produced these observed results:

| Platform job | Result |
| --- | --- |
| Ubuntu 24.04, `142009362876` | **Success**, including extracted `.deb` and native WebView acceptance |
| macOS ARM64, `142009363306` | **Success**, including native Rust tests, bundled JVM lifecycle, `.app` build, actual `.app` executable smoke and permission-preserving tar archive |
| Windows x64, `142009363556` | UTF-8 preparation fix verified; Rust tests, bundled JVM lifecycle and NSIS package build passed. The final installed-native check exited 1 without a distinguishable installer/native diagnostic. **Windows acceptance remains open.** |

The macOS `.app` executable reported `desktopBundle: passed` with loopback, bundled Java,
normal shutdown and stable-origin restart. This verifies the package/launcher on macOS; the
native WebView interaction gate in this workflow runs on Linux only.

The Windows installer payload was downloaded and inspected: it contains the native executable,
`resources/runtime/bin/java.exe` and the server JAR at their expected paths. This static check
does not explain or override the failed installed-native gate. The workflow now captures separate
installer/native stdout, stderr and exit codes and checks installed file presence, so the next
run can identify the failure precisely. No runtime safety policy was relaxed in response.

## Windows JVM startup cause and compatibility fix

At commit `034f5fad8885cf3acb2ef7ba1b5be4088dcc8315`,
[run 46473096843](https://github.com/xzcode/execvori-ex/actions/runs/46473096843) again passed
Linux native WebView acceptance (job `142039921667`) and macOS package/launcher acceptance
(job `142039921472`). Windows job `142039920717` installed the NSIS package successfully,
but the native launcher failed before the bundled server announced readiness.

The failure-only diagnostic ran the same installed Java executable and JAR with a fresh empty
database, retained stdin and captured bounded output. Ordinary `D:\...` paths returned
readiness and exited normally after stdin closed. Tauri's resource resolver supplied
`\\?\D:\...` verbatim paths; using those paths reproduced an immediate HotSpot fatal error:

```text
Internal Error (classLoader.cpp:372)
guarantee(name != nullptr) failed: jimage file name is null
```

This is observed JVM startup evidence, not an inference from package contents or a port-retry
workaround. The launcher now uses pinned `dunce 1.0.5` to simplify each complete Java, JAR,
working-directory and database path only when its meaning can be preserved. Windows paths
that still require a verbatim/device prefix are rejected explicitly before launching Java.
The database argument remains an `OsString`; no lossy display/string conversion is used.

Two Windows regression groups cover spaces/Unicode and rejection of unsafe special or long
paths. The next installed-native gate uses an installation directory containing spaces and
Chinese characters and still requires normal startup, HTTP access, shutdown and same-origin
restart. This source fix is not claimed accepted on Windows until that real gate passes.

## Windows Unicode launch diagnosis

At commit `31f84b53d7a80e892a84b3bdacc830a223feb384`,
[run 46476231170](https://github.com/xzcode/execvori-ex/actions/runs/46476231170) passed Linux and
macOS native acceptance. Windows job `142051036307` passed all **5 Rust tests** and installed
the NSIS candidate into a directory containing spaces and Chinese characters. Native startup
then exposed a separate Java 21 launcher conversion issue: even an ordinary path became
`execvori installed ??` in the JVM's `Unable to access jarfile` error.

A short, isolated [Windows investigation job 142062032253](https://github.com/xzcode/execvori-ex/actions/runs/46479322896/job/142062032253)
at commit `9795fb1c7e9dbe90f1410babca0e3cf06cc01d22` copied that exact owned package's runtime
and server into disposable Unicode directories and observed:

| Variant | Observed result |
| --- | --- |
| Original launcher, absolute Unicode JAR path | No readiness, exit 1; path characters became `?` |
| Original launcher, relative ASCII JAR name | No readiness, exit 2; launcher could not locate `java.dll` in its Unicode runtime path |
| Only the copied `java.exe` manifest changed to `activeCodePage=UTF-8` | **Readiness, normal exit 0, and the exact Unicode database file all verified; stderr empty** |

The third variant also retained the original manifest settings after extraction and re-reading
the actual modified executable resource. Its source Java executable SHA-256 was
`780196e053dbbcedd94682aa755d6af037a8fe844ae7e687f4ec10c109cbbcd0`; the experimental modified
copy was `869d1e3fd5e1c2440035b24041578eef2df705419b027eb1590219d57a00500d`.
The experiment changed no production resources or system locale and made no model call.

Preparation now applies this verified manifest operation only to the staged Windows launcher,
records original/result executable and manifest hashes plus a signature notice, and includes
that provenance in the final package inventory. Changing resources invalidates any existing
signature; no claim is made that the modified runtime retains a valid vendor signature.
The original execution level and all other manifest settings are checked before and after
the operation. The temporary workflow dependency on a historical artifact has been removed.

The production installed-native gate must still pass with both installation and disposable
database directories containing spaces and Unicode. A successful diagnostic variant alone is
not recorded as final native acceptance.

## Integrated Windows startup accepted; package metadata follow-up

At commit `f88adb9bce5cde03c8e297766c7c9e31e1f36b4e`,
[run 46480631255](https://github.com/xzcode/execvori-ex/actions/runs/46480631255) observed:

| Platform | Actual result |
| --- | --- |
| Windows, job `142066872589` | **Success**: 5 Rust tests, bundled JVM lifecycle, NSIS installation exit 0, real installed native smoke exit 0, both HTTP checks, graceful shutdown, same-origin restart and disposable data cleanup |
| Linux, job `142066872636` | **Success**, including the actual Tauri WebView's browser token, same-origin mutations, stub execution and terminal SSE |
| macOS, job `142066872140` | Still queued when this checkpoint was recorded; no final-head result inferred from earlier macOS success |

The Windows installed resource path contained spaces and Chinese characters; its native smoke
also used a Unicode disposable data directory. Artifact `15408221783` was downloaded and its
ZIP SHA-256 matched `199028b3d42c0a9f76341ea4bd6c249262727c6cd34fe2d65a6246fd2a3e783f`.
All **911** inventoried resource sizes and hashes matched the extracted NSIS payload, and the
bundled Java executable matched its modification provenance exactly.

That independent package inspection identified a remaining metadata defect: `mt.exe` removed
the original certificate bytes while leaving the PE certificate directory pointing to file
offset 39,936 with size 10,360, beyond the modified executable's 39,936-byte end. Windows ran
the package successfully, but the stale certificate range must not remain in the final candidate.

Preparation now records the unmodified source hash, removes any embedded source signature
with the SDK's `signtool remove /s`, checks that the certificate directory is empty, embeds
the verified UTF-8 manifest and checks the final certificate directory again. The unsigned
intermediate hash and certificate ranges are included in provenance. The source JDK remains
unchanged. The following candidate still requires the same installed-native gate and a fresh
package-structure audit; this source correction alone does not close that follow-up.
