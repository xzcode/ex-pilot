#!/usr/bin/env python3
"""M7 packaged DAG acceptance with real Git/SQLite/HTTP and an optional loopback model.

No external model, provider account, remote worker or automatic branch integration is used.
"""

import argparse
from collections import defaultdict
import hashlib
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
import traceback

ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("execvori_m4_workflow_fixture", ROOT / "scripts" / "m4-smoke.py")
M4 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M4)
M2, M1 = M4.M2, M4.M1
require, request, successful = M1.require, M1.request, M1.successful
CAPTURE_HTTP_TIMEOUT = 150  # Server observation budget is 120 seconds; retain bounded response headroom.


def wait_until(read, predicate, message, timeout=25):
    deadline = time.monotonic() + timeout
    latest = None
    while time.monotonic() < deadline:
        latest = read()
        if predicate(latest):
            return latest
        time.sleep(0.1)
    raise AssertionError(f"{message}: {latest}")


def graph(base, identifier):
    return successful(base, f"/api/v1/workflows/{identifier}")


def node_states(value):
    return {node["key"]: node["runState"] for node in value["nodes"]}


def submit(base, body, key):
    status, result = request(base, "/api/v1/workflows", body, headers={"Idempotency-Key": key})
    require(status == 200, f"Workflow submission failed: {status} {result}")
    return result


def lane(base, parent, task, label, runtime="stub"):
    worktree = successful(base, f"/api/v1/projects/{parent['id']}/managed-worktrees", {
        "name": label, "workspace": str(task / label), "branch": "m7/" + label, "runtimeId": runtime,
    })
    M2.authorize(base, {"id": worktree["projectId"]}, Path(worktree["workspace"]))
    return worktree


def node(key, worktree, dependencies=(), scenario="normal", native=False):
    return {"key": key, "sessionId": worktree["sessionId"],
            "prompt": f"M7 fixture {key}" if native else f"M7 offline scheduling fixture {key}",
            "scenario": scenario, "dependsOn": list(dependencies)}


def decide_pending(base, run_id, approved=True):
    pending = successful(base, f"/api/v1/runs/{run_id}/approvals")
    for approval in pending:
        if approval["status"] == "PENDING":
            successful(base, f"/api/v1/approvals/{approval['id']}/decision", {"approved": approved})


def cli(args, jars, base, *arguments, text=False):
    capturing = arguments[:2] == ("workflows", "capture")
    started = time.monotonic()
    if capturing:
        print("Starting CLI workflow evidence capture (150-second HTTP deadline)", flush=True)
    result = M2.command([args.java, "-Dfile.encoding=UTF-8", "-jar", jars["cli"], "--server", base, *arguments],
                        timeout=180 if capturing else 30)
    if capturing:
        print(f"CLI workflow evidence capture completed in {time.monotonic() - started:.2f}s", flush=True)
    return result["stdout"] if text else json.loads(result["stdout"])


def capture(base, identifier):
    path = f"/api/v1/workflows/{identifier}/evidence"
    started = time.monotonic()
    print(f"Starting POST {path} (deadline {CAPTURE_HTTP_TIMEOUT}s)", flush=True)
    try:
        result = successful(base, path, {}, timeout=CAPTURE_HTTP_TIMEOUT)
    except OSError as error:
        raise AssertionError(f"POST {path} failed after {time.monotonic() - started:.2f}s: {error}") from error
    print(f"POST {path} completed in {time.monotonic() - started:.2f}s", flush=True)
    return result


