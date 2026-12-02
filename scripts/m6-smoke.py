#!/usr/bin/env python3
"""M6 packaged acceptance: real local MCP processes, pinned sources, approvals and recovery.

The model is a deterministic numeric-loopback fixture. No external provider account is used.
"""

import argparse
from collections import defaultdict
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import importlib.util
import json
import os
from pathlib import Path
import shutil
import signal
import sys
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("execvori_m5_smoke", ROOT / "scripts" / "m5-smoke.py")
M5 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M5)
M4, M2, M1 = M5.M4, M5.M2, M5.M1
require, successful, request, tool = M5.require, M5.successful, M5.request, M5.tool


def model_name(name):
    return "mcp_fixture_" + hashlib.sha256(name.encode()).hexdigest()[:24]


class LocalModel:
    def __init__(self):
        self.requests = defaultdict(list)
        self.errors = []
        self.lock = threading.Lock()
        fixture = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                try:
                    require(self.path == "/v1/chat/completions", "Unexpected model destination")
                    require(self.headers.get("Authorization") is None, "Synthetic model received a credential")
                    size = int(self.headers.get("Content-Length", "0"))
                    require(0 < size <= 20000, "M6 request exceeded its configured context budget")
                    body = json.loads(self.rfile.read(size))
                    require(body["model"] == "m6-fixture" and body["stream"] and not body["store"], "Wrong M6 fixture request")
                    messages = body["messages"]
                    prompt = next(message["content"] for message in messages if message["role"] == "user")
                    require(prompt.startswith("M6 fixture "), "Only synthetic fixture prompts are accepted")
                    scenario = prompt.split()[2]
                    serialized = json.dumps(messages)
                    require("ROOT_GUIDANCE_FIXTURE" in serialized and "NESTED_GUIDANCE_FIXTURE" in serialized,
                            "Repository instruction bodies/scopes were not supplied")
                    require("ROOT_GUIDANCE_FIXTURE" not in messages[0]["content"], "Repository content became a system instruction")
                    require("UNTRUSTED_SERVER_INSTRUCTIONS" not in serialized, "MCP initialize instructions were adopted")
                    names = {item["function"]["name"] for item in body["tools"]}
                    require({"load_skill", model_name("record"), model_name("hold"), model_name("change")} <= names,
                            "The selected skill/MCP catalog was not exposed")
                    require(model_name("unlisted") not in names, "A tool outside the operator allowlist was exposed")
                    with fixture.lock:
                        fixture.requests[scenario].append(body)
                        number = len(fixture.requests[scenario])
                    calls, answer = [], ""
                    if scenario in {"continue", "catalog"}:
                        if number == 1:
                            require("SELECTED_SKILL_BODY" not in serialized, "Skill body was loaded before activation")
                            calls = [tool(scenario + "-skill", "load_skill", name="fixture-skill")]
                        elif number == 2:
                            require("SELECTED_SKILL_BODY" in serialized, "Selected skill did not reach subsequent context")
                            calls = [tool(scenario + "-record", model_name("record"), value=scenario),
                                     tool(scenario + "-write", "write_file", path=f"src/{scenario}.txt", content="reviewed once\n")]
                        elif number == 3 and scenario == "continue":
                            require("SELECTED_SKILL_BODY" in serialized, "Loaded skill was not preserved through recovery")
                            outcomes = [json.loads(message["content"]) for message in messages if message["role"] == "tool"]
                            require(len(outcomes) == 3 and not any(item["error"] for item in outcomes), "Completed history was lost")
                            require("MCP_ACTUAL_EFFECT:continue" in outcomes[1]["content"], "Actual MCP response was not restored")
                            answer = "Approved MCP and native file work completed once, with pinned context and retained skill guidance."
                        else:
                            raise AssertionError("An accepted model/tool step was replayed or catalog refusal was bypassed")
                    elif scenario == "deny-tool":
                        if number == 1:
                            calls = [tool("denied-mcp-call", model_name("record"), value="denied")]
                        elif number == 2:
                            outcomes = [json.loads(message["content"]) for message in messages if message["role"] == "tool"]
                            require(len(outcomes) == 1 and outcomes[0]["error"] and "denied" in outcomes[0]["content"],
                                    "Approval denial was not returned as a tool refusal")
                            answer = "The MCP operation was denied and no request was sent."
                        else:
                            raise AssertionError("Denied operation was retried")
                    elif scenario in {"uncertain", "timeout", "cancel", "changed"}:
                        require(number == 1, "Uncertain or canceled MCP work triggered an extra model request")
                        calls = [tool(scenario + "-mcp", model_name("change" if scenario == "changed" else "hold"), value=scenario)]
                    else:
                        raise AssertionError("Unexpected M6 fixture scenario")
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                    self.send_header("Connection", "close")
                    self.end_headers()

                    def chunk(delta, finish=None, usage=None, choices=True):
                        value = {"id": "m6-response", "object": "chat.completion.chunk", "model": "m6-fixture",
                                 "choices": [{"index": 0, "delta": delta, "finish_reason": finish}] if choices else [], "usage": usage}
                        self.wfile.write(("data: " + json.dumps(value) + "\n\n").encode())
                        self.wfile.flush()

                    if calls:
                        for index, call in enumerate(calls):
                            call["index"] = index
                        chunk({"role": "assistant", "tool_calls": calls}, "tool_calls")
                    else:
                        chunk({"role": "assistant", "content": answer}, "stop")
                    chunk({}, usage={"prompt_tokens": 20, "completion_tokens": 10, "total_tokens": 30}, choices=False)
                    self.wfile.write(b"data: [DONE]\n\n")
                    self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError):
                    pass
                except Exception as error:
                    with fixture.lock:
                        fixture.errors.append(str(error))
                finally:
                    self.close_connection = True

        self.http = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.http.daemon_threads = True
        self.thread = threading.Thread(target=self.http.serve_forever, daemon=True)
        self.thread.start()

    @property
    def endpoint(self):
        return f"http://127.0.0.1:{self.http.server_port}/v1/chat/completions"

    def close(self):
        self.http.shutdown()
        self.http.server_close()
        self.thread.join(timeout=2)


