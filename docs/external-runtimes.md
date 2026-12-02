# Claude Code and OpenCode adapters

Status: **M3 implementation candidate**. These adapters execute a restricted set of file tools;
protocol fixtures and a CLI initialization handshake do not establish live model acceptance.
The current results, including account or model blockers, are recorded separately in
[the M3 verification record](verification/m3.md).

Both adapters are disabled by default. The executable, arguments, selected model and deadlines
are host-operator settings. A browser request or model prompt cannot select an executable or
change its launch configuration. A project needs a separate explicit canonical workspace grant,
and the control service holds an exclusive durable workspace guard across external runs.

## Supported protocols and prerequisites

| Runtime ID | Configuration key | Supported interface | Additional requirements |
| --- | --- | --- | --- |
| `claude-code` | `execvori.providers.claude` | Claude Code **2.1.332**, SDK NDJSON/control protocol | POSIX direct Git checkout with Unix link counts; linked worktrees unsupported; existing official CLI authentication; acknowledged fail-closed hooks and supported instruction/configuration discovery |
| `opencode` | `execvori.providers.opencode` | Official `@opencode/cli` **2.4.3**, ACP protocol 1 | Linux/macOS; explicit operator `OPENCODE_DB=:memory:`; no discoverable stored account or legacy auth; verified guard activation and supported project/configuration sources |

**Both external adapters are unavailable on Windows in this candidate.** Cross-platform desktop
packaging does not imply cross-platform live provider support; the desktop can still use the
offline runtime and control its supported local features.

Both audited releases are pinned because the adapters rely on hook order, policy semantics and
configuration discovery. Other releases, including the older `opencode-ai` 1.x interface, are
refused. Upgrade support requires reviewing those boundaries and repeating the
CLI and live gates. Claude must confirm `hook_on_failure_supported` and must not report
`hooks_applied: false`; an unsupported acknowledgement prevents the task from being submitted.

The CLI owns authentication. EX Pilot does not collect, copy, migrate or store provider credentials.
Claude uses its official `auth status` command. OpenCode deliberately does **not** launch
`auth list` as a preflight: that command connects to or starts a server that can run scheduled work.
A successful executable check is distinct from model availability and successful task execution.

## OpenCode account and scheduler boundary

OpenCode 2.4.3's private ACP server uses the same persistent database as the interactive client
unless the operator selects another database. Every server starts the automation scheduler.
Disabling the `automations` configuration does not stop the unconditional recovery of already
recorded automation messages. Its credential store is also in that database; a replacement
empty database could omit organization policies attached to a stored account.

Consequently, the adapter **refuses the shared-database mode**. It requires the operator to have
already selected `OPENCODE_DB=:memory:` in the EX Pilot server's environment. It never selects
this mode automatically for an existing installation and never clears or replaces the original
provider database. Cached OAuth and other persistent-account integrations are unsupported.

Before availability succeeds, and again before each launch, a read-only metadata check examines
the supported default/XDG data and configuration roots for provider databases and legacy auth
files. It verifies the expected credential table schema and queries only
`SELECT EXISTS(SELECT 1 FROM credential LIMIT 1)`. It never selects a credential value, account
identifier, conversation or cached policy. Any stored account, legacy `auth.json`, unknown schema,
linked/unreadable source, orphaned journal or concurrent database identity change causes refusal.
A committed credential still in a WAL is included in this check. A custom or historical account
store outside the supported discovery roots is not a supported configuration.

This permits an explicitly selected anonymous/free-model environment, or an environment-based
integration whose applicable policy is available to the normal CLI, without silently discarding
a persistent organization identity. Host global and mandatory configuration stays in place.
Do not relocate HOME, hide the existing provider data directories, remove an account or copy
credentials to make this gate pass. Account and configuration selection must remain stable for
the duration of an attempt; stop and restart execution after changing it.

## Configuration

The common settings are:

| Suffix under the provider key | Default | Meaning |
| --- | --- | --- |
| `enabled` | `false` | Permit the adapter to launch its configured executable |
| `executable` | provider command name | Host-installed CLI or absolute executable path |
| `arguments` | empty | Operator-supplied launch prefix; never populated from a run |
| `model` | empty | Provider default, or an explicitly selected model |
| `startup-timeout-seconds` | `30` | Bound startup, initialization and safety acknowledgement |
| `run-timeout-seconds` | `300` | Bound the task, including pending approval |
| `max-output-chars` | `65536` | Maximum retained text/tool output per attempt |

For example, on a host with its own authenticated Claude installation:

```bash
java -jar execvori-server/target/execvori-server-0.12.0-SNAPSHOT.jar \
  --execvori.providers.claude.enabled=true \
  --execvori.providers.claude.executable=/absolute/path/to/claude
```