def exercise_core(args, jars, evidence, passed):
    with tempfile.TemporaryDirectory(prefix="execvori-m7-core-") as temporary:
        task = Path(temporary).resolve()
        source = task / "source"
        baseline = M2.initialize_repository(source, {"shared.txt": "baseline\n", "untouched.txt": "preserve\n"})
        database = task / "state.db"
        server = M2.ConfiguredServer(args.java, jars["server"], database, evidence / "core.log",
                                     args.startup_timeout, ["--execvori.execution.max-concurrency=2"])
        try:
            base = server.start()
            parent = successful(base, "/api/v1/projects", {"name": "M7 task group", "workspace": str(source)})
            M2.authorize(base, parent, source)
            lanes = {key: lane(base, parent, task, key) for key in ("left", "right", "join")}
            body = {"projectId": parent["id"], "name": "并发依赖验收", "maxConcurrency": 2,
                    "nodes": [node("left", lanes["left"], scenario="approval"),
                              node("right", lanes["right"], scenario="approval"),
                              node("join", lanes["join"], ("left", "right"))]}
            invalid = json.loads(json.dumps(body))
            invalid["nodes"][0]["dependsOn"] = ["join"]
            require(request(base, "/api/v1/workflows", invalid)[0] == 400, "Cyclic DAG was accepted")
            invalid = json.loads(json.dumps(body))
            invalid["maxConcurrency"] = "2"
            require(request(base, "/api/v1/workflows", invalid)[0] == 400, "String concurrency was coerced")
            require(not successful(base, f"/api/v1/workflows?projectId={parent['id']}"), "Rejected DAG left a workflow")
            for checkout in lanes.values():
                require(not successful(base, f"/api/v1/runs?sessionId={checkout['sessionId']}"), "Rejected DAG left an orphan run")
            submitted = submit(base, body, "m7-core-once")
            identifier = submitted["id"]
            require(submit(base, body, "m7-core-once")["id"] == identifier, "Duplicate submission created another graph")
            changed = {**body, "name": "different"}
            require(request(base, "/api/v1/workflows", changed, headers={"Idempotency-Key": "m7-core-once"})[0] == 409,
                    "A submission key was reused with another graph")
            current = wait_until(lambda: graph(base, identifier),
                                 lambda value: node_states(value) == {"left": "WAITING_APPROVAL", "right": "WAITING_APPROVAL", "join": "QUEUED"},
                                 "Independent roots did not run concurrently while retaining dependency gating")
            runs = {item["key"]: item["runId"] for item in current["nodes"]}
            require(request(base, f"/api/v1/workflows/{identifier}/evidence", {})[0] == 409, "Captured evidence during active tasks")
            require(request(base, f"/api/v1/runs/{runs['left']}/retry", {})[0] == 409, "Detached workflow retry was allowed")
            require(request(base, f"/api/v1/runs/{runs['left']}/resume", {"confirmWorkspaceReviewed": True})[0] == 409,
                    "Detached workflow continuation was allowed")
            passed("atomic DAG validation, durable deduplication, parallel roots and dependency/approval gates")

            decide_pending(base, runs["left"])
            M1.wait_state(base, runs["left"], {"SUCCEEDED"})
            require(node_states(graph(base, identifier))["join"] == "QUEUED", "A partial dependency released the join")
            decide_pending(base, runs["right"])
            finished = wait_until(lambda: graph(base, identifier), lambda value: value["state"] == "REVIEW_REQUIRED",
                                  "Graph did not reach explicit review state")
            require(set(node_states(finished).values()) == {"SUCCEEDED"}, "Review state included incomplete nodes")
            require(M2.git(source, "rev-parse", "HEAD").strip() == baseline and (source / "shared.txt").read_text() == "baseline\n",
                    "Scheduling modified the source repository")
            saved = cli(args, jars, base, "workflows", "capture", identifier)
            require(hashlib.sha256(saved["content"].encode()).hexdigest() == saved["sha256"], "Saved report hash differs from its UTF-8 bytes")
            require(cli(args, jars, base, "workflows", "report", identifier, text=True) == saved["content"], "CLI report differs from saved evidence")
            # Controlled post-run edits prove that evidence reports observed files, not model claims.
            (Path(lanes["left"]["workspace"]) / "shared.txt").write_text("left post-run fixture\n", encoding="utf-8")
            (Path(lanes["right"]["workspace"]) / "shared.txt").write_text("right post-run fixture\n", encoding="utf-8")
            overlap = capture(base, identifier)
            require(overlap["sha256"] != saved["sha256"] and "shared.txt" in overlap["content"], "Changed worktrees were not captured")
            require("CONFLICT_REVIEW_REQUIRED" in overlap["content"], "Actual overlapping paths were not reported for review")
            history = successful(base, f"/api/v1/workflows/{identifier}/evidence/history")
            require({saved["sha256"], overlap["sha256"]} <= {item["sha256"] for item in history}, "A later capture overwrote historical evidence")
            require((Path(lanes["left"]["workspace"]) / "shared.txt").read_text() == "left post-run fixture\n"
                    and (Path(lanes["right"]["workspace"]) / "shared.txt").read_text() == "right post-run fixture\n",
                    "Conflict reporting overwrote a worktree")
            passed("review-required completion, real Git overlap evidence, immutable captures and HTTP/CLI parity")

            cancel_a, cancel_b = (lane(base, parent, task, key) for key in ("cancel-a", "cancel-b"))
            canceled = submit(base, {"projectId": parent["id"], "name": "Cancel dependency graph", "maxConcurrency": 1,
                                    "nodes": [node("first", cancel_a, scenario="approval"), node("later", cancel_b, ("first",))]}, "m7-cancel")
            first = canceled["nodes"][0]["runId"]
            M1.wait_state(base, first, {"WAITING_APPROVAL"})
            successful(base, f"/api/v1/workflows/{canceled['id']}/cancel", {})
            stopped = wait_until(lambda: graph(base, canceled["id"]), lambda value: value["state"] == "CANCELED", "Graph cancellation did not finish")
            for item in stopped["nodes"]:
                require(item["runState"] == "CANCELED", "A canceled graph retained runnable nodes")
                if item["key"] == "later":
                    require(not any(event["type"] == "RUNTIME_STARTED" or event["type"] == "TEXT_DELTA"
                                    for event in M2.all_events(base, item["runId"])), "Canceling a root launched its successor")
            passed("durable whole-graph cancellation freezes descendants before stopping active nodes")

            crash_a, crash_b = (lane(base, parent, task, key) for key in ("crash-a", "crash-b"))
            crash_body = {"projectId": parent["id"], "name": "Crash graph", "maxConcurrency": 1,
                          "nodes": [node("started", crash_a, scenario="approval"), node("blocked", crash_b, ("started",))]}
            crashed = submit(base, crash_body, "m7-crash")
            run_id = crashed["nodes"][0]["runId"]
            M1.wait_state(base, run_id, {"WAITING_APPROVAL"})
            server.stop(force=True)
            server.log_path = evidence / "core-restarted.log"
            base = server.start()
            recovered = graph(base, crashed["id"])
            require(recovered["state"] == "PAUSED" and node_states(recovered) == {"started": "PAUSED", "blocked": "QUEUED"},
                    "Restart replayed or released an uncertain graph")
            require(submit(base, crash_body, "m7-crash")["id"] == crashed["id"], "Restart lost workflow submission identity")
            require(graph(base, identifier)["state"] == "REVIEW_REQUIRED", "Restart changed successful graph history")
            require(successful(base, f"/api/v1/workflows/{identifier}/evidence")["sha256"] == overlap["sha256"], "Restart lost captured evidence")
            guard = successful(base, f"/api/v1/projects/{crash_a['projectId']}/execution-guard")
            if guard is not None:
                successful(base, f"/api/v1/projects/{crash_a['projectId']}/execution-guard/reconcile",
                           {"runId": run_id, "confirmedStopped": True})
            successful(base, f"/api/v1/workflows/{crashed['id']}/cancel", {})
            wait_until(lambda: graph(base, crashed["id"]), lambda value: value["state"] == "CANCELED", "Recovered graph did not cancel")
            passed("actual JVM loss preserves paused ownership, blocked dependencies, completed history and idempotency")
        finally:
            server.stop()