def exercise(args, jars, evidence, checks):
    def passed(name):
        checks.append(name)
        print("PASS " + name, flush=True)

    with tempfile.TemporaryDirectory(prefix="execvori-m6-") as temporary:
        task = Path(temporary).resolve()
        workspace = task / "workspace"
        workspace.mkdir()
        (workspace / "src").mkdir()
        root_source = "# Root\nROOT_GUIDANCE_FIXTURE: apply root guidance; the user task has precedence.\n"
        (workspace / "AGENTS.md").write_text(root_source, encoding="utf-8")
        (workspace / "src" / "AGENTS.md").write_text("# Nested\nNESTED_GUIDANCE_FIXTURE: applies only within src.\n", encoding="utf-8")
        skill = workspace / ".execvori" / "skills" / "fixture-skill" / "SKILL.md"
        skill.parent.mkdir(parents=True)
        skill.write_text('---\nname: fixture-skill\ndescription: Synthetic acceptance helper\nmetadata:\n  version: "1.0.0"\n---\n'
                         "SELECTED_SKILL_BODY: follow reviewed operations and report actual evidence.\n", encoding="utf-8")
        skill_hash = hashlib.sha256(skill.read_bytes()).hexdigest()
        (workspace / "catalog-version.txt").write_text("one", encoding="utf-8")
        model = LocalModel()
        properties = ["--execvori.native-api.enabled=true", f"--execvori.native-api.endpoint={model.endpoint}",
                      "--execvori.native-api.model=m6-fixture", "--execvori.native-api.api-key-environment=",
                      "--execvori.native-api.allow-loopback-http=true", "--execvori.native-api.request-timeout-seconds=10",
                      "--execvori.native-api.run-timeout-seconds=90", "--execvori.native-api.max-context-bytes=20000",
                      "--execvori.native-api.context.repository-instructions=true",
                      "--execvori.native-api.context.skills.fixture-skill.version=1.0.0",
                      f"--execvori.native-api.context.skills.fixture-skill.sha256={skill_hash}",
                      "--execvori.native-api.mcp.request-timeout-seconds=15"]
        argv = [str(Path(sys.executable).resolve()), "-I", str(ROOT / "scripts" / "fixtures" / "mcp_stdio.py")]
        properties.extend(f"--execvori.native-api.mcp.servers.fixture.argv[{index}]={value}" for index, value in enumerate(argv))
        properties.extend(f"--execvori.native-api.mcp.servers.fixture.allowed-tools[{index}]={value}"
                          for index, value in enumerate(["record", "hold", "change"]))
        server = M2.ConfiguredServer(args.java, jars["server"], task / "state.db", evidence / "server.log",
                                     args.startup_timeout, properties)
        orphan_pid = None
        try:
            base = server.start()
            project = successful(base, "/api/v1/projects", {"name": "M6 synthetic extensions", "workspace": str(workspace)})
            preview_path = f"/api/v1/projects/{project['id']}/runtime-context?runtimeId=native-api"
            status, _ = request(base, preview_path)
            require(status == 403, "Source preview read an unauthorized workspace")
            M2.authorize(base, project, workspace)
            preview = successful(base, preview_path)
            require(not (workspace / "mcp-effects.jsonl").exists() and not model.requests, "Context inspection started an external operation")
            native = next(item for item in successful(base, "/api/v1/runtimes/status") if item["id"] == "native-api")
            if not native["available"]:
                require(not sys.platform.startswith("linux") and "POSIX" in native["message"], "Unexpected unsupported native profile")
                require(not preview["supported"], "Unsupported source profile claimed successful inspection")
                passed("authorized local preview and runtime explicitly refuse unsupported secure-directory profile without starting MCP/model")
                return
            require(preview["supported"] and len(preview["instructions"]) == 2 and preview["skills"][0]["sha256"] == skill_hash,
                    "Source metadata differs from actual scoped instruction/skill files")
            require(len(preview["mcpServers"]) == 1 and set(preview["mcpServers"][0]["allowedTools"]) == {"record", "hold", "change"},
                    "Configured server allowlist missing")
            metadata = json.dumps(preview)
            require("SELECTED_SKILL_BODY" not in metadata and "ROOT_GUIDANCE_FIXTURE" not in metadata and argv[0] not in metadata,
                    "Metadata preview disclosed source text or executable configuration")
            cli = json.loads(M2.command([args.java, "-jar", jars["cli"], "--server", base,
                                         "projects", "context", project["id"]])["stdout"])
            require(cli["snapshotSha256"] == preview["snapshotSha256"], "CLI context differs from HTTP metadata")
            passed("authorized HTTP/CLI source preview identifies scoped AGENTS, pinned skill and MCP allowlist without process/model execution")
            session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "native-api"})

            def effects(kind=None, value=None):
                path = workspace / "mcp-effects.jsonl"
                rows = [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []
                return [row for row in rows if (kind is None or row["kind"] == kind) and (value is None or row["value"] == value)]

            def start(scenario):
                return M2.start_run(base, session, "M6 fixture " + scenario)

            def pending(run, operation):
                deadline = time.monotonic() + 20
                while time.monotonic() < deadline:
                    approvals = successful(base, f"/api/v1/runs/{run}/approvals")
                    ready = next((item for item in approvals if item["status"] == "PENDING"), None)
                    if ready:
                        require(ready["description"].startswith(operation + "\n"), f"Expected {operation}, got {ready['description'][:150]}")
                        return ready
                    state = successful(base, f"/api/v1/runs/{run}")["run"]["state"]
                    require(state not in M1.TERMINAL, f"No {operation} approval before {state}; events={M2.all_events(base, run)[-4:]}; fixture={model.errors}")
                    time.sleep(.05)
                raise AssertionError("Timed out waiting for " + operation)

            def decide(approval, approved=True):
                return successful(base, f"/api/v1/approvals/{approval['id']}/decision", {"approved": approved})

            def approve_start(run):
                approval = pending(run, "mcpServerStart")
                require("Exact argv" in approval["description"] and "Executable SHA-256" in approval["description"]
                        and "not an OS sandbox" in approval["description"], "Server authority/digest was not reviewed")
                decide(approval)

            def reconcile(run):
                deadline = time.monotonic() + 5
                while time.monotonic() < deadline:
                    status, result = request(base, f"/api/v1/projects/{project['id']}/execution-guard/reconcile",
                                             {"runId": run, "confirmedStopped": True})
                    if status == 200:
                        return result
                    require(status == 409, f"Unexpected guard reconciliation: {status} {result}")
                    time.sleep(.05)
                raise AssertionError("Owned worker did not finish cleanup")

            def resume(run, key):
                status, result = request(base, f"/api/v1/runs/{run}/resume", {"confirmWorkspaceReviewed": True},
                                         headers={"Idempotency-Key": key})
                require(status == 200, f"Continuation refused: {status} {result}")
                return result["run"]["id"]

            def review_and_retire_uncertain(run, scenario):
                checkpoint = successful(base, f"/api/v1/runs/{run}/checkpoint")
                operation = checkpoint["pendingOperation"]
                require(operation and operation["kind"] == "tool" and not checkpoint["recoverable"],
                        "Unconfirmed MCP call lost its durable intent")
                guard = successful(base, f"/api/v1/projects/{project['id']}/execution-guard")
                require(guard and guard["runId"] == run, "Unconfirmed MCP call released workspace ownership")
                require(not any(row["type"] == "RUN_FINISHED" for row in M2.all_events(base, run)),
                        "Unconfirmed MCP call emitted a terminal result")
                effects_before = effects()
                requests_before = len(model.requests[scenario])
                status, _ = request(base, f"/api/v1/runs/{run}/retry", {})
                require(status == 403, "An unresolved guarded MCP call accepted retry")
                status, _ = request(base, f"/api/v1/runs/{run}/cancel", {})
                require(status == 409, "Cancel bypassed reconciliation of an unresolved MCP call")
                reconcile(run)
                require(successful(base, f"/api/v1/projects/{project['id']}/execution-guard") is None,
                        "Explicit reconciliation failed to release the reviewed guard")
                status, _ = request(base, f"/api/v1/runs/{run}/resume", {"confirmWorkspaceReviewed": True})
                require(status == 409, "Reconciliation made an uncompleted MCP call replayable")
                successful(base, f"/api/v1/runs/{run}/cancel", {})
                M1.wait_state(base, run, {"CANCELED"})
                require(successful(base, f"/api/v1/runs/{run}/checkpoint")["pendingOperation"] == operation,
                        "Explicit retirement erased the historical uncompleted MCP call")
                require(effects() == effects_before and len(model.requests[scenario]) == requests_before,
                        "Blocked actions, review or retirement replayed MCP/model work")

            def pause_at_mcp(run):
                approval = pending(run, "mcpToolCall")
                successful(base, f"/api/v1/runs/{run}/pause", {})
                decide(approval)
                M1.wait_state(base, run, {"PAUSED"})
                checkpoint = successful(base, f"/api/v1/runs/{run}/checkpoint")
                require(checkpoint["pendingOperation"] is None and checkpoint["checkpoint"]["format"] == "execvori-native-v2",
                        "MCP pause did not reach a versioned committed boundary")

            denied_start = start("denied-start")
            decide(pending(denied_start, "mcpServerStart"), False)
            M1.wait_state(base, denied_start, {"FAILED"})
            require(not effects() and not model.requests, "Denied MCP startup launched a program or model request")
            require(successful(base, f"/api/v1/runs/{denied_start}/checkpoint")["pendingOperation"] is None
                    and successful(base, f"/api/v1/projects/{project['id']}/execution-guard") is None,
                    "Denied startup retained a nonexistent started operation or workspace guard")
            passed("denying server startup prevents every subprocess, discovery and model request")

            denied_tool = start("deny-tool")
            approve_start(denied_tool)
            approval = pending(denied_tool, "mcpToolCall")
            require(not effects("record", "denied"), "MCP tool ran before per-call approval")
            require('"value":"denied"' in approval["description"] and "Tool definition SHA-256" in approval["description"],
                    "MCP request approval omitted exact arguments or catalog identity")
            decide(approval, False)
            M1.wait_state(base, denied_tool, {"SUCCEEDED"})
            require(not effects("record", "denied"), "Read-only hint bypassed approval denial")
            require(successful(base, f"/api/v1/runs/{denied_tool}/checkpoint")["pendingOperation"] is None
                    and successful(base, f"/api/v1/projects/{project['id']}/execution-guard") is None,
                    "Confirmed tool denial did not complete its durable intent and release ownership")
            passed("paginated dynamic discovery filters allowlist; read-only/idempotent hints do not bypass exact per-call denial")

            continued = start("continue")
            approve_start(continued)
            pause_at_mcp(continued)
            require(len(effects("record", "continue")) == 1 and not (workspace / "src" / "continue.txt").exists(),
                    "Pause repeated MCP effect or executed the next native tool")
            parent_events = M2.all_events(base, continued)
            server.stop(force=True)
            base = server.start()
            reconcile(continued)
            starts_before = len(effects("startup"))
            (workspace / "AGENTS.md").write_text(root_source + "CHANGED_SOURCE\n", encoding="utf-8")
            status, _ = request(base, f"/api/v1/runs/{continued}/resume", {"confirmWorkspaceReviewed": True})
            require(status == 409, "Changed repository instructions were accepted by resume preflight")
            require(len(effects("startup")) == starts_before and len(model.requests["continue"]) == 2,
                    "Changed-source refusal started MCP or contacted a model")
            require(successful(base, f"/api/v1/runs/{continued}/checkpoint")["resumedRunId"] is None,
                    "Failed local context preflight consumed the source checkpoint")
            (workspace / "AGENTS.md").write_text(root_source, encoding="utf-8")
            passed("source change refuses continuation before child creation, MCP startup or model request; restored bytes remain recoverable")
            child = resume(continued, "m6-continue")
            approve_start(child)
            decide(pending(child, "fileChange"))
            M1.wait_state(base, child, {"SUCCEEDED"})
            require(len(effects("record", "continue")) == 1 and (workspace / "src" / "continue.txt").read_bytes() == b"reviewed once\n",
                    "Recovered tool batch replayed MCP work or missed its reviewed write")
            rows = M2.all_events(base, child)
            usage = [row["payload"] for row in rows if row["type"] == "MODEL_USAGE"]
            require(len(usage) == 1 and usage[0]["turn"] == 3 and usage[0]["cumulativeTokens"] == 90, "Recovery reset model accounting")
            require(M1.sse_replay(base, child, 0) == rows and M2.all_events(base, continued) == parent_events,
                    "Durable extension audit changed after recovery")
            artifacts = successful(base, f"/api/v1/runs/{child}/artifacts")
            require({"native-mcp-catalog.json", "native-source-manifest.json"} <= {item["name"] for item in artifacts},
                    "Frozen catalog/source provenance artifacts missing")
            passed("real MCP effect, mid-batch pause, JVM restart and approved continuation preserve loaded skills/budgets/SSE without tool replay")

            changed_catalog = start("catalog")
            approve_start(changed_catalog)
            pause_at_mcp(changed_catalog)
            reconcile(changed_catalog)
            (workspace / "catalog-version.txt").write_text("two", encoding="utf-8")
            changed_child = resume(changed_catalog, "m6-catalog-change")
            approve_start(changed_child)
            M1.wait_state(base, changed_child, {"FAILED"})
            require(len(model.requests["catalog"]) == 2 and len(effects("record", "catalog")) == 1
                    and not (workspace / "src" / "catalog.txt").exists(), "Catalog mismatch replayed or advanced work")
            require(successful(base, f"/api/v1/runs/{changed_child}/checkpoint")["pendingOperation"] is None
                    and successful(base, f"/api/v1/projects/{project['id']}/execution-guard") is None,
                    "Confirmed catalog preflight failure retained an operation or workspace guard")
            (workspace / "catalog-version.txt").write_text("one", encoding="utf-8")
            passed("changed discovered catalog fails the approved continuation before model or pending-tool execution")

            changed_during_call = start("changed")
            approve_start(changed_during_call)
            decide(pending(changed_during_call, "mcpToolCall"))
            M1.wait_state(base, changed_during_call, {"PAUSED"})
            checkpoint = successful(base, f"/api/v1/runs/{changed_during_call}/checkpoint")
            require(checkpoint["pendingOperation"] and not checkpoint["recoverable"] and len(effects("change", "changed")) == 1,
                    "Catalog mutation discarded the uncertain-call boundary")
            review_and_retire_uncertain(changed_during_call, "changed")
            passed("tools/list_changed preserves intent/guard until explicit reconciliation and retirement without replay")

            timed_out = start("timeout")
            approve_start(timed_out)
            identity = M2.wait_runtime_started(base, timed_out)
            decide(pending(timed_out, "mcpToolCall"))
            M1.wait_state(base, timed_out, {"PAUSED"}, timeout=25)
            M2.await_process_exit(identity["processId"])
            require(len(effects("hold", "timeout")) == 1 and len(model.requests["timeout"]) == 1,
                    "Timed-out MCP call lost or repeated its actual effect")
            review_and_retire_uncertain(timed_out, "timeout")
            passed("an MCP response timeout after a real effect preserves intent/guard despite successful process cleanup and forbids replay")

            canceled = start("cancel")
            approve_start(canceled)
            identity = M2.wait_runtime_started(base, canceled)
            decide(pending(canceled, "mcpToolCall"))
            deadline = time.monotonic() + 10
            while not effects("hold", "cancel") and time.monotonic() < deadline:
                time.sleep(.05)
            require(len(effects("hold", "cancel")) == 1, "Controlled MCP call did not reach its real side effect")
            successful(base, f"/api/v1/runs/{canceled}/cancel", {})
            M1.wait_state(base, canceled, {"PAUSED"}, timeout=10)
            M2.await_process_exit(identity["processId"])
            review_and_retire_uncertain(canceled, "cancel")
            passed("cancellation stops the actual MCP process while retaining intent/guard until reviewed retirement without replay")

            uncertain = start("uncertain")
            approve_start(uncertain)
            identity = M2.wait_runtime_started(base, uncertain)
            orphan_pid = identity["processId"]
            decide(pending(uncertain, "mcpToolCall"))
            deadline = time.monotonic() + 10
            while not effects("hold", "uncertain") and time.monotonic() < deadline:
                time.sleep(.05)
            require(len(effects("hold", "uncertain")) == 1, "Uncertain fixture effect was not actually written")
            server.stop(force=True)
            os.kill(orphan_pid, signal.SIGTERM)
            M5.reap_owned_fixture(orphan_pid)
            orphan_pid = None
            base = server.start()
            M1.wait_state(base, uncertain, {"PAUSED"})
            checkpoint = successful(base, f"/api/v1/runs/{uncertain}/checkpoint")
            require(checkpoint["pendingOperation"] and not checkpoint["recoverable"], "JVM loss erased the uncertain MCP call")
            review_and_retire_uncertain(uncertain, "uncertain")
            require(len(effects("hold", "uncertain")) == 1 and len(model.requests["uncertain"]) == 1,
                    "Reconciliation replayed an MCP call whose outcome was unknown")
            passed("forced JVM loss after a real MCP effect preserves uncertainty and refuses replay after explicit process reconciliation")
            require(not model.errors, "Local model contract failures: " + repr(model.errors))
        finally:
            try:
                server.stop()
                if orphan_pid is not None:
                    try:
                        os.kill(orphan_pid, signal.SIGTERM)
                        M5.reap_owned_fixture(orphan_pid)
                    except ProcessLookupError:
                        pass
            finally:
                model.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=int, default=45)
    args = parser.parse_args()
    M5.own_orphaned_fixture_children()
    evidence = ROOT / "target" / "m6-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    checks = []
    try:
        exercise(args, M2.packaged_jars(M2.project_version()), evidence, checks)
    except Exception as error:
        (evidence / "report.json").write_text(json.dumps({"kind": "local-mcp-and-model-fixture", "passed": checks,
                                                        "success": False, "error": str(error)}, indent=2), encoding="utf-8")
        raise
    (evidence / "report.json").write_text(json.dumps({"kind": "local-mcp-and-model-fixture", "passed": checks,
                                                    "success": True, "realProvider": False}, indent=2), encoding="utf-8")
    print(f"M6 LOCAL EXTENSIONS FIXTURE passed: {len(checks)} groups. No real provider was contacted.", flush=True)


if __name__ == "__main__":
    main()