An eligible anonymous OpenCode test environment must explicitly select its disposable database:

```bash
OPENCODE_DB=:memory: java -jar execvori-server/target/execvori-server-0.12.0-SNAPSHOT.jar \
  --execvori.providers.opencode.enabled=true \
  --execvori.providers.opencode.executable=/absolute/path/to/opencode \
  --execvori.providers.opencode.model=opencode/big-pickle
```

The model name above is an example, not an assurance of current access or free quota.
The application remains loopback-only. Discovery/status is available at
`GET /api/v1/runtimes/status`; execution authorization is a separate project operation.

## File tools and approvals

The adapters advertise streaming text, tool events, approvals, cancellation and authorized
workspace execution. They expose Read/read, Edit/edit, Write/write and single-file search.
There is no arbitrary shell, recursive Glob, directory Read/Grep, network tool, subagent,
MCP tool, persistent permission grant or provider checkpoint resume. Each attempt starts a fresh
provider session. OpenCode search is a **literal substring search**, optionally case-insensitive.

Each operation needs an explicit regular file inside the canonical Git root. Files are bounded
at 64 KiB; a proposed edit must fit in the complete approval description. The adapters refuse
symlinks, hard links, traversal, provider-specific home/machine path syntax, control characters,
Windows alternate streams and ambiguous trailing-dot/space aliases. Git/config metadata,
provider instruction/configuration directories and environment files are protected. Editing
`AGENTS.md`, `CLAUDE.md` or `CLAUDE.local.md` requires a different workflow.

Claude's boundary uses the JDK's `unix:nlink` check. A filesystem/platform that cannot provide
that evidence is unsupported for Claude scoped execution, including the current Windows JDK
path. OpenCode's mandatory Node guard uses native `fstat.nlink`, including on Windows; its Java
approval check also verifies link counts wherever that attribute is available. The audited
OpenCode 2.4.3 release does not apply the necessary case-insensitive inherited path permission
matching on Windows, so this release's Windows execution is explicitly unavailable despite the
guard's native link-count support. The desktop client and offline runtime remain separate features.

Changes are shown as complete before/after file content. The adapter snapshots the original,
requests a one-time decision and revalidates the path and unchanged original before permitting
the write. A denied, stale, incomplete, oversized, unsupported or out-of-scope proposal does not
receive approval. Existing configured or managed denials take precedence; the guard never
changes a deny into an allow. Read/search operations also retain their native permission rules.
A provider policy that requires an unsupported type of interactive decision is refused.

### Claude Code

Claude is launched in `default` permission mode with a four-tool list and a programmatic
PreToolUse hook whose failure mode is `block`. Every allowed tool is forced through the normal
permission flow; `can_use_tool` rechecks its path and obtains complete change approval when needed.
The adapter verifies the effective session directory, permission mode, tool list and MCP state.
It never uses `bypassPermissions`, `acceptEdits`, `--dangerously-skip-permissions` or broad saved
approval rules.

Before excluding optional settings sources, a metadata-only preflight refuses existing
user/project/local settings, CLAUDE/AGENTS instructions or rules at the relevant user, workspace
and ancestor locations. It does not silently discard a local permission deny. The same check
is repeated for a target file's directory chain before tool permission responses, so nested
instructions cannot be silently omitted. Linked/indirect Git workspaces are unsupported here:
Claude can inherit the main checkout's local settings, which this profile cannot prove by a
metadata-only check. OpenCode's supported worktree flow is separate.

With those unsupported sources ruled out, the CLI receives an empty optional settings-source list;
skills, slash commands and MCP connectors are excluded. Auto memory is disabled
with the documented setting and environment switch. Managed endpoint and organization policy
continues to load according to the CLI's precedence; the adapter does not relocate the CLI home
or disable managed policy. The prompt is sent as exact client-composed text.

### OpenCode

Each run installs a small dependency-free guard plugin in an owned private temporary directory.
ACP initializes a private server; the adapter requires an exact nonce/root/version acknowledgement
before submitting the task and writes a separate authorization ticket for that one session.

The guard replaces the builtin file tools with bounded file executors. These call the official
`permission.assert` path and supply exact unified patch metadata for ACP review. They do not call
builtin automatic instruction discovery or formatters. Read permission is checked before reading
file content. Search also checks the inherited `grep` permission against the search expression,
as required by the native protocol. After approval, writes repeat the canonical, inode, link-count
and content checks. The guard uses no package installation or tool shell at execution time.