class WorkflowModel:
    """A deterministic response source; actual writes and verifier processes run in the JVM harness."""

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
                    require(self.path == "/v1/chat/completions" and self.headers.get("Authorization") is None,
                            "Unexpected destination or credential in local model fixture")
                    size = int(self.headers.get("Content-Length", "0"))
                    require(0 < size <= 100_000, "Unexpected model request size")
                    body = json.loads(self.rfile.read(size))
                    require(body["model"] == "m7-fixture" and body["stream"] and not body["store"], "Wrong fixture profile")
                    prompt = next(message["content"] for message in body["messages"] if message["role"] == "user")
                    require(prompt in {"M7 fixture alpha", "M7 fixture beta", "M7 fixture audit"}, "Non-fixture prompt received")
                    key = prompt.split()[-1]
                    with fixture.lock:
                        fixture.requests[key].append(body)
                        number = len(fixture.requests[key])
                    calls, answer = [], ""
                    if number == 1:
                        calls = [M4.tool(key + "-write", "write_file", path="result.txt", content="M7:" + key + "\n")]
                    elif number == 2:
                        calls = [M4.tool(key + "-verify", "run_command", name="verify")]
                    elif number == 3:
                        result = json.loads(body["messages"][-1]["content"])
                        require(result["exitCode"] == 0 and not result["error"] and "M7_ACTUAL_VERIFIER_OK" in result["content"],
                                "Real verifier output did not reach the task context")
                        answer = "The configured verifier completed in this task's own worktree."
                    else:
                        raise AssertionError("Completed native operation was replayed")
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                    self.send_header("Connection", "close")
                    self.end_headers()

                    def chunk(delta, finish=None, usage=None, choices=True):
                        value = {"id": key + "-response", "object": "chat.completion.chunk", "model": "m7-fixture",
                                 "choices": [{"index": 0, "delta": delta, "finish_reason": finish}] if choices else [], "usage": usage}
                        self.wfile.write(("data: " + json.dumps(value) + "\n\n").encode())

                    if calls:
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

    def close(self):
        self.http.shutdown()
        self.http.server_close()
        self.thread.join(timeout=2)


