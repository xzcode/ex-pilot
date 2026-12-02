# Native harness (M4 foundation, M5 recovery, M6 extensions)

The `native-api` runtime runs the model/tool loop inside EX Pilot. It uses direct HTTP model
requests, typed tool calls and the existing durable control plane. It is disabled by default.
The user deferred account-dependent acceptance on 2026-12-01 and authorized moving on from
M3; this implementation does not mark the outstanding M2/M3 provider gates complete.

## Available profile

The initial transport implements a narrow **Chat Completions streaming** profile: one choice,
text and strict function tools, `max_completion_tokens`, `stream_options.include_usage` and
`store: false`. The endpoint and model are selected by the host operator. Discovery performs
local configuration/key-presence checks, shows the exact destination/model, and never sends a
model request. It does not prove account validity, quota or provider compatibility.

The parser requires a normal `stop` or `tool_calls` finish, consistent completion identity,
complete usage and `[DONE]`. It rejects unknown output types, truncated streams, missing usage,
invalid UTF-8, duplicate JSON keys, malformed arguments, duplicate call IDs and unsupported
tools. It never executes a partially received tool. There is no automatic retry, redirect,
endpoint/model fallback or provider-side tool. Responses API, legacy `function_call`, reasoning
content extensions and provider-managed checkpoint resume are outside this model transport profile.
M6 adds a separate opt-in local [MCP, Skills and instruction layer](extensions.md); it does not
expand the model transport or the third-party adapters.

