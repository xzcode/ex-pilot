# Agent workbench

M14 introduced a local configuration workspace for EX Pilot; M15 adds reviewed project memory
and native planning/correction through the [Harness panel](harness-enhancement.md). Current application version is
`0.17.0-SNAPSHOT`, desktop/Web version is `0.17.0`, the database schema is 12, and the channel
remains DEVELOPMENT. Real-provider access still requires the operator's own authorized account.

## Providers and model configurations

Open **Agent workbench** from the local console. Add a provider, then one or more model
configurations. The supported provider kinds are the existing native OpenAI-compatible Chat
Completions adapter, Codex, Claude Code and OpenCode. Selecting a kind does not install software,
log in to an account or establish that a provider supports a model.

For a native provider, enter the full HTTPS Chat Completions endpoint, a model identifier and
either an API key or its environment-variable name. A stored key is a write-only field: later
views show only whether a key is configured. Keep the field empty to retain the existing key;
use the explicit removal control to clear it for new revisions. Archived session configurations
retain their earlier encrypted credentials; clearing the current field is not historical key erasure.
Disable the provider to prevent execution through every retained revision, and revoke the key at
the provider if it must no longer be usable. Loopback HTTP is an explicit local-fixture option.
The service does not automatically test an endpoint while saving or opening settings.

For a CLI provider, select an installed executable and optional fixed arguments. Local discovery
reports executable presence separately from the explicit version/authentication probe. Saving a
configuration does not start a coding task. Existing host-provided runtime settings remain usable.

Each model configuration has its own display name, provider model name, request timeout and
supported execution budgets. Optional input/output prices are user-supplied prices per million
reported tokens in a named currency. No automatic pricing lookup or billing integration is used.

## Templates and permission policies

A template combines a model configuration, reusable instructions and a permission policy.
Instructions guide the task; they do not authorize a workspace, change team policy or grant
additional tool capabilities. The policies are:

| Policy | Behavior |
| --- | --- |
| Ask | Review each tool approval through the existing approval controls. |
| Automatic local reads | Allow typed, validated native local reads automatically; other operations still ask. |
| Read only | Allow those native reads and refuse other tool operations. |

Automatic decisions retain a durable approval record identifying the configured policy. MCP
annotations and provider-supplied descriptions are not trusted local-read evidence. These two
automatic policies are available only for native configurations. CLI templates support Ask only,
because their adapters cannot establish the same trusted local-read classification. Workspace
authorization and team runtime restrictions always remain in force.

## Sessions and model changes

Choose a saved model or template when creating a session. The resulting runtime identifier
represents an immutable snapshot of its provider, model, instructions, policy and price settings.
Editing a configuration creates a new selectable revision; an existing session keeps its earlier
binding. Old revisions remain visible as archived session settings. Team-managed projects must
explicitly permit the exact configured runtime identity.

A completed successful task can supply reviewed conversation context for a new follow-up.
Review that context, enter the next instruction and select the same or another compatible local
configuration. The operation creates a linked session and task, records the source and context
hash, and carries the reviewed text forward. It does not claim to reopen a private Codex, Claude
Code or OpenCode provider thread. New user turns have their own budgets; they do not modify the
previous task or erase its history. The review has a bounded character limit; the complete native
input must also fit the selected context and request byte budgets, including template instructions
and JSON encoding. The application checks these bounds before creating the new task, so a long
conversation is neither silently truncated nor accepted only to fail at the former prompt limit.

This portable follow-up is distinct from native checkpoint continuation. A paused native task
still requires its existing review/reconciliation process and resumes with the exact same
configuration, checkpoint and retained budgets. Unfinished or uncertain operations, remote and
engineering execution, and workflow-owned tasks cannot be bypassed through a follow-up.

## Conversation and usage

The conversation view aggregates actual streamed text deltas, renders Markdown and code blocks,
and keeps tool progress/results visible. Untrusted HTML is rendered as text; links and images do
not execute content or fetch remote images automatically. The existing raw event history and
artifact views remain available for detailed inspection.

The usage panel reports retained token increments, model calls and observed timing when the
adapter supplies that evidence. Estimated cost uses the prices captured in the selected runtime
snapshot. Missing usage or timing stays unknown; partial coverage remains marked. A price change
does not retroactively reprice old tasks. Estimates are not provider invoices, account balances or
pre-request spending limits.

## Configuration and backup

Settings are stored in `<database filename>.workbench` beside the selected database. For the
default `~/.execvori/execvori.db`, that is `~/.execvori/execvori.db.workbench`: `settings.bin`
contains encrypted configuration, `settings.key` is the generated local key, and `settings.lock`
coordinates access by one controller. Keep this directory outside authorized project workspaces.
The application generates a local encryption key and encrypts the configuration with authenticated
encryption. It does not use the system keychain or ask the operator to choose an encryption key.
The encryption key and encrypted settings are both private files; protecting only one is insufficient.
An account able to read both can decrypt the settings, so this does not isolate an untrusted local
administrator or another process running as the same user.

Stop the application and confirm its service has exited before copying the database, encrypted
configuration and local key as one backup set. The existing SQLite backup command covers the
database only. Retain matching configuration/key files with restricted permissions outside project
workspaces. Never copy a recovered configuration over a running installation. Missing, changed or
damaged configuration must be inspected before queued work can rely on its saved runtime bindings.

Configuration writes use revision checks. If another window has changed settings, reload and
review its state before saving again. If a response is lost, inspect the current settings before
retrying; the client does not automatically repeat an uncertain mutation. Disabling or deleting a
configuration must respect unfinished tasks and retained execution ownership. Removing a model or
template from the selection catalog retains the immutable history required by earlier sessions; it
does not erase those sessions or their saved credentials. Disabling or deleting a provider blocks
execution through all of its archived revisions after unfinished work has been resolved.

## Acceptance boundary

The original workbench acceptance is recorded in [M14 verification](verification/m14.md), and
collaboration acceptance in [M16 verification](verification/m16.md). Current UI/source checks and
remaining gates are tracked in [M17 verification](verification/m17.md).
Local fixtures validate configuration, model protocol, task lifecycle and UI behavior. They do not
complete the separately deferred real-provider account gates. Packages have no trusted
distribution signature, macOS packages remain non-notarized, and application updates remain manual.
