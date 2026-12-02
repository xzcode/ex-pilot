#!/usr/bin/env python3
"""Packaged M4 harness acceptance with a deterministic LOOPBACK model, never a real provider.

Uses real workspace files, reviewed host commands, SQLite, HTTP/SSE and owned JVM restart.
The model protocol and token counts are synthetic; these are not live-model acceptance results.
"""

import argparse
from collections import defaultdict
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("execvori_m2_smoke", ROOT / "scripts" / "m2-smoke.py")
M2 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M2)
M1 = M2.M1
require, successful, request = M1.require, M1.successful, M1.request


def tool(identifier, tool_name, **arguments):
    return {"index": 0, "id": identifier, "type": "function",
            "function": {"name": tool_name, "arguments": json.dumps(arguments)}}


class LocalModel:
    def __init__(self):
        self.requests = defaultdict(list)
        self.errors = []
        self.lock = threading.Lock()
        self.stalled = threading.Event()
        self.disconnected = threading.Event()
        self.closing = threading.Event()
        fixture = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                try:
                    require(self.path == "/v1/chat/completions", "Unexpected model destination")
                    require(self.headers.get("Authorization") is None, "Fixture must not receive a provider credential")
                    length = int(self.headers.get("Content-Length", "0"))
                    require(0 < length <= 1_048_576, "Request exceeded its configured bound")
                    body = json.loads(self.rfile.read(length))
                    require(body["model"] == "loopback-fixture" and body["stream"] is True, "Wrong model request")
                    require(body["store"] is False and body["stream_options"]["include_usage"] is True,
                            "Native request must disable storage and request accounting")
                    prompt = next(message["content"] for message in body["messages"] if message["role"] == "user")
                    require(prompt.startswith("M4 fixture "), "Only synthetic fixture instructions are accepted")
                    scenario = prompt.removeprefix("M4 fixture ")
                    with fixture.lock:
                        fixture.requests[scenario].append(body)
                        number = len(fixture.requests[scenario])
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                    self.send_header("Connection", "close")
                    self.end_headers()
                    if scenario == "cancel-stream":
                        fixture.stalled.set()
                        try:
                            while not fixture.closing.wait(0.05):
                                self.wfile.write(b": fixture waiting\n\n")
                                self.wfile.flush()
                        except (BrokenPipeError, ConnectionResetError):
                            fixture.disconnected.set()
                        return
                    calls, answer, usage = [], "", (20, 10, 30)
                    if scenario == "coding":
                        if number == 1:
                            calls = [tool("coding-list", "list_files", path="."), tool("coding-read", "read_file", path="sample.txt")]
                        elif number == 2:
                            require(json.loads(body["messages"][-1]["content"])["content"] == "before\n", "Read result did not return to model")
                            calls = [tool("coding-write", "write_file", path="sample.txt", content="after\n")]
                        elif number == 3:
                            calls = [tool("coding-verify", "run_command", name="verify")]
                        elif number == 4:
                            result = json.loads(body["messages"][-1]["content"])
                            require(result["exitCode"] == 0 and result["error"] is False
                                    and "INDEPENDENT_VERIFY_OK" in result["content"], "Real verifier output/status missing from model history")
                            answer = "Updated the synthetic file; the configured independent verifier passed."
                        else:
                            raise AssertionError("Unexpected repeated coding request")
                    elif scenario == "denial":
                        if number == 1:
                            calls = [tool("denied-write", "write_file", path="denied.txt", content="should not be written")]
                        else:
                            require("denied" in body["messages"][-1]["content"].lower(), "Denial did not return to model")
                            answer = "The requested write was declined."
                    elif scenario in {"budget", "malformed", "crash-approval"}:
                        calls = [tool(scenario, "write_file", path=scenario + ".txt", content="must remain absent")]
                        if scenario == "budget":
                            usage = (991, 10, 1001)
                    elif scenario == "cancel-command":
                        require(number == 1, "Canceled command must not be replayed")
                        calls = [tool("waiting-command", "run_command", name="wait")]
                    elif scenario == "after-recovery":
                        answer = "New explicit attempt after reconciliation."
                    else:
                        raise AssertionError("Unknown synthetic fixture scenario")

                    def chunk(delta, finish=None, counts=None, choices=True):
                        value = {"id": "fixture-response", "object": "chat.completion.chunk", "model": "loopback-fixture",
                                 "choices": [{"index": 0, "delta": delta, "finish_reason": finish}] if choices else [],
                                 "usage": counts}
                        self.wfile.write(("data: " + json.dumps(value, ensure_ascii=False) + "\n\n").encode("utf-8"))
                        self.wfile.flush()

                    if calls:
                        for index, call in enumerate(calls):
                            call["index"] = index
                        chunk({"role": "assistant", "tool_calls": calls}, "tool_calls")
                    else:
                        chunk({"role": "assistant", "content": answer[:12]})
                        chunk({"content": answer[12:]}, "stop")
                    if scenario != "malformed":
                        chunk({}, counts=dict(zip(("prompt_tokens", "completion_tokens", "total_tokens"), usage)), choices=False)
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
        self.closing.set()
        self.http.shutdown()
        self.http.server_close()
        self.thread.join(timeout=2)