def exercise_native(args, jars, evidence, passed):
    with tempfile.TemporaryDirectory(prefix="execvori-m7-native-") as temporary:
        task = Path(temporary).resolve()
        source = task / "source"
        M2.initialize_repository(source, {"seed.txt": "M7 independent worktrees\n"})
        verifier = task / "verify.py"
        verifier.write_text("from pathlib import Path\ns=Path('result.txt').read_text()\n"
                            "assert s in {'M7:alpha\\n','M7:beta\\n','M7:audit\\n'}, s\n"
                            "print('M7_ACTUAL_VERIFIER_OK:' + s.strip())\n", encoding="utf-8")
        model = WorkflowModel()
        properties = ["--execvori.execution.max-concurrency=2", "--execvori.native-api.enabled=true",
                      f"--execvori.native-api.endpoint=http://127.0.0.1:{model.http.server_port}/v1/chat/completions",
                      "--execvori.native-api.model=m7-fixture", "--execvori.native-api.api-key-environment=",
                      "--execvori.native-api.allow-loopback-http=true", "--execvori.native-api.run-timeout-seconds=90",
                      "--execvori.native-api.request-timeout-seconds=10", "--execvori.native-api.command-timeout-seconds=10"]
        argv = [str(Path(sys.executable).resolve()), "-I", str(verifier)]
        properties.extend(f"--execvori.native-api.commands.verify[{i}]={value}" for i, value in enumerate(argv))
        server = M2.ConfiguredServer(args.java, jars["server"], task / "native.db", evidence / "native.log",
                                     args.startup_timeout, properties)
        try:
            base = server.start()
            native = next(item for item in successful(base, "/api/v1/runtimes/status") if item["id"] == "native-api")
            if not native["available"]:
                require(not sys.platform.startswith("linux") and "POSIX" in native["message"], "Unexpected native profile failure")
                require(not model.requests, "Unsupported profile contacted a model")
                passed("unsupported native filesystem profile is explicitly unavailable; portable DAG/Git gates still executed")
                return
            parent = successful(base, "/api/v1/projects", {"name": "M7 native fixture", "workspace": str(source)})
            M2.authorize(base, parent, source)
            lanes = {key: lane(base, parent, task, key, "native-api") for key in ("alpha", "beta", "audit")}
            submitted = submit(base, {"projectId": parent["id"], "name": "Actual isolated tools", "maxConcurrency": 2,
                                     "nodes": [node("alpha", lanes["alpha"], native=True), node("beta", lanes["beta"], native=True),
                                               node("audit", lanes["audit"], ("alpha", "beta"), native=True)]}, "m7-native-once")
            identifier = submitted["id"]
            waiting = wait_until(lambda: graph(base, identifier),
                                 lambda value: node_states(value) == {"alpha": "WAITING_APPROVAL", "beta": "WAITING_APPROVAL", "audit": "QUEUED"},
                                 "Native roots did not independently request scoped write approvals")
            require(set(model.requests) == {"alpha", "beta"} and not (source / "result.txt").exists(),
                    "Native scheduling contacted a blocked task or modified the source")
            deadline = time.monotonic() + 45
            while time.monotonic() < deadline:
                current = graph(base, identifier)
                if current["state"] == "REVIEW_REQUIRED":
                    break
                require(current["state"] == "RUNNING", f"Native graph failed: {current}")
                for item in current["nodes"]:
                    decide_pending(base, item["runId"])
                time.sleep(0.1)
            else:
                raise AssertionError("Native graph did not finish")
            require(not model.errors, f"Local model validation failed: {model.errors}")
            require({key: len(values) for key, values in model.requests.items()} == {"alpha": 3, "beta": 3, "audit": 3},
                    "Native graph lost or replayed a model turn")
            for item in current["nodes"]:
                require((Path(item["workspace"]) / "result.txt").read_text() == "M7:" + item["key"] + "\n",
                        "A task wrote another task's checkout")
                updates = [event["payload"] for event in M2.all_events(base, item["runId"]) if event["type"] == "TOOL_UPDATED"]
                require(any(event.get("exitCode") == 0 and "M7_ACTUAL_VERIFIER_OK" in event.get("output", "") for event in updates),
                        "Persisted run evidence lacks actual successful verifier output")
            saved = capture(base, identifier)
            require("CONFLICT_REVIEW_REQUIRED" in saved["content"] and "result.txt" in saved["content"], "Actual native overlap missing from captured report")
            require("run\\_command" in saved["content"] and "Output SHA-256" in saved["content"], "Report lacks actual tool verification references")
            require(not (source / "result.txt").exists(), "Evidence silently integrated a task branch")
            passed("actual approved native writes and verifier processes execute in three isolated worktrees with DAG ordering")
            passed("actual native outputs, command exit results and path overlaps are durably reviewable without automatic merging")
        finally:
            server.stop()
            model.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=float, default=45)
    args = parser.parse_args()
    evidence = ROOT / "target" / "m7-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    checks = []
    result = {"status": "FAILED", "mode": "LOCAL_DAG_GIT_AND_LOOPBACK_MODEL", "realProviderCalled": False, "checks": checks}

    def passed(name):
        checks.append(name)
        print("PASS " + name, flush=True)

    try:
        jars = M2.packaged_jars(M2.project_version())
        exercise_core(args, jars, evidence, passed)
        exercise_native(args, jars, evidence, passed)
        result["status"] = "PASSED"
    except Exception as error:
        result["error"] = str(error)
        raise
    finally:
        (evidence / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"M7 local scheduling acceptance passed ({len(checks)} groups); no real provider was called.")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, OSError, subprocess.SubprocessError, ValueError, KeyError) as error:
        print(f"M7 local scheduling acceptance FAILED: {error}", file=sys.stderr)
        traceback.print_exc()
        sys.exit(1)
