# MCP, Skills and repository instructions (M6)

M6 extends `native-api` with explicitly configured local MCP tools, pinned Skill sources and
scoped `AGENTS.md` guidance. These features are disabled by default and do not change the
Codex/Claude/OpenCode adapters. The native runtime profile is `0.7.0`; application/package versions
are `0.17.0-SNAPSHOT` / `0.17.0`. Acceptance results and remaining gates belong in
[M6 verification](verification/m6.md), not in protocol compatibility claims.

The existing workspace grant, per-operation approvals, cumulative budgets, durable operation
journal and retained workspace guard still apply. Linux with the supported Java 21 POSIX secure
directory profile executes these native features. Java 21 macOS/Windows explicitly report the
native file/source profile unavailable; desktop packaging is a separate capability.

## Authority and source precedence

| Priority | Source | Scope |
| --- | --- | --- |
| 1 | Runtime and operator policy | Fixed execution permissions, configured destinations, tool allowlists and budgets |
| 2 | Original user task | The explicitly requested work |
| 3 | Applicable repository `AGENTS.md` | Root guidance, then increasingly specific directories; the deepest applicable scope wins conflicts |
| 4 | Explicitly loaded, pinned Skill guidance | The selected Skill's instructions for the current task |
| 5 | Tool output, ordinary files and compacted observations | Untrusted execution data |

