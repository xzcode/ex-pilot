#!/usr/bin/env python3
"""M5 packaged acceptance: local model fixtures, real checkpoints/files/commands/restarts.

No provider account or external model destination is used. In-flight outcomes are intentionally
left uncertain after killing only this script's JVM; recovery must refuse to replay them.
"""

import argparse
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import sys
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("execvori_m4_smoke", ROOT / "scripts" / "m4-smoke.py")
M4 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M4)
M2, M1 = M4.M2, M4.M1
require, successful, request, tool = M4.require, M4.successful, M4.request, M4.tool


def own_orphaned_fixture_children():
    """Only this acceptance process adopts descendants of its deliberately killed child JVM."""
    if sys.platform.startswith("linux"):
        import ctypes
        libc = ctypes.CDLL(None, use_errno=True)
        libc.prctl.argtypes = [ctypes.c_int, ctypes.c_ulong, ctypes.c_ulong, ctypes.c_ulong, ctypes.c_ulong]
        libc.prctl.restype = ctypes.c_int
        # Linux UAPI linux/prctl.h: PR_SET_CHILD_SUBREAPER = 36.
        require(libc.prctl(36, 1, 0, 0, 0) == 0, "Could not own orphaned fixture children for deterministic cleanup")


def reap_owned_fixture(pid, timeout=10):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            observed, _ = os.waitpid(pid, os.WNOHANG)
            if observed == pid:
                return
        except ChildProcessError:
            if not M2.process_alive(pid):
                return
        time.sleep(.05)
    raise AssertionError("The recorded owned fixture command did not exit and reap before cleanup")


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
                    require(self.headers.get("Authorization") is None, "Fixture received a credential")
                    size = int(self.headers.get("Content-Length", "0"))
                    require(0 < size <= 6500, "Encoded request exceeded the context byte budget")
                    body = json.loads(self.rfile.read(size))
                    require(body["model"] == "m5-fixture" and body["stream"] and not body["store"], "Wrong fixture request")
                    messages = body["messages"]
                    require(messages[0]["role"] == "system", "Original system message was lost")
                    prompt = next(message["content"] for message in messages if message["role"] == "user")
                    require(prompt.startswith("M5 fixture "), "Only synthetic fixture input is accepted")
                    scenario = prompt.split()[2]
                    # Every preserved provider tool call must retain exactly one matching result.
                    pending = set()
                    for message in messages:
                        if message.get("tool_calls"):
                            require(not pending, "Compaction broke tool-result pairing")
                            pending.update(call["id"] for call in message["tool_calls"])
                        if message["role"] == "tool":
                            require(message["tool_call_id"] in pending, "Orphaned tool result")
                            pending.remove(message["tool_call_id"])
                    require(not pending, "A model request contained unfinished tool calls")
                    with fixture.lock:
                        fixture.requests[scenario].append(body)
                        number = len(fixture.requests[scenario])
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                    self.send_header("Connection", "close")
                    self.end_headers()
                    if scenario == "uncertain-model":
                        fixture.stalled.set()
                        try:
                            while not fixture.closing.wait(0.05):
                                self.wfile.write(b": waiting for synthetic interruption\n\n")
                                self.wfile.flush()
                        except (BrokenPipeError, ConnectionResetError):
                            fixture.disconnected.set()
                        return
                    calls, answer, usage = [], "", (20, 10, 30)
                    if scenario == "continue":
                        if number == 1:
                            calls = [tool("continue-write", "write_file", path="continued.txt", content="approved once\n"),
                                     tool("continue-command", "run_command", name="count")]
                        elif number == 2:
                            results = [json.loads(message["content"]) for message in messages if message["role"] == "tool"]
                            require(len(results) == 2 and not any(result["error"] for result in results), "Completed tool history was lost")
                            require("COMMAND_EXECUTED_ONCE" in results[-1]["content"] and results[-1]["exitCode"] == 0,
                                    "Actual command result/status was not restored")
                            answer = "Continued from committed tool results; the file and command each ran once."
                        else:
                            raise AssertionError("Continuation replayed a model turn")
                    elif scenario == "compact":
                        if number <= 6:
                            calls = [tool("context-read-" + str(number), "read_file", path=f"context-{number}.txt")]
                        elif number == 7:
                            answer = "Six real file reads completed with bounded compacted context."
                        else:
                            raise AssertionError("Compaction added an implicit model request")
                    elif scenario == "budget":
                        usage = (590, 10, 600)
                        if number == 1:
                            calls = [tool("budget-first", "write_file", path="budget-first.txt", content="approved once")]
                        elif number == 2:
                            calls = [tool("budget-forbidden", "write_file", path="budget-forbidden.txt", content="must remain absent")]
                        else:
                            raise AssertionError("Budget failure retried a model request")
                    elif scenario == "mismatch":
                        if number == 1:
                            calls = [tool("mismatch-write", "write_file", path="mismatch.txt", content="reviewed")]
                        elif number == 2:
                            answer = "Resumed only after the original operator configuration was restored."
                        else:
                            raise AssertionError("Mismatched configuration contacted the model")
                    elif scenario == "uncertain-command":
                        require(number == 1, "An uncertain command was replayed")
                        calls = [tool("uncertain-command", "run_command", name="hold")]
                    else:
                        raise AssertionError("Unknown fixture scenario: " + scenario)

                    def chunk(delta, finish=None, counts=None, choices=True):
                        value = {"id": "m5-response", "object": "chat.completion.chunk", "model": "m5-fixture",
                                 "choices": [{"index": 0, "delta": delta, "finish_reason": finish}] if choices else [], "usage": counts}
                        self.wfile.write(("data: " + json.dumps(value) + "\n\n").encode())
                        self.wfile.flush()

                    if calls:
                        for index, call in enumerate(calls):
                            call["index"] = index
                        chunk({"role": "assistant", "tool_calls": calls}, "tool_calls")
                    else:
                        chunk({"role": "assistant", "content": answer}, "stop")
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

    with tempfile.TemporaryDirectory(prefix="execvori-m5-") as temporary:
        task = Path(temporary).resolve()
        workspace = task / "workspace"
        workspace.mkdir()
        for index in range(1, 7):
            (workspace / f"context-{index}.txt").write_text(f"CONTEXT_FILE_{index}\n" + (str(index) * 1800), encoding="utf-8")
        counter = task / "count.py"
        counter.write_text("from pathlib import Path\np = Path('continue-count.txt')\n"
                           "with p.open('a') as out: out.write('one\\n')\n"
                           "assert Path('continued.txt').read_bytes() == b'approved once\\n'\n"
                           "print('COMMAND_EXECUTED_ONCE', flush=True)\n", encoding="utf-8")
        hold = task / "hold.py"
        hold.write_text("from pathlib import Path\nimport time\n"
                        "with Path('uncertain-count.txt').open('a') as out: out.write('one\\n')\n"
                        "print('OWNED_EFFECT_RECORDED', flush=True)\n"
                        "deadline = time.monotonic() + 30\n"
                        "while not Path('release-hold').exists() and time.monotonic() < deadline: time.sleep(.05)\n", encoding="utf-8")
        python = str(Path(sys.executable).resolve())
        model = LocalModel()
        properties = ["--execvori.native-api.enabled=true", f"--execvori.native-api.endpoint={model.endpoint}",
                      "--execvori.native-api.model=m5-fixture", "--execvori.native-api.api-key-environment=",
                      "--execvori.native-api.allow-loopback-http=true", "--execvori.native-api.request-timeout-seconds=10",
                      "--execvori.native-api.run-timeout-seconds=60", "--execvori.native-api.max-reported-tokens=1000",
                      "--execvori.native-api.max-completion-tokens=128", "--execvori.native-api.max-context-bytes=6500",
                      "--execvori.native-api.command-timeout-seconds=40"]
        for name, argv in {"count": [python, "-I", str(counter)], "hold": [python, "-I", str(hold)]}.items():
            properties.extend(f"--execvori.native-api.commands.{name}[{index}]={value}" for index, value in enumerate(argv))
        server = M2.ConfiguredServer(args.java, jars["server"], task / "state.db", evidence / "server.log",
                                     args.startup_timeout, properties)
        held_process = None
        try:
            base = server.start()

            def keyed(path, body, key, expected=200):
                status, result = request(base, path, body, headers={"Idempotency-Key": key})
                require(status == expected, f"{path}: expected {expected}, got {status}: {result}")
                return result

            def cli(*arguments):
                return json.loads(M2.command([args.java, "-jar", jars["cli"], "--server", base, *arguments])["stdout"])

            project = successful(base, "/api/v1/projects", {"name": "M5 synthetic recovery", "workspace": str(workspace)})
            stub = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "stub"})
            stub_body = {"sessionId": stub["id"], "prompt": "Synthetic idempotency gate", "scenario": "normal"}
            with ThreadPoolExecutor(max_workers=4) as pool:
                replies = list(pool.map(lambda _: keyed("/api/v1/runs", stub_body, "same-start"), range(4)))
            original = replies[0]["run"]["id"]
            require(all(item["run"]["id"] == original for item in replies), "Concurrent duplicate POST created multiple attempts")
            M1.wait_state(base, original, {"SUCCEEDED"})
            keyed("/api/v1/runs", {**stub_body, "prompt": "different input"}, "same-start", 409)
            require(cli("runs", "start", "--session", stub["id"], "--prompt", stub_body["prompt"],
                        "--idempotency-key", "same-start")["run"]["id"] == original, "CLI did not reuse the HTTP key")
            retry = keyed(f"/api/v1/runs/{original}/retry", {}, "same-retry")["run"]["id"]
            require(keyed(f"/api/v1/runs/{original}/retry", {}, "same-retry")["run"]["id"] == retry, "Retry key was not idempotent")
            M1.wait_state(base, retry, {"SUCCEEDED"})
            server.stop(force=True)
            base = server.start()
            require(keyed("/api/v1/runs", stub_body, "same-start")["run"]["id"] == original,
                    "Restart lost a completed idempotency key")
            require(len(successful(base, f"/api/v1/runs?sessionId={stub['id']}")) == 2, "Idempotency leaked additional attempts")
            status, _ = request(base, f"/api/v1/runs/{original}/resume", {"confirmWorkspaceReviewed": True})
            require(status == 409, "A runtime without resume accepted a checkpoint continuation")
            passed("concurrent/restarted HTTP and CLI submission/retry keys deduplicate; input changes conflict")

            native = next(item for item in successful(base, "/api/v1/runtimes/status") if item["id"] == "native-api")
            if not native["available"]:
                require(not sys.platform.startswith("linux") and "POSIX" in native["message"], "Unexpected unsupported profile: " + native["message"])
                require(not model.requests, "Unsupported profile sent a model request")
                passed("unsupported secure-directory profile explicitly refuses native recovery without a model request")
                return
            require(not model.requests, "Native discovery sent a model request")
            M2.authorize(base, project, workspace)
            session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "native-api"})

            def start(scenario):
                return keyed("/api/v1/runs", {"sessionId": session["id"], "prompt": "M5 fixture " + scenario},
                             "start-" + scenario.split()[0])["run"]["id"]

            def pending(run):
                deadline = time.monotonic() + 20
                while time.monotonic() < deadline:
                    ready = next((item for item in successful(base, f"/api/v1/runs/{run}/approvals") if item["status"] == "PENDING"), None)
                    if ready:
                        return ready
                    state = successful(base, f"/api/v1/runs/{run}")["run"]["state"]
                    require(state not in M1.TERMINAL, f"No approval before {state}; events={M2.all_events(base, run)[-4:]}; fixture={model.errors}")
                    time.sleep(.05)
                raise AssertionError("Timed out waiting for approval")

            def pause_after_approval(run):
                approval = pending(run)
                successful(base, f"/api/v1/runs/{run}/pause", {})
                successful(base, f"/api/v1/approvals/{approval['id']}/decision", {"approved": True})
                M1.wait_state(base, run, {"PAUSED"})
                saved = successful(base, f"/api/v1/runs/{run}/checkpoint")
                require(saved["checkpoint"] and saved["pendingOperation"] is None, "Pause did not leave a safe committed checkpoint")
                require("content" not in saved["checkpoint"], "Checkpoint API disclosed opaque context content")
                return saved

            def reconcile(run):
                # A PAUSED state can be visible just before the worker removes its active registration.
                deadline = time.monotonic() + 5
                while time.monotonic() < deadline:
                    status, result = request(base, f"/api/v1/projects/{project['id']}/execution-guard/reconcile",
                                             {"runId": run, "confirmedStopped": True})
                    if status == 200:
                        return result
                    require(status == 409, f"Unexpected reconciliation result: {status} {result}")
                    time.sleep(.05)
                raise AssertionError("Owned worker did not finish cleanup")

            def resume(run, key):
                return keyed(f"/api/v1/runs/{run}/resume", {"confirmWorkspaceReviewed": True}, key)["run"]["id"]

            def review_and_retire_uncertain(run, kind):
                checkpoint = successful(base, f"/api/v1/runs/{run}/checkpoint")
                operation = checkpoint["pendingOperation"]
                require(operation and operation["kind"] == kind and not checkpoint["recoverable"],
                        "Unconfirmed operation lost its durable intent")
                guard = successful(base, f"/api/v1/projects/{project['id']}/execution-guard")
                require(guard and guard["runId"] == run, "Unconfirmed operation released workspace ownership")
                require(not any(row["type"] == "RUN_FINISHED" for row in M2.all_events(base, run)),
                        "Unconfirmed operation emitted a terminal result")
                status, _ = request(base, f"/api/v1/runs/{run}/retry", {})
                require(status == 403, "An unresolved guarded operation accepted retry")
                status, _ = request(base, f"/api/v1/runs/{run}/cancel", {})
                require(status == 409, "Cancel bypassed reconciliation of a guarded attempt")
                reconcile(run)
                status, _ = request(base, f"/api/v1/runs/{run}/resume", {"confirmWorkspaceReviewed": True})
                require(status == 409, "Reconciliation made an uncompleted operation replayable")
                require(successful(base, f"/api/v1/projects/{project['id']}/execution-guard") is None,
                        "Explicit reconciliation failed to release the reviewed guard")
                successful(base, f"/api/v1/runs/{run}/cancel", {})
                M1.wait_state(base, run, {"CANCELED"})
                require(successful(base, f"/api/v1/runs/{run}/checkpoint")["pendingOperation"] == operation,
                        "Explicit retirement erased the historical uncompleted operation")

            continued = start("continue")
            pause_after_approval(continued)
            require((workspace / "continued.txt").read_bytes() == b"approved once\n", "Approved file effect missing")
            require(not (workspace / "continue-count.txt").exists(), "Following tool ran past the requested pause")
            parent_events = M2.all_events(base, continued)
            server.stop(force=True)
            base = server.start()
            require(M2.all_events(base, continued) == parent_events, "Restart changed committed checkpoint history")
            require(len(model.requests["continue"]) == 1, "Restart automatically replayed native work")
            keyed(f"/api/v1/runs/{continued}/resume", {"confirmWorkspaceReviewed": True}, "first-continuation", 409)
            reconcile(continued)
            require(cli("runs", "checkpoint", continued)["recoverable"], "CLI checkpoint metadata did not expose the safe boundary")
            with ThreadPoolExecutor(max_workers=3) as pool:
                children = list(pool.map(lambda _: resume(continued, "first-continuation"), range(3)))
            child = children[0]
            require(all(value == child for value in children), "Concurrent resume created multiple continuations")
            keyed(f"/api/v1/runs/{continued}/resume", {"confirmWorkspaceReviewed": True}, "second-key", 409)
            pause_after_approval(child)
            require((workspace / "continue-count.txt").read_text() == "one\n", "Named command did not execute exactly once")
            require(len(successful(base, f"/api/v1/runs/{child}/approvals")) == 1, "Completed write approval was replayed")
            reconcile(child)
            grandchild = cli("runs", "resume", child, "--confirm-workspace-reviewed", "--idempotency-key", "final-continuation")["run"]["id"]
            M1.wait_state(base, grandchild, {"SUCCEEDED"})
            require(len(model.requests["continue"]) == 2, "Completed model/tool work was replayed")
            require(not successful(base, f"/api/v1/runs/{grandchild}/approvals"), "Completed tool approvals were repeated")
            require((workspace / "continue-count.txt").read_text() == "one\n", "Recovery repeated a completed command effect")
            final_rows = M2.all_events(base, grandchild)
            usage = [row["payload"] for row in final_rows if row["type"] == "MODEL_USAGE"]
            require(usage[-1]["turn"] == 2 and usage[-1]["cumulativeTokens"] == 60, "Continuation reset model counters or tokens")
            require(M1.sse_replay(base, grandchild, 0) == final_rows, "Checkpoint audit SSE differs from durable JSON")
            require(resume(continued, "first-continuation") == child, "Consumed source lost its original idempotency result")
            passed("approved write, forced restart and two checkpoint continuations preserve a partial tool batch without replay")

            compacted = start("compact")
            M1.wait_state(base, compacted, {"SUCCEEDED"})
            compact_rows = M2.all_events(base, compacted)
            summaries = [row["payload"]["summary"] for row in compact_rows if row["type"] == "CHECKPOINT_SAVED"]
            require(any(re.search(r"compactions?\D+[1-9]", summary, re.I) or re.search(r"[1-9]\d* (?:context )?compactions?", summary, re.I)
                        for summary in summaries), "No recorded context compaction occurred")
            require(len(model.requests["compact"]) == 7, "Compaction invoked an extra model request")
            passed("bounded context compaction retains original instructions and complete tool/result pairs without model summarization")

            before_oversized = successful(base, f"/api/v1/runs?sessionId={session['id']}")
            rejected = keyed("/api/v1/runs", {"sessionId": session["id"], "prompt": "M5 fixture irreducible " + "x" * 10000},
                             "start-irreducible", 400)
            require("context/request budget" in rejected["message"], "Oversized input did not explain its configured byte budget")
            require(not model.requests["irreducible"], "An irreducible oversized prompt reached the model")
            require(successful(base, f"/api/v1/runs?sessionId={session['id']}") == before_oversized
                    and successful(base, f"/api/v1/projects/{project['id']}/execution-guard") is None,
                    "Rejected input created a task or retained a nonexistent execution guard")
            passed("irreducible context over the configured bound is rejected before task creation or model transmission")

            budget = start("budget")
            pause_after_approval(budget)
            reconcile(budget)
            budget_child = resume(budget, "budget-continuation")
            M1.wait_state(base, budget_child, {"PAUSED"})
            require(not (workspace / "budget-forbidden.txt").exists(), "Resume reset the token budget and executed a forbidden tool")
            budget_usage = [row["payload"] for row in M2.all_events(base, budget_child) if row["type"] == "MODEL_USAGE"]
            require(budget_usage[-1]["cumulativeTokens"] == 1200, "Token usage was not cumulative across continuation")
            require(not successful(base, f"/api/v1/runs/{budget_child}/approvals"), "Over-budget response requested tool approval")
            review_and_retire_uncertain(budget_child, "model")
            require(len(model.requests["budget"]) == 2 and not (workspace / "budget-forbidden.txt").exists(),
                    "Review or retirement replayed the over-budget model response")
            passed("continuation preserves cumulative budget and the uncompleted model intent/guard until reviewed retirement")

            mismatch = start("mismatch")
            pause_after_approval(mismatch)
            server.stop(force=True)
            model_property = properties.index("--execvori.native-api.model=m5-fixture")
            properties[model_property] = "--execvori.native-api.model=changed-fixture"
            base = server.start()
            reconcile(mismatch)
            keyed(f"/api/v1/runs/{mismatch}/resume", {"confirmWorkspaceReviewed": True}, "mismatch-continuation", 409)
            require(len(model.requests["mismatch"]) == 1, "Changed model configuration sent a recovery request")
            require(successful(base, f"/api/v1/runs/{mismatch}/checkpoint")["resumedRunId"] is None,
                    "Rejected preflight consumed the source checkpoint")
            server.stop()
            properties[model_property] = "--execvori.native-api.model=m5-fixture"
            base = server.start()
            mismatch_child = resume(mismatch, "mismatch-continuation")
            M1.wait_state(base, mismatch_child, {"SUCCEEDED"})
            passed("operator configuration mismatch refuses recovery before submission and does not consume the checkpoint")

            uncertain = start("uncertain-model")
            require(model.stalled.wait(10), "Synthetic model request did not start")
            server.stop(force=True)
            require(model.disconnected.wait(5), "Killed local JVM retained its fixture connection")
            base = server.start()
            M1.wait_state(base, uncertain, {"PAUSED"})
            checkpoint = successful(base, f"/api/v1/runs/{uncertain}/checkpoint")
            require(checkpoint["pendingOperation"]["kind"] == "model", "In-flight model intent was lost")
            review_and_retire_uncertain(uncertain, "model")
            require(len(model.requests["uncertain-model"]) == 1, "Unconfirmed model request was replayed")
            passed("crash during a model request retains uncertainty and refuses checkpoint replay after reconciliation")

            uncertain_command = start("uncertain-command")
            approval = pending(uncertain_command)
            successful(base, f"/api/v1/approvals/{approval['id']}/decision", {"approved": True})
            process = M2.wait_runtime_started(base, uncertain_command)
            held_process = process["processId"]
            deadline = time.monotonic() + 10
            while not (workspace / "uncertain-count.txt").exists() and time.monotonic() < deadline:
                time.sleep(.05)
            require((workspace / "uncertain-count.txt").read_text() == "one\n", "Controlled command effect did not occur")
            server.stop(force=True)
            (workspace / "release-hold").touch()
            reap_owned_fixture(held_process)
            held_process = None
            base = server.start()
            M1.wait_state(base, uncertain_command, {"PAUSED"})
            checkpoint = successful(base, f"/api/v1/runs/{uncertain_command}/checkpoint")
            require(checkpoint["pendingOperation"]["kind"] == "tool", "Command intent disappeared after its uncommitted effect")
            review_and_retire_uncertain(uncertain_command, "tool")
            require((workspace / "uncertain-count.txt").read_text() == "one\n" and len(model.requests["uncertain-command"]) == 1,
                    "Unconfirmed side effect was replayed")
            require(M2.all_events(base, grandchild) == final_rows, "Later recovery altered completed history")
            passed("crash after a real command effect retains its unresolved intent and prevents duplicate execution")
            require(not model.errors, "Local fixture contract errors: " + repr(model.errors))
        finally:
            (workspace / "release-hold").touch()
            try:
                server.stop()
            finally:
                try:
                    if held_process is not None:
                        reap_owned_fixture(held_process)
                finally:
                    model.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=int, default=45)
    args = parser.parse_args()
    own_orphaned_fixture_children()
    evidence = ROOT / "target" / "m5-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    checks = []
    try:
        exercise(args, M2.packaged_jars(M2.project_version()), evidence, checks)
    except Exception as error:
        (evidence / "report.json").write_text(json.dumps({"kind": "local-checkpoint-fixture", "passed": checks,
                                                        "success": False, "error": str(error)}, indent=2), encoding="utf-8")
        raise
    (evidence / "report.json").write_text(json.dumps({"kind": "local-checkpoint-fixture", "passed": checks,
                                                    "success": True, "realProvider": False}, indent=2), encoding="utf-8")
    print(f"M5 LOCAL CHECKPOINT FIXTURE passed: {len(checks)} groups. Real-provider acceptance remains separate.", flush=True)


if __name__ == "__main__":
    main()