def exercise(args, jars, evidence, checks):
    def passed(name):
        checks.append(name)
        print("PASS " + name, flush=True)

    with tempfile.TemporaryDirectory(prefix="execvori-m4-") as temporary:
        task = Path(temporary).resolve()
        workspace = task / "workspace"
        workspace.mkdir()
        (workspace / "sample.txt").write_text("before\n", encoding="utf-8")
        verifier = task / "verify.py"
        verifier.write_text("from pathlib import Path\nassert Path('sample.txt').read_bytes() == b'after\\n'\nprint('INDEPENDENT_VERIFY_OK')\n", encoding="utf-8")
        sleeper = task / "wait.py"
        sleeper.write_text("import time\nprint('OWNED_COMMAND_RUNNING', flush=True)\ntime.sleep(60)\n", encoding="utf-8")
        python = str(Path(sys.executable).resolve())
        model = LocalModel()
        properties = ["--execvori.native-api.enabled=true", f"--execvori.native-api.endpoint={model.endpoint}",
                      "--execvori.native-api.model=loopback-fixture", "--execvori.native-api.api-key-environment=",
                      "--execvori.native-api.allow-loopback-http=true", "--execvori.native-api.request-timeout-seconds=10",
                      "--execvori.native-api.run-timeout-seconds=30", "--execvori.native-api.max-reported-tokens=1000",
                      "--execvori.native-api.max-completion-tokens=128", "--execvori.native-api.command-timeout-seconds=20"]
        for name, argv in {"verify": [python, "-I", str(verifier)], "wait": [python, "-I", str(sleeper)]}.items():
            properties.extend(f"--execvori.native-api.commands.{name}[{index}]={value}" for index, value in enumerate(argv))
        server = M2.ConfiguredServer(args.java, jars["server"], task / "state.db", evidence / "server.log",
                                     args.startup_timeout, properties)
        try:
            base = server.start()
            native = next(item for item in successful(base, "/api/v1/runtimes/status") if item["id"] == "native-api")
            if not native["available"]:
                require(not sys.platform.startswith("linux"), "The Linux fixture requires actual secure-directory file execution: " + native["message"])
                require("POSIX" in native["message"], "Unexpected native configuration failure")
                passed("unsupported secure-directory file profile is explicitly unavailable; no model request sent")
                require(not model.requests, "Unavailable profile contacted the model fixture")
                return
            require(native["available"] is True and model.endpoint in native["message"], "Native destination readiness missing")
            require(not model.requests, "Discovery must not contact any model")
            project = successful(base, "/api/v1/projects", {"name": "M4 synthetic fixture", "workspace": str(workspace)})
            session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "native-api"})
            status, _ = request(base, "/api/v1/runs", {"sessionId": session["id"], "prompt": "M4 fixture coding"})
            require(status == 403, "Native workspace must have its own execution grant")
            M2.authorize(base, project, workspace)
            passed("local-only discovery, explicit endpoint and workspace authorization")

            def start(scenario):
                return M2.start_run(base, session, "M4 fixture " + scenario)

            def pending(run):
                deadline = time.monotonic() + 20
                while time.monotonic() < deadline:
                    approvals = successful(base, f"/api/v1/runs/{run}/approvals")
                    ready = next((item for item in approvals if item["status"] == "PENDING"), None)
                    if ready:
                        return ready
                    current = successful(base, f"/api/v1/runs/{run}")["run"]["state"]
                    require(current not in M1.TERMINAL, f"Run ended before next approval: {current}; events={M2.all_events(base, run)[-3:]}; model_errors={model.errors}")
                    time.sleep(0.05)
                raise AssertionError("No pending approval before deadline")

            def review_and_retire_uncertain(run, kind, scenario):
                checkpoint = successful(base, f"/api/v1/runs/{run}/checkpoint")
                operation = checkpoint["pendingOperation"]
                require(operation and operation["kind"] == kind and not checkpoint["recoverable"],
                        "Interrupted operation lost its durable uncertainty")
                guard = successful(base, f"/api/v1/projects/{project['id']}/execution-guard")
                require(guard and guard["runId"] == run, "Unconfirmed operation released its workspace guard")
                require(not any(row["type"] == "RUN_FINISHED" for row in M2.all_events(base, run)),
                        "Unconfirmed operation emitted a terminal event")
                requests_before = len(model.requests[scenario])
                status, _ = request(base, f"/api/v1/runs/{run}/retry", {})
                require(status == 403, "An unresolved guarded operation accepted a fresh retry")
                status, _ = request(base, f"/api/v1/runs/{run}/cancel", {})
                require(status == 409, "Cancel bypassed required workspace reconciliation")
                deadline = time.monotonic() + 5
                while time.monotonic() < deadline:
                    status, _ = request(base, f"/api/v1/projects/{project['id']}/execution-guard/reconcile",
                                        {"runId": run, "confirmedStopped": True})
                    if status == 200:
                        break
                    require(status == 409, "Unexpected guard reconciliation result")
                    time.sleep(.05)
                require(status == 200, "Owned native worker did not finish cleanup")
                require(successful(base, f"/api/v1/projects/{project['id']}/execution-guard") is None,
                        "Explicit reconciliation did not release the reviewed guard")
                status, _ = request(base, f"/api/v1/runs/{run}/resume", {"confirmWorkspaceReviewed": True})
                require(status == 409, "Reconciliation made an uncompleted operation replayable")
                successful(base, f"/api/v1/runs/{run}/cancel", {})
                M1.wait_state(base, run, {"CANCELED"})
                require(successful(base, f"/api/v1/runs/{run}/checkpoint")["pendingOperation"] == operation
                        and len(model.requests[scenario]) == requests_before,
                        "Retiring reviewed uncertainty erased its intent or replayed model work")

            coding = start("coding")
            review = pending(coding)
            require((workspace / "sample.txt").read_text() == "before\n", "File changed before approval")
            require("before" in review["description"] and "after" in review["description"], "Incomplete file review")
            successful(base, f"/api/v1/approvals/{review['id']}/decision", {"approved": True})
            command_review = pending(coding)
            require("Exact argv" in command_review["description"] and str(verifier) in command_review["description"]
                    and "without an OS sandbox" in command_review["description"], "Command authority is not fully disclosed")
            successful(base, f"/api/v1/approvals/{command_review['id']}/decision", {"approved": True})
            M1.wait_state(base, coding, {"SUCCEEDED"})
            require((workspace / "sample.txt").read_bytes() == b"after\n", "Reviewed write did not reach disk")
            independent = M2.command([python, "-I", verifier], cwd=workspace)
            require("INDEPENDENT_VERIFY_OK" in independent["stdout"], "Independent verifier failed")
            rows = M2.all_events(base, coding)
            usage = [row["payload"] for row in rows if row["type"] == "MODEL_USAGE"]
            require([item["cumulativeTokens"] for item in usage] == [30, 60, 90, 120], "Usage did not persist across turns")
            require(any(row["type"] == "TOOL_UPDATED" and row["payload"].get("exitCode") == 0
                        and "INDEPENDENT_VERIFY_OK" in row["payload"]["output"] for row in rows), "Actual command evidence missing")
            require(any(row["type"] == "ARTIFACT" for row in rows), "Approved write artifact missing")
            require(M1.sse_replay(base, coding, 0) == rows, "Durable native SSE differs from JSON history")
            passed("four model turns, real approved write/command, independent verification and durable usage/SSE")

            denied = start("denial")
            denied_review = pending(denied)
            successful(base, f"/api/v1/approvals/{denied_review['id']}/decision", {"approved": False})
            M1.wait_state(base, denied, {"SUCCEEDED"})
            require(not (workspace / "denied.txt").exists(), "Denied proposal changed the workspace")
            passed("single-use approval denial is returned to the model without writing")

            for scenario in ("malformed", "budget"):
                run = start(scenario)
                M1.wait_state(base, run, {"PAUSED"})
                require(not (workspace / (scenario + ".txt")).exists(), "Invalid response executed a tool")
                require(not successful(base, f"/api/v1/runs/{run}/approvals"), "Invalid response requested an approval")
                require(len(model.requests[scenario]) == 1, "Invalid response was automatically retried")
                review_and_retire_uncertain(run, "model", scenario)
                passed(scenario + " model response retains its uncompleted intent/guard; explicit review permits retirement without replay")

            stalled = start("cancel-stream")
            require(model.stalled.wait(10), "Fixture did not open its streaming response")
            successful(base, f"/api/v1/runs/{stalled}/cancel", {})
            M1.wait_state(base, stalled, {"PAUSED"}, timeout=8)
            require(model.disconnected.wait(5), "Canceled local HTTP exchange remained connected")
            review_and_retire_uncertain(stalled, "model", "cancel-stream")
            passed("cancellation closes the model stream while retaining uncertainty until explicit reconciliation and retirement")

            command_run = start("cancel-command")
            review = pending(command_run)
            successful(base, f"/api/v1/approvals/{review['id']}/decision", {"approved": True})
            identity = M2.wait_runtime_started(base, command_run)
            successful(base, f"/api/v1/runs/{command_run}/cancel", {})
            M1.wait_state(base, command_run, {"PAUSED"}, timeout=10)
            M2.await_process_exit(identity["processId"])
            review_and_retire_uncertain(command_run, "tool", "cancel-command")
            passed("owned command cleanup preserves its uncompleted intent/guard and requires explicit reviewed retirement")

            interrupted = start("crash-approval")
            pending(interrupted)
            before_requests = len(model.requests["crash-approval"])
            server.stop(force=True)
            base = server.start()
            M1.wait_state(base, interrupted, {"PAUSED"})
            require(not (workspace / "crash-approval.txt").exists(), "Interrupted approval was replayed")
            approvals = successful(base, f"/api/v1/runs/{interrupted}/approvals")
            require(all(item["status"] == "EXPIRED" for item in approvals), "Interrupted approval was not expired")
            status, _ = request(base, "/api/v1/runs", {"sessionId": session["id"], "prompt": "M4 fixture after-recovery"})
            require(status == 403, "Restart dropped an interrupted native workspace guard")
            M2.command([args.java, "-jar", jars["cli"], "--server", base, "projects", "reconcile", project["id"],
                        "--run", interrupted, "--confirm-stopped"])
            recovered = start("after-recovery")
            M1.wait_state(base, recovered, {"SUCCEEDED"})
            require(len(model.requests["crash-approval"]) == before_requests, "Restart replayed native model work")
            require(M2.all_events(base, coding) == rows, "Restart changed committed native events")
            passed("forced restart pauses pending native work, preserves guard/history and requires explicit reconciliation")
            require(not model.errors, "Loopback model contract errors: " + repr(model.errors))
        finally:
            try:
                server.stop()
            finally:
                model.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=int, default=45)
    args = parser.parse_args()
    evidence = ROOT / "target" / "m4-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    checks = []
    try:
        exercise(args, M2.packaged_jars(M2.project_version()), evidence, checks)
    except Exception as error:
        (evidence / "report.json").write_text(json.dumps({"kind": "loopback-model-fixture", "passed": checks,
                                                        "success": False, "error": str(error)}, indent=2), encoding="utf-8")
        raise
    (evidence / "report.json").write_text(json.dumps({"kind": "loopback-model-fixture", "passed": checks,
                                                    "success": True, "realProvider": False}, indent=2), encoding="utf-8")
    print(f"M4 LOOPBACK FIXTURE passed: {len(checks)} groups. Real-provider acceptance remains separate.", flush=True)


if __name__ == "__main__":
    main()