The [AGENTS.md convention](https://agents.md/) supports nested project guidance. EX preserves each
source's path and scope, rather than making every nested file global. No ancestor directory,
home-directory or other runtime's instruction source is implicitly imported. The model receives
repository/Skill bodies in identified subordinate data messages; only EX's fixed policy is a system
message. This expresses model instruction precedence. Actual permission enforcement remains in
the host-side tool validation, approvals and execution policy.

Repository text, Skill frontmatter, MCP descriptions and tool results cannot grant authority,
activate another server, supply operator configuration or change the user's task. Native file
tools continue to refuse writes to `AGENTS.md` and access to protected `.execvori` metadata.
Approved host commands and MCP programs retain their host permissions, so their effects are not
confined by the native file-tool checks.

## Configure local sources and MCP

All extension configuration is operator-owned Spring configuration under `execvori.native-api`.
Run payloads and repository files cannot enable it. This example permits **metadata preview**
without a model account: the native model remains disabled. Replace the absolute executable and
script paths before approving any MCP startup. The referenced Python program is the repository's
synthetic acceptance fixture, not a general-purpose MCP service.

First create `.execvori/skills/review/SKILL.md` inside the authorized workspace with these exact
UTF-8/LF bytes, including the final newline:

```markdown
---
name: review
description: Review local changes using existing verification evidence
metadata:
  version: "1.0.0"
---
Read the applicable repository guidance. Report only checks whose output was observed.
```

Its SHA-256 is `9137fc63c5e202437a0b6a3af14057e4cc6ef9025ee3168007889c969c306d6f`.
Save this operator configuration outside the project, for example `/absolute/operator/ex-m6.yml`:

```yaml
execvori:
  native-api:
    enabled: false
    context:
      repository-instructions: true
      skills:
        review:
          version: "1.0.0"
          sha256: 9137fc63c5e202437a0b6a3af14057e4cc6ef9025ee3168007889c969c306d6f
      max-instruction-files: 32
      max-source-bytes: 16384
      max-total-bytes: 65536
      max-directories: 1024
      max-entries: 32768
    mcp:
      request-timeout-seconds: 30
      max-message-bytes: 262144
      max-tools: 64
      max-pages: 8
      max-output-chars: 65536
      servers:
        fixture:
          argv:
            - /absolute/canonical/path/to/python3
            - -I
            - /absolute/path/to/execvori-ex/scripts/fixtures/mcp_stdio.py
          allowed-tools: [record, hold, change]
          environment: []
```

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar \
  --spring.config.additional-location=file:/absolute/operator/ex-m6.yml
```

Register and authorize the existing workspace, then inspect the configured sources:

```bash
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar projects create \
  --name "Local extension fixture" --workspace /absolute/path/to/workspace
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar projects authorize PROJECT_ID \
  --workspace /absolute/path/to/workspace
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar projects context PROJECT_ID \
  --runtime native-api
```

Replace `PROJECT_ID` with the returned ID. `projects context` defaults to `native-api` and calls
`GET /api/v1/projects/{id}/runtime-context?runtimeId=native-api`. A current workspace grant is
required before any source content is read. The response includes source paths/scopes/hashes,
Skill versions/descriptions, configured MCP allowlists/environment names and an execution-profile
snapshot hash. It omits source bodies, environment values and executable argv. It never starts an
MCP program, checks account credentials or contacts a model; configured tools are not yet a
successfully discovered catalog. Unsupported runtimes return an explicit unsupported view.

The Web console's **Inspect context** action presents the same metadata. Changing project/runtime
or revoking the workspace grant clears the displayed preview. Normal provider discovery remains
local-only. Actual native model execution separately requires the existing enabled endpoint/model
configuration described in [native-harness.md](native-harness.md). For an entirely account-free
execution example, use `python3 scripts/m6-smoke.py`; it owns its local model and MCP fixtures.

## Repository instruction loading

With `context.repository-instructions=true`, EX discovers exact-case `AGENTS.md` files beneath
the canonical authorized workspace. It reads regular UTF-8 files through secure relative directory
access, verifies identities and single-link counts, and refuses oversized, invalid, linked or
changing selected sources. Case variants such as `agents.md` are rejected rather than interpreted
inconsistently. Directory symlinks are not followed.

The scan excludes protected metadata, dependencies and build output:

```text
.git .claude .opencode .agents .execvori .ssh .aws .azure .gnupg .config
.gradle .idea node_modules target dist build .venv venv __pycache__
```

Names beginning `.env` or `.execvori-`, and directories the native portable-path policy cannot
address, are also excluded. When repository instructions are enabled, native path tools refuse
targets inside the listed excluded scopes; they do not silently apply an incomplete instruction
set there. Commands and MCP tools have their separately approved host-program boundary.

| Source setting | Default | Accepted bounds |
| --- | ---: | --- |
| `max-instruction-files` | 32 | 1–128 |
| `max-source-bytes` | 16384 | 1–65536 per AGENTS.md or selected SKILL.md |
| `max-total-bytes` | 65536 | At least `max-source-bytes`, at most 1048576 |
| `max-directories` | 1024 | 1–16384 |
| `max-entries` | 32768 | 1–131072 |

Directory depth is capped at 64, and at most 16 Skills may be selected. Exceeding a bound fails the
snapshot; EX does not silently omit an instruction file. Use a narrower workspace or deliberately
adjust supported limits for a large repository. Source reads are bounded snapshots, not an OS
filesystem transaction. EX revalidates them at execution boundaries; same-user concurrent host
programs are not sandboxed.

## Pinned Skills and explicit activation

The [Agent Skills format](https://agentskills.io/specification) uses a `SKILL.md` with frontmatter,
a description and a Markdown body. EX implements a deliberately limited local profile:

- The selected configuration key must match `name` and its directory. Names are 1–64 lowercase
  ASCII letters/digits separated by single hyphens, without leading/trailing hyphens.
- The only source is `.execvori/skills/<name>/SKILL.md`. EX requires `metadata.version` and an exact
  operator-configured version/SHA-256 pair. Pinning is an EX requirement, not a claim that the
  upstream format requires versions.
- Frontmatter accepts flat string `name`, `description`, optional `license` and `compatibility`,
  plus a two-space-indented string-to-string `metadata` mapping. Quote numeric, boolean or
  null-looking values. Duplicate fields, unknown top-level fields, YAML aliases, block scalars,
  multiline YAML and `allowed-tools` are rejected. A top-level `version` field is unsupported.
- Only metadata enters the initial model context. The model must explicitly call `load_skill`
  with the selected name to receive its complete pinned SKILL.md. Unselected names are refused.
- A successful load records the active Skill in the checkpoint. Its exact body remains in later
  model requests even if the original load exchange is compacted. It is still subordinate
  guidance, and uses the same encoded request-byte budget.
- Scripts, references and assets are neither auto-imported nor executed. Referencing a command
  in Skill prose grants no ability to run it. Skills cannot add MCP tools or approvals.

After intentionally editing a Skill, review it and calculate a new pin from the actual bytes:

```bash
python3 -c "import hashlib; from pathlib import Path; print(hashlib.sha256(Path('.execvori/skills/review/SKILL.md').read_bytes()).hexdigest())"
```

Update its declared version and operator pin together. Such a change invalidates old continuation
bindings; start a newly reviewed run. Do not alter a pin solely to bypass an unexpected mismatch.

## MCP protocol and discovery

EX pins the **2025-11-25 local stdio tools subset**. The official
[transport](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports),
[lifecycle](https://modelcontextprotocol.io/specification/2025-11-25/basic/lifecycle) and
[tools](https://modelcontextprotocol.io/specification/2025-11-25/server/tools) specifications define
the newline-delimited UTF-8 JSON-RPC exchange, initialization, tool discovery and invocation.
EX requires the exact supported protocol revision and tools capability, sends
`notifications/initialized`, then fetches bounded `tools/list` pages.

Only explicitly allowlisted original tool names enter the model's catalog. All allowlisted names
must be found. Duplicate names, repeating pagination cursors and over-budget discovery fail.
Names are mapped to stable server-specific model names with collision checks. The frozen manifest
binds server identity/version, executable digest and canonical tool descriptors/schemas. Its digest
and tool-identity metadata are recorded as `native-mcp-catalog.json`; full descriptions and schemas
are not copied into that artifact. Source metadata is recorded as `native-source-manifest.json`.
Server-supplied initialization instructions are not adopted as execution policy.

Discovery is dynamic at each approved startup; a running attempt uses a frozen catalog. A
`notifications/tools/list_changed` notification invalidates that attempt's catalog and prevents
subsequent model/tool work. EX does not silently refresh definitions or retry an operation against
a replacement. Matching descriptors do not prove that server implementation, dependencies or
external service behavior stayed identical.

### Startup and call approvals

Each configured server needs a separate durable startup approval showing the exact fixed argv,
canonical workspace, current executable SHA-256, allowed tools and forwarded environment variable
names. The executable is checked again after review. **Startup itself can have effects.** The
server runs as a trusted foreground host program with the host account's filesystem/network access;
cwd, argv and an allowlist are not an OS sandbox. Review scripts and dependencies as well as the
executable. EX does not attest every dependency or inspect a program's own credential stores.

The child receives only a minimal platform environment (`PATH`, `LANG`, `LC_ALL`, plus `SystemRoot`
on Windows) and explicitly listed environment variable names. Values are read from the server's
environment, are not placed in configuration records, and are not shown in approval metadata.
Model API-key variables are not automatically inherited. Explicitly forwarding a name makes its
value available to that approved host program; never put credentials directly in argv.

Every `tools/call` then needs its own approval containing original server/tool identity, frozen
definition hash and complete JSON arguments. Read-only, destructive and idempotency annotations
are untrusted hints and never waive approval. A denied call returns an error observation without
transmitting `tools/call`. There is no automatic retry. Server-requested `ping` is answered;
unsupported client-capability requests receive a method-not-found response.

### Supported schema, output and limits

Input/output schemas use an object root and a bounded JSON Schema 2020-12 subset: scalar `type`,
`properties`, `required`, `additionalProperties`, `items`, `enum`, `const`, array/string length
bounds and numeric bounds, with limited descriptive annotations. Unknown keywords are refused;
`$ref`, schema unions/combinators, patterns and full-dialect compatibility are not supported.
Arguments and structured results are validated against this subset, including strict Unicode.

Tool results accept text content blocks and optional object `structuredContent`. A successful
tool declaring an output schema must supply matching structured content. Image/audio/resource
blocks, embedded resources, resource links and asynchronous task-required tools are unsupported.
Output overflow fails explicitly; it is not silently truncated into success.

| MCP setting | Default | Accepted bounds |
| --- | ---: | --- |
| Configured servers | 0 | At most 8; fixed absolute executable and at most 32 argv entries |
| `request-timeout-seconds` | 30 | 1–300, including stalled pipe writes/reads |
| `max-message-bytes` | 262144 | 1024–1048576 |
| `max-tools` | 64 | 1–64; applies to discovery and the combined admitted catalog |
| `max-pages` | 8 | 1–16 |
| `max-output-chars` | 65536 | 256–1048576; also subject to the native lineage output budget |

Each server has 1–64 allowed names and at most 16 explicit environment names. Arguments are capped
at half the message-byte budget; results have at most 128 content blocks. Structural, inbound queue,
ancillary-message and process-lifetime limits bound malformed or flooding peers. Stderr is drained
without exposing its potentially sensitive content. EOF, malformed framing/JSON, wrong response
IDs, duplicate keys, unsupported messages, timeouts and uncertain cleanup fail closed.

There is no MCP HTTP transport, OAuth/account onboarding, resources/prompts API, sampling,
elicitation, roots export, task execution or automatic tool installation. A local MCP program can
itself use remote services under its host permissions; choosing stdio does not prevent that.

## Checkpoints, continuation and uncertainty

M6 introduced `execvori-native-v2`. M15 uses `execvori-native-v3` to also retain task plans and
correction state; earlier v1/v2 images are explicitly incompatible with the new runtime. Historical
events remain readable, and an explicit fresh retry is separate from checkpoint continuation.
See [Harness enhancement](harness-enhancement.md) before upgrading pending work.
The new binding includes source snapshot hashes, selected versions/pins, MCP launch/allowlist
configuration and existing workspace/model/budget settings. Active Skill names and the frozen
MCP catalog hash are retained with context and cumulative counters.

Continuation has two different checks:

1. **Local preflight before creating the linked child:** verify current source bytes/pins, workspace
   identity, fixed configuration and checkpoint structure. A mismatch refuses continuation without
   consuming the paused source or starting a model/MCP process.
2. **Approved startup inside the child attempt:** start fresh MCP processes only after new startup
   approvals, rediscover tools, and compare the live catalog with the checkpoint. A mismatch refuses
   model requests and tool calls. The child already exists, and startup may already have effects;
   this is not a local-preflight rejection or an automatic rollback.

Starting a new MCP process is a new, separately reviewed operation; previous startup approvals are
not reused. Completed tool results are preserved and not replayed to reconstruct history. A
cooperative pause finishes its current operation, commits the checkpoint and cleans up owned
processes. Existing [pause/reconcile/resume commands](context-recovery.md) remain unchanged.

Each startup/model/tool intent is durable before invocation. A crash or lost protocol outcome can
leave an intent unresolved even when the external effect occurred. Such an attempt cannot resume
from that source. Reconciliation confirms stopped processes and releases the workspace guard; it
does not invent a result, erase uncertainty or authorize replay. SQLite cannot transact together
with an arbitrary MCP server or external service. A fresh retry can repeat effects and is a separate
explicit choice. Cleanup tracks owned processes and observed descendants, without claiming
containment of hostile programs that detach before observation.

## Account-independent verification

```bash
./mvnw -B -ntp clean verify
python3 scripts/m6-smoke.py
cd apps/web
npm test
```

The M6 packaged script uses temporary synthetic workspaces, a numeric-loopback model fixture and
an owned stdio MCP fixture. Actual process launches, approvals, file effects, SQLite, HTTP/SSE,
checkpoint continuation and interruption are exercised; model text/token counts remain simulated.
The browser gate inspects authorized source metadata without launching a configured MCP program.
These gates require no provider account and do not constitute real-model or general third-party
MCP compatibility acceptance. Existing account/destination-dependent M2/M3/M4 gates remain pending.
Refer to [verification/m6.md](verification/m6.md) for actual commands, source revisions, outcomes and
platform coverage; [handoff.md](handoff.md) carries the next milestone.
