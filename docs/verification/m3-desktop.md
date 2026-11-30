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