Startup refuses unsupported project `opencode.json/jsonc`, `.opencode` and `.agents` discovery
sources instead of suppressing their policies. Root/ancestor/global instruction candidates are
checked without reading their contents. Before each model request, context/compaction/generate/
title hooks verify active plugin inventory, the authorized session, unchanged builtin agent
context/request definitions and automatic instruction provenance. A rendered instruction section
must exactly match reconstruction from bounded canonical workspace files; remote/out-of-scope,
ambiguous, changed or unrecognized instruction sources are refused. Custom external plugins and
custom agent context/request configuration are unsupported.

Higher-authority provider policies remain loaded. If they prevent the guard, require unsupported
context or expose an incompatible extension, execution fails. Removing/reloading the guard deletes
its proof and terminates the owned private provider, rather than continuing with builtin tools.

## Lifecycle and limits

All provider communication uses direct argv and bounded NDJSON framing. Correlation IDs,
provider/session identities, tool completion and terminal result shapes are validated. Unknown
protocol outcomes, mismatched sessions, process death and timeouts cannot become success.
Retained output and artifacts have explicit size bounds.

An independent watchdog observes cancellation and deadlines even while a large stdin write is
blocked by a provider that stopped reading. Cleanup observes only the process tree launched by
that attempt, asks it to stop, escalates within a deadline and confirms the observed processes
have stopped. A terminal canceled result requires that confirmation. Unconfirmed cleanup raises
a cleanup error, so durable control pauses the run and retains the workspace guard for explicit
reconciliation. No global process-name or arbitrary PID kill is used.

These are **tool and protocol boundaries, not an operating-system sandbox**. The installed CLI,
its implementation, host-managed policy code and model transport remain trusted. Provider startup
may inspect host configuration internally; the context checks prevent unsupported automatic
content from reaching a model and must not be described as proof of zero internal provider reads.
The adapter does not isolate concurrent changes made outside EX Pilot by another host process.
Unsupported configurations fail closed and require a supported host/configuration rather than a
permission bypass.

## Verification

```bash
./mvnw -B -ntp -pl execvori-runtime-external -am test
npm ci --prefix execvori-runtime-external --ignore-scripts --no-audit --no-fund
npm test --prefix execvori-runtime-external
```

Java subprocess fixtures cover scoped approvals, rejection, protocol failures, cancellation,
blocked-pipe cleanup, immutable terminal event ordering and workspace boundaries. Additional tests
exercise automatic configuration/instruction preflight and read-only account-state verification.
The Node tests exercise the actual guard and use the same pinned `diff` version as audited ACP
for forward/reverse reconstruction, including empty files, CRLF and missing final newlines.
The test-only npm dependency is not loaded by the production plugin.

The opt-in live gate uses a disposable Git repository and an unchanged independent verifier:

```bash
python3 scripts/m3-provider-smoke.py --provider claude-code \
  --executable /absolute/path/to/claude --run-real-provider

OPENCODE_DB=:memory: python3 scripts/m3-provider-smoke.py --provider opencode \
  --executable /absolute/path/to/opencode --model opencode/big-pickle --run-real-provider
```

The script approves only a complete proposal for the exact seed file `src/intervals.py`, with
unambiguous before/after framing, an unchanged original and a narrow Python AST review. It checks
the resulting diff and external verifier, then actual cancellation and injected provider process
failure. Each terminal phase verifies release of the durable workspace guard and termination of
all provider/descendant PIDs the gate observed. Raw evidence remains under ignored `target/`.
`--coding-only` is diagnostic and does not pass the full live gate. An unauthenticated CLI handshake
or a locally simulated protocol is reported separately from actual model coding.

## Primary protocol references

- [Claude SDK permissions](https://code.claude.com/docs/en/agent-sdk/permissions)
- [Claude SDK settings sources and automatic memory](https://code.claude.com/docs/en/agent-sdk/claude-code-features)
- [Official Claude Agent SDK Python transport/control implementation](https://github.com/anthropics/claude-agent-sdk-python)
- [Official OpenCode 2.4.3 release source](https://github.com/anomalyco/opencode/tree/v2.4.3), commit `4e517ca4987fd57daffef1b47dd16c31c165b114`; boundary-relevant differences from initially researched dev snapshot `259e7cb` were reviewed before live execution
- [OpenCode configuration](https://opencode.ai/docs/config/)
- [OpenCode permissions](https://opencode.ai/docs/permissions/)

The OpenCode source areas used for the boundary are `packages/cli/src/acp`,
`packages/cli/src/server-process.ts`, `packages/server/src/process.ts`,
`packages/core/src/automation.ts`, `packages/core/src/credential.ts`,
`packages/core/src/config`, `packages/core/src/permission.ts`,
`packages/core/src/session/model-request.ts` and `packages/plugin/src/promise`.
