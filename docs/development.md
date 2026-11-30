# Development guide

## Prerequisites and build

Use JDK 21, including `javac`. A Java runtime alone can run the packaged applications but cannot compile the project. Set `JAVA_HOME` to the JDK installation when multiple Java versions are installed.

The checked-in Maven Wrapper selects Maven 3.9.11. Its distribution URL and SHA-256 checksum are in `.mvn/wrapper/maven-wrapper.properties`. The first build downloads Maven, plugins and dependencies; later builds reuse the local Maven cache. Do not add credentials to wrapper properties or repository URLs.

```bash
java -version
javac -version
./mvnw --version
./mvnw -B -ntp clean verify
```

On Windows use `mvnw.cmd`. Import the root `pom.xml` into your IDE and select JDK 21. Do not import the modules as unrelated projects.

The reactor builds the domain, runtime SPI, stub, control, server and CLI modules. The resulting entry points are:

| Artifact | Entry point |
| --- | --- |
| `execvori-server/target/execvori-server-0.1.0-SNAPSHOT.jar` | Local WebFlux server |
| `execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar` | CLI with the local demo runtime |

Build from the repository root so all modules and shared packaging resources are available. Module-scoped development builds can use `-pl <module> -am`; a full reactor verification remains the acceptance command.

## CLI

CLI standard output and standard error use UTF-8 on every supported platform, including
when a Windows system console uses another code page. Read redirected or piped output as UTF-8.

The CLI runs the shared control facade directly. It does not require the HTTP server and is not an HTTP remote-control client.

```bash
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar --version
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar runtimes
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar doctor
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar demo --prompt "Validate the runtime contract"
```

| Command | Behavior |
| --- | --- |
| No arguments, `help`, `--help`, `-h` | Print usage |
| `version`, `--version`, `-V` | Print application version and M0 label |
| `runtimes` | List the stub descriptor and its declared capabilities |
| `doctor` | Print Java version, storage mode and available runtime information |
| `demo` | Execute a demo with a default prompt |
| `demo --prompt "text"` | Validate a supplied non-blank prompt and execute the same deterministic demo |

Output is human-readable text. Exit code `0` means the command completed successfully, `2` indicates invalid usage or input, and `1` indicates an execution failure or cancellation. `doctor` does not test external provider access or certify the machine's security.

The stub does not send or echo the prompt to a model. Its fixed response states that no model or tools were invoked. The result's success state refers only to that demo.

## HTTP server

```bash
java -jar execvori-server/target/execvori-server-0.1.0-SNAPSHOT.jar
```

The default address is `http://127.0.0.1:7820`. Stop the process with Ctrl+C. A different local port can be selected with `--server.port=7830`. A loopback address such as `::1` is supported when available; non-loopback addresses are rejected. A separate `management.server.port` is unsupported and rejected, including when set to the same port.

| Method and path | Response |
| --- | --- |
| `GET /actuator/health` | Basic application health; it does not check a model or database |
| `GET /api/v1/system` | Name, version, milestone, storage mode and external-runtime availability |
| `GET /api/v1/runtimes` | Array of runtime descriptors with capabilities |
| `POST /api/v1/demo/run` | Completed in-memory demo result with run and typed event list |

The system information reports `milestone: "M0"`, `storageMode: "IN_MEMORY"` and `externalRuntimesAvailable: false`.

Request example for a POSIX shell:

```bash
curl -H 'Content-Type: application/json' \
  -d '{"prompt":"Validate the runtime contract"}' \
  http://127.0.0.1:7820/api/v1/demo/run
```

PowerShell equivalent:

```powershell
Invoke-RestMethod -Method Post `
  -Uri http://127.0.0.1:7820/api/v1/demo/run `
  -ContentType application/json `
  -Body '{"prompt":"Validate the runtime contract"}'
```

The result contains `runtimeId`, `run` and `events`. The run has identifiers, state and timestamps. Events carry per-run sequence numbers, UUIDs, timestamps, a schema version, source, type and typed payload. Normally there are three events: `STATE_CHANGED`, `TEXT_DELTA` and `RUN_FINISHED`. Values such as UUIDs and timestamps differ on each invocation.

This endpoint returns a complete JSON result. SSE delivery, asynchronous run lookup, HTTP cancellation, approvals, persisted history and restart recovery are future milestones.

### Input and access errors

The HTTP demo requires a JSON object with a non-blank string `prompt`. Numbers and booleans are not coerced to strings. Prompts are limited to 16,384 UTF-16 code units; the default JSON body buffer is 64 KiB. These are request/resource limits, not restrictions on total projects or tasks.

| Status | Typical cause |
| --- | --- |
| `400` | Missing/blank/non-string/too-long prompt, or malformed JSON |
| `403` | An unsafe request includes an `Origin` header |
| `404` | Unknown endpoint |
| `413` | Request body exceeds the configured buffer limit |
| `415` | Demo request is not `application/json` |

Handled input errors use a `code` and `message` envelope. Do not assume every framework error, such as an unknown route, has the same envelope. Error responses do not include request contents or stack traces.

M0 does not allow browser-based state-changing requests and does not configure CORS access. It is intended for local command-line clients until an authenticated client design is implemented. The [threat model](security/threat-model.md) explains why loopback access is not authentication.

## Verification

After a successful build, run the packaged-application smoke script:

```bash
python3 scripts/smoke.py
```

Windows can use `python scripts/smoke.py` or `py -3 scripts/smoke.py`. The script manages the temporary server it starts; it does not require model credentials or an external database. Read its current source for the exact checks.

The CI workflow builds and smokes the same entry points on its configured operating-system matrix. A workflow file describes intended checks; only completed run results prove they passed. Recorded local and CI results belong in [the M0 verification record](verification/m0.md).

## Troubleshooting

| Symptom | Action |
| --- | --- |
| `javac` missing or compiler unavailable | Install a JDK and select it with `JAVA_HOME`; a JRE is insufficient |
| Dependency download fails | Check access to Maven Central and your Maven proxy/mirror configuration; do not commit private settings |
| `Address already in use` | Stop the conflicting application or select a different local port |
| Server refuses `0.0.0.0` | Use loopback; remote access is intentionally outside M0 |
| Server refuses management port | Remove `management.server.port`; health uses the main local listener |
| Demo reports success but no files changed | Expected: the stub does not execute an AI coding task or workspace tools |
| A run disappears after the command ends | Expected: M0 returns a result without storing a session or run history |

See [the handoff](handoff.md) for the next implementation slice and [runtime contracts](runtime-contract.md) before adding an adapter.
