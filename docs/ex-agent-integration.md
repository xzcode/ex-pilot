# EX Agent API integration

EX Pilot can use the standalone Rust [EX Agent](https://github.com/xzcode/ex-agent) engine through
its public JSON API v1. The `ex-agent-api` runtime is separate from the existing Java native
Harness, Codex, Claude Code and OpenCode adapters. It does not launch a CLI or parse terminal output.

## Host configuration

Run `ex-agent-service --config /private/ex-agent/service.toml` on the same host as Pilot. Use the
EX Agent service guide for model connections and Linux execution support. The service must allow
the exact canonical project workspace, profile and connection. Its database, configuration and
credentials must remain outside that workspace.

Set a private `EX_AGENT_SERVICE_TOKEN` environment variable in both processes; it must contain at
least 32 printable non-space ASCII characters. Keep it out of command arguments, URLs, Git,
application logs and browser storage. The model-provider key belongs to the EX Agent service,
and is independent of this service credential.

Enable the adapter through the host's application configuration:

```yaml
execvori:
  ex-agent:
    enabled: true
    endpoint: http://127.0.0.1:8128/
    token-environment: EX_AGENT_SERVICE_TOKEN
    connection: openai
    profile: coding
    request-timeout-seconds: 30
    run-timeout-seconds: 600
```

The endpoint must use a numeric loopback address. HTTPS retains normal certificate verification;
HTTP is confined to numeric loopback. Redirects and ambient HTTP proxies are disabled. Browser
inputs cannot alter this destination, credential name or profile. A configured status does not
claim that the service is reachable: its API version and request scope are checked when a task starts.

In Pilot, authorize the project workspace, then select **EX Agent** in the Agent picker or new-session
dialog. Streamed text, tool results and explicit approvals use the existing conversation and inspector.
Each task creates one service session named `pilot-<Pilot run UUID>`. Follow-up tasks use Pilot's
reviewed visible-conversation mechanism and a new service session; they do not replay an engine's
private thread. The service independently enforces exact-action fingerprints and workspace policy.

## Execution and recovery contract

Pilot records a scope checkpoint and durable operation intent before creating the service session
or submitting its run. Request identifiers are deterministic; this adapter never retries a mutation
after a lost response. API v1 carries core `RuntimeEvent` version 2; those version numbers are separate.
Service event pages must retain their session identity and contiguous sequence.
Only complete reported model-turn usage becomes an accounting increment; partial cumulative stream
updates are not added twice. Missing usage remains unknown.

An approval displays the complete bounded action, arguments, workspace, environment and fingerprint.
The decision is bound to that fingerprint and request. Oversized actions are denied rather than
showing an incomplete review. A rejected action and a cancellation request are sent to the service
as distinct operations. Terminal Pilot state requires the service's final report, all preceding
events and explicit `cleanup_confirmed: true`. A cancel acknowledgement alone is insufficient.
The final receipt, operation settlement and terminal event commit in one Pilot database transaction;
an interrupted or rejected commit retains the intent and workspace guard. Ordinary resumable
checkpoint writes remain prohibited after cancellation.

If the connection is lost, execution is unknown, an event gap occurs, or cleanup cannot be confirmed,
Pilot pauses the attempt and retains the existing workspace guard and pending operation. Inspect the
`pilot-<run UUID>` session with the EX Agent service API and its private audit state; confirm that work
has stopped before using Pilot's explicit workspace reconciliation. For this adapter, inspect the
pending operation through `GET /api/v1/runs/<run-id>/checkpoint` and reconcile through the existing
CLI `projects reconcile <project-id> --run <run-id> --confirm-stopped` command or its control API.
Reconciliation requires the operator's verified stopped-execution confirmation. Do not submit the same task again
or clear an uncertain engine intent to make progress appear complete. This adapter does not advertise
checkpoint continuation, image input, remote workspace mapping, PTY interaction or automatic recovery.

The current service's enforcing file/process backend is Linux. A compiled Java adapter or macOS
desktop package does not establish a macOS execution backend. A fixture model validates the API,
approval and real-tool integration; live-provider task quality remains a separate acceptance gate.

## Verification

```sh
./mvnw -B -ntp -pl execvori-runtime-exagent -am test
```

The HTTP contract tests cover approved and denied actions, credentials, durable intent ordering,
completion evidence, delayed cleanup, unknown outcomes, dropped acknowledgements, strict JSON,
bounded responses, event gaps, workspace substitution and redirects. The cross-repository smoke
driver additionally connects this Java adapter to the built Rust service; its outcome is recorded
separately from these fixtures in the [integration evidence](verification/ex-agent-integration.md).

After building both repositories, run the actual packaged chain (Linux):

```sh
python3 scripts/ex-agent-service-smoke.py --service-binary /path/to/ex-agent-service
```

Add `--browser` after installing the Web workspace's Playwright Chromium to approve the real action
through the conversation UI. An existing Chromium executable can be selected with
`PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH`. The script owns temporary workspaces, SQLite databases,
service credentials and subprocesses. Its model is a deterministic local fixture; the Rust
execution, file mutation, Java controller, browser, cancellation and service-loss behavior are real.
