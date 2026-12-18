#!/usr/bin/env python3
"""Run the packaged Pilot -> Java Runtime SPI -> Rust EX Agent API -> real file chain.

The model is a deterministic loopback fixture. No external model account or provider key is used.
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import subprocess
import tempfile
import threading
import time
from collections import defaultdict
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("pilot_m2", ROOT / "scripts" / "m2-smoke.py")
M2 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M2)
M1 = M2.M1
require, successful, request = M1.require, M1.successful, M1.request


class Model:
    def __init__(self):
        self.calls = defaultdict(int)
        self.errors = []
        fixture = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                try:
                    require(self.path == "/v1/chat/completions", "Unexpected model path")
                    require(self.headers.get("Authorization") is None, "Fixture must receive no model credential")
                    length = int(self.headers.get("Content-Length", "0"))
                    require(0 < length <= 1048576, "Unexpected model request size")
                    body = json.loads(self.rfile.read(length))
                    require(body["stream"] is True and body["model"] == "fixture", "Unexpected model protocol")
                    prompt = next(m["content"] for m in reversed(body["messages"]) if m["role"] == "user")
                    require(prompt.startswith("EX Agent integration "), "Only synthetic smoke tasks are accepted")
                    scenario = prompt.removeprefix("EX Agent integration ")
                    require(scenario in {"success", "denial", "cancel", "disconnect"}, "Unknown fixture scenario")
                    fixture.calls[scenario] += 1
                    number = fixture.calls[scenario]
                    if number == 1:
                        arguments = {"path": scenario + ".md", "title": "EX Agent integration",
                                     "sections": [{"heading": "Result", "body": "Verified through Pilot and Rust."}]}
                        delta = {"role": "assistant", "tool_calls": [{"index": 0, "id": "write-" + scenario,
                                 "type": "function", "function": {"name": "office_write_report", "arguments": json.dumps(arguments)}}]}
                        reason = "tool_calls"
                    else:
                        require(scenario == "success" and number == 2, "Unexpected task replay")
                        require(body["messages"][-1]["role"] == "tool" and "success.md" in body["messages"][-1]["content"],
                                "Real tool result did not return through the model protocol")
                        delta, reason = {"role": "assistant", "content": "The reviewed report is saved."}, "stop"
                    chunks = [
                        {"id": "fixture-" + scenario, "object": "chat.completion.chunk", "choices": [{"index": 0, "delta": delta, "finish_reason": None}]},
                        {"id": "fixture-" + scenario, "object": "chat.completion.chunk", "choices": [{"index": 0, "delta": {}, "finish_reason": reason}]},
                        {"id": "fixture-" + scenario, "object": "chat.completion.chunk", "choices": [],
                         "usage": {"prompt_tokens": 20, "completion_tokens": 10, "total_tokens": 30}},
                    ]
                    response = ("".join("data: " + json.dumps(c) + "\n\n" for c in chunks) + "data: [DONE]\n\n").encode()
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream")
                    self.send_header("Content-Length", str(len(response)))
                    self.end_headers()
                    self.wfile.write(response)
                except Exception as error:
                    fixture.errors.append(str(error))
                    self.close_connection = True

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    @property
    def base_url(self):
        return f"http://127.0.0.1:{self.server.server_port}/v1/"

    def close(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=2)


def exercise(args, evidence, checks):
    def passed(name):
        checks.append(name)
        print("PASS " + name, flush=True)

    with tempfile.TemporaryDirectory(prefix="ex-agent-pilot-") as temporary:
        task = Path(temporary).resolve()
        task.chmod(0o700)
        workspace, host = task / "workspace", task / "host"
        workspace.mkdir(mode=0o700)
        host.mkdir(mode=0o700)
        model = Model()
        engine = host / "engine.toml"
        engine.write_text('default_connection="fixture"\n[connections.fixture]\nprovider="chat_completions"\nmodel="fixture"\n'
                          'unauthenticated=true\n[connections.fixture.http]\nbase_url=' + json.dumps(model.base_url) + '\nallow_insecure_localhost=true\n')
        config = host / "service.toml"
        config.write_text('listen="127.0.0.1:0"\nbearer_token_env="EX_AGENT_SERVICE_TOKEN"\n[engine]\n'
                          'state_dir=' + json.dumps(str(host / "state")) + '\nengine_config=' + json.dumps(str(engine)) + '\n'
                          'allowed_workspaces=[' + json.dumps(str(workspace)) + ']\nallowed_profiles=["office"]\nallowed_connections=["fixture"]\n')
        token = secrets.token_urlsafe(36)
        previous = os.environ.get("EX_AGENT_SERVICE_TOKEN")
        os.environ["EX_AGENT_SERVICE_TOKEN"] = token
        service = None
        pilot = None
        try:
            with (evidence / "service.log").open("wb") as output:
                service = subprocess.Popen([str(args.service_binary), "--config", str(config)], stdout=output, stderr=subprocess.STDOUT)
            endpoint = None
            deadline = time.monotonic() + args.startup_timeout
            while time.monotonic() < deadline:
                log = (evidence / "service.log").read_text(errors="replace")
                require(service.poll() is None, "Rust service exited: " + log)
                match = re.search(r"listening on (127\.0\.0\.1:\d+)", log)
                if match:
                    endpoint = "http://" + match.group(1)
                    break
                time.sleep(.05)
            require(endpoint, "Rust service did not start")
            require(request(endpoint, "/v1/health")[0] == 401, "Service accepted an unauthenticated request")
            properties = ["--execvori.ex-agent.enabled=true", "--execvori.ex-agent.endpoint=" + endpoint + "/",
                          "--execvori.ex-agent.connection=fixture", "--execvori.ex-agent.profile=office",
                          "--execvori.ex-agent.request-timeout-seconds=5", "--execvori.ex-agent.run-timeout-seconds=90"]
            jar = M2.packaged_jars(M2.project_version())["server"]
            pilot = M2.ConfiguredServer(args.java, jar, host / "pilot.db", evidence / "pilot.log", args.startup_timeout, properties)
            base = pilot.start()
            runtime = next(r for r in successful(base, "/api/v1/runtimes/status") if r["id"] == "ex-agent-api")
            require(runtime["available"], "EX Agent runtime is not configured")
            project = successful(base, "/api/v1/projects", {"name": "EX Agent API acceptance", "workspace": str(workspace)})
            session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "ex-agent-api"})
            require(request(base, "/api/v1/runs", {"sessionId": session["id"], "prompt": "EX Agent integration success"})[0] == 403,
                    "EX Agent bypassed Pilot's workspace authorization")
            M2.authorize(base, project, workspace)
            passed("packaged runtime registration, bearer authentication and explicit workspace authorization")

            def pending(run):
                M1.wait_state(base, run, {"WAITING_APPROVAL"}, timeout=25)
                result = next(a for a in successful(base, f"/api/v1/runs/{run}/approvals") if a["status"] == "PENDING")
                require("fingerprint" in result["description"] and "office_write_report" in result["description"], "Exact action review was lost")
                checkpoint = successful(base, f"/api/v1/runs/{run}/checkpoint")
                require(checkpoint["pendingOperation"]["kind"] == "exagent", "Service request has no durable Pilot intent")
                return result

            success = M2.start_run(base, session, "EX Agent integration success")
            approval = pending(success)
            require(not (workspace / "success.md").exists(), "Artifact was written before approval")
            if args.browser:
                subprocess.run(["node", str(ROOT / "scripts" / "ex-agent-browser-smoke.mjs"), base,
                                session["id"], success, str(evidence)], check=True, timeout=90)
                passed("actual browser EX Agent selection, complete action review and observed Rust completion")
            else:
                successful(base, f"/api/v1/approvals/{approval['id']}/decision", {"approved": True})
            M1.wait_state(base, success, {"SUCCEEDED"}, timeout=25)
            content = (workspace / "success.md").read_text()
            require(content.startswith("# EX Agent integration\n") and "Verified through Pilot and Rust." in content, "Real report content differs")
            events = M2.all_events(base, success)
            require(any(e["type"] == "TEXT_DELTA" for e in events) and any(e["type"] == "TOOL_UPDATED" for e in events), "Structured events were not translated")
            require(sum(e["payload"]["totalTokens"] for e in events if e["type"] == "MODEL_USAGE") == 60, "Reported model usage was double-counted or lost")
            require(successful(base, f"/api/v1/runs/{success}/checkpoint")["pendingOperation"] is None, "Confirmed service completion did not settle the intent")
            require(successful(base, f"/api/v1/projects/{project['id']}/execution-guard") is None, "Confirmed completion retained a stale guard")
            passed("Java SPI to Rust Runtime exact approval, real Markdown artifact, ordered events and settled execution")

            denied = M2.start_run(base, session, "EX Agent integration denial")
            approval = pending(denied)
            successful(base, f"/api/v1/approvals/{approval['id']}/decision", {"approved": False})
            M1.wait_state(base, denied, {"CANCELED", "FAILED"}, timeout=25)
            require(not (workspace / "denial.md").exists() and model.calls["denial"] == 1, "Denied task executed or replayed")
            passed("denied precise action remains unexecuted across the Java/Rust boundary")

            canceled = M2.start_run(base, session, "EX Agent integration cancel")
            pending(canceled)
            successful(base, f"/api/v1/runs/{canceled}/cancel", {})
            M1.wait_state(base, canceled, {"CANCELED"}, timeout=25)
            require(not (workspace / "cancel.md").exists() and model.calls["cancel"] == 1, "Canceled task executed or replayed")
            require(successful(base, f"/api/v1/runs/{canceled}/checkpoint")["pendingOperation"] is None, "Cancellation did not confirm remote cleanup")
            passed("cancellation waits for Rust cleanup and retires only a confirmed operation")

            disconnected = M2.start_run(base, session, "EX Agent integration disconnect")
            approval = pending(disconnected)
            service.kill()
            service.wait(timeout=10)
            successful(base, f"/api/v1/approvals/{approval['id']}/decision", {"approved": True})
            M1.wait_state(base, disconnected, {"PAUSED"}, timeout=25)
            require(successful(base, f"/api/v1/runs/{disconnected}/checkpoint")["pendingOperation"]["kind"] == "exagent", "Lost acknowledgement discarded its intent")
            guard = successful(base, f"/api/v1/projects/{project['id']}/execution-guard")
            require(guard and guard["runId"] == disconnected, "Disconnected service released the workspace guard")
            require(not (workspace / "disconnect.md").exists() and model.calls["disconnect"] == 1, "Lost request was replayed")
            require(not any(e["type"] == "RUN_FINISHED" for e in M2.all_events(base, disconnected)), "Unconfirmed service emitted terminal success")
            passed("forced Rust service loss preserves Pilot intent and workspace guard without task replay")
            require(not model.errors, "Model fixture errors: " + repr(model.errors))
            require(token not in (evidence / "pilot.log").read_text(errors="replace")
                    and token not in (evidence / "service.log").read_text(errors="replace"), "Service credential entered logs")
        finally:
            if pilot:
                pilot.stop()
            if service and service.poll() is None:
                service.send_signal(signal.SIGINT)
                try:
                    service.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    service.kill()
                    service.wait(timeout=5)
            model.close()
            if previous is None:
                os.environ.pop("EX_AGENT_SERVICE_TOKEN", None)
            else:
                os.environ["EX_AGENT_SERVICE_TOKEN"] = previous


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--service-binary", required=True, type=Path)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=int, default=60)
    parser.add_argument("--browser", action="store_true", help="Approve the real Rust task through installed Playwright Chromium")
    args = parser.parse_args()
    args.service_binary = args.service_binary.resolve(strict=True)
    evidence = ROOT / "target" / "ex-agent-service-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    checks = []
    report = {"kind": "packaged-pilot-rust-service-loopback-model", "realProvider": False,
              "serviceSha256": hashlib.sha256(args.service_binary.read_bytes()).hexdigest(), "passed": checks}
    try:
        exercise(args, evidence, checks)
        report["success"] = True
    except Exception as error:
        report.update(success=False, error=str(error))
        raise
    finally:
        (evidence / "report.json").write_text(json.dumps(report, indent=2))
    print(f"EX Agent integration passed: {len(checks)} groups. Model decisions were fixtures; execution was real.", flush=True)


if __name__ == "__main__":
    main()