The protocol follows the official [creation request](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create)
and [streaming event](https://developers.openai.com/api/reference/resources/chat/subresources/completions/streaming-events/)
references. Other endpoints must implement this exact subset; “compatible” alone is not a
passed live-provider acceptance result.

## Enable an operator-selected destination

Provide the API key through the named environment variable in the server process environment.
Never put its value in a command argument, project setting, database record or committed file.
EX Pilot reads it for each request and sends it only in the configured request's authorization
header. Normal endpoints require HTTPS; redirects, URI credentials, query strings and fragments
are refused. `store: false` is a request option, not a guarantee about a third-party provider's
retention policies.

```bash
# EX_NATIVE_API_KEY must already be supplied by the host's credential mechanism.
java -jar execvori-server/target/execvori-server-0.12.0-SNAPSHOT.jar \
  --execvori.native-api.enabled=true \
  --execvori.native-api.endpoint=https://api.openai.com/v1/chat/completions \
  --execvori.native-api.model=YOUR_SUPPORTED_MODEL \
  --execvori.native-api.api-key-environment=EX_NATIVE_API_KEY
```

The model name is intentionally not chosen automatically. Create a project, explicitly authorize
its canonical workspace, choose runtime `native-api`, then start a normal run through the Web
console or CLI. The configured destination receives the prompt, model conversation and selected
tool results. Directory/file contents are obtained only through the declared tools; there is no
automatic repository upload or instruction-file discovery in M4.

The file profile requires POSIX file identities, Unix link-count checks and
`SecureDirectoryStream`. The Java 21 Linux provider supplies these on supported local filesystems. The Java 21 macOS
provider lacks secure directory streams, while Windows lacks this POSIX profile; both report
unavailable. Discovery probes the actual local directory API, and execution rechecks the selected
workspace. A newer JDK is not assumed compatible without those actual capability checks. The Java 21
[secure-directory contract](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/file/SecureDirectoryStream.html)
explicitly depends on provider/operating-system support; the later OpenJDK
[macOS support change](https://github.com/openjdk/jdk/commit/9f6d5b46ce2cfcdb39f94b8ac8621ee21f4e8740)
does not imply that the project's Java 21 runtime has it. This does
not change the M3 three-platform desktop package results. Java builds on macOS/Windows still test
the HTTP transport and the explicit unsupported-profile behavior.

## Tools and review

| Tool | Exact arguments | Behavior |
| --- | --- | --- |
| `list_files` | `path` | Lists one existing directory; `.` means workspace root. No recursion; scans at most 256 entries and bounds output. |
| `read_file` | `path` | Reads one bounded regular UTF-8 file inside the granted workspace. |
| `write_file` | `path`, `content` | Reviews complete before/after content, then rechecks the exact file/parent identity, content and permissions before replacement. |
| `run_command` | `name` | Selects a fixed command configured by the operator. Omitted from the model's tool list when no commands are configured. |

All argument objects reject extra or duplicate fields. File tools reject absolute/traversing
paths, symlinks, hard links, protected metadata/credential paths, environment files, unsupported
encodings and binary files. Instruction files can be inspected as data but cannot be written by
this file profile. M6 optionally discovers scoped AGENTS.md and pinned Skills through a separate
read-only source loader; see [extensions](extensions.md). New files require an existing
parent directory. Replacements use a sibling temporary file and an atomic directory-relative move;
existing POSIX permission bits are preserved. The complete reviewed snapshots and SHA-256 values
are retained as a change artifact. These checks do not provide an OS sandbox against a hostile
concurrent process running as the same user.

Writes and commands each need a durable, single-use approval. Denial is returned to the model
as a typed error result. A changed reviewed file or executable invalidates that proposal.
Approving one operation grants no future operation. Tool replies preserve `content`, `error`,
`exitCode` and `truncated`, so a failed command cannot look successful merely because stdout
contains a success-looking string. Proposed batches are checked for schema, names, unique IDs
and budget before their first operation; a batch is not a filesystem transaction.

### Named host commands

Configure command names and fixed argv in operator-owned Spring configuration, for example:

```yaml
execvori:
  native-api:
    commands:
      verify:
        - /absolute/canonical/path/to/python3
        - -I
        - /absolute/path/to/trusted-verifier.py
```

The executable must be a canonical, regular executable. The model supplies only `verify`; it
cannot change the executable or append arguments. Each approval shows the exact argv, canonical
working directory, executable SHA-256 and deadline. The executable identity/hash is checked
again after approval. Scripts, dependencies and other inputs can still change, including through
previously approved workspace writes: review the code before approving its execution.

**A command runs with the host account's permissions.** It may read/write outside the workspace
or use the network. This facility is for trusted foreground commands; fixed argv and cwd do not
confine a program. The child receives only `PATH=/usr/bin:/bin`, `LANG=C.UTF-8` and
`LC_ALL=C.UTF-8`, rather than the server's environment. API-key environment variables are not
forwarded. This does not prevent a trusted-but-powerful program from reading other credentials
accessible to that host account. There is no implicit permission escalation.

## Budgets and streaming

| Setting under `execvori.native-api` | Default | Meaning |
| --- | ---: | --- |
| `request-timeout-seconds` | 30 | Header and body deadline for one HTTP request, including stalls. |
| `run-timeout-seconds` | 300 | Cumulative active execution time across checkpoint continuations, including approvals/tools; paused downtime is excluded. |
| `command-timeout-seconds` | 60 | One named command's wall time. |
| `max-turns` | 8 | Maximum model requests; a tool batch is refused when no follow-up turn remains. |
| `max-tool-calls` | 24 | Maximum calls across the checkpoint lineage; proposed batches must fit in full. |
| `max-reported-tokens` | 100000 | Cumulative provider-reported input plus completion usage; checked before executing a response's tools. |
| `max-completion-tokens` | 4096 | Per-request completion ceiling, further bounded by remaining reported-token budget. |
| `max-request-bytes` | 1048576 | Hard serialized request ceiling. |
| `max-context-bytes` | 262144 | Encoded full-request compaction threshold, including tool schemas; must not exceed `max-request-bytes`. |
| `max-response-bytes` | 2097152 | Total SSE bytes for one response. Individual events also have a 512 KiB ceiling. |
| `max-output-chars` | 65536 | Retained model text plus tool-result content across checkpoint continuations; exhaustion prevents further model/tool work. |
| `max-file-bytes` | 16384 | Existing and proposed UTF-8 file size, keeping complete before/after reviews bounded. |

Provider token counts become known after a response. The request's input-token cost can therefore
exceed the remaining reported-token allowance before it is observed. The reported-token budget
is **not an exact pre-request spending limit**. When usage exceeds it, that response's tools and
all subsequent model requests are refused; already incurred usage is still recorded. Missing
or invalid accounting fails the request. There is no invented local token count or price estimate.

`MODEL_USAGE` stores turn number, prompt/completion/total tokens and cumulative tokens in the
same atomic event stream as other runtime evidence. It survives SSE reconnect and restart.
Complete approval descriptions and change artifacts have separate limits; `max-output-chars`
is not a total database-size limit. Reaching any bound is explicit, never silent success or an
automatic continuation. Model text can appear before a later protocol error, but tools wait for
the entire response to be validated.

## Cancellation and recovery

The control plane commits cancellation before the runtime cleans up. HTTP cancellation stops
the owned local exchange/watchdog/client. It cannot acknowledge that remote provider generation
or billing stopped. Commands record their actual PID; the harness never records the server JVM
as a pretend provider process. Direct children and descendants observed while their ancestry is
known are stopped and checked before terminal completion. Open output pipes or other cleanup
uncertainty pause the run and retain its workspace guard.

Portable `ProcessHandle` tracking cannot guarantee capture of a hostile daemon that detaches
before observation. Such programs are outside the trusted foreground-command profile. The
runtime does not kill arbitrary PIDs or claim an OS-level containment guarantee.

An interrupted attempt is paused; pending approvals expire and its guard remains. It is never
automatically replayed, resumed, or granted new permission. Confirm the old command and tools
stopped, then use the existing CLI reconciliation. A retry is a fresh linked attempt. M5 adds
explicit continuation from a safe committed checkpoint, cumulative budgets, local context
compaction and a durable operation journal. An in-flight operation with an unknown outcome
blocks continuation even after guard reconciliation. See [context-recovery.md](context-recovery.md)
for pause/resume commands, exact semantics and the HTTP idempotency policy.

## Account-independent acceptance

```bash
./mvnw -B -ntp clean verify
python3 scripts/m4-smoke.py
python3 scripts/m5-smoke.py
cd apps/web
npm test
```

The packaged script owns a numeric-loopback model fixture, temporary database and synthetic files.
It explicitly sets `allow-loopback-http=true` and an empty key-variable name. This exception is
limited to `127.0.0.1` / `::1`; it does not disable HTTPS for external destinations. The script
performs actual writes, command verification, cancellation and forced restart while the model
responses and token counts remain deterministic simulations. Java 21 macOS/Windows exercise the explicit
unavailable-profile gate. See [M4 verification](verification/m4.md) for actual results.

No live-provider acceptance is claimed. Account-dependent testing can be added later with an
explicitly selected destination, synthetic input scope and authorized credentials. The previous
OpenCode `models.opencode.ai` approval rejection is unchanged; these local tests do not retry it.
