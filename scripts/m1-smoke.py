#!/usr/bin/env python3
"""Exercise packaged M1 persistence, approvals, replay and crash recovery on a temporary DB."""

import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.request import ProxyHandler, Request, build_opener
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parent.parent
OPENER = build_opener(ProxyHandler({}))
TERMINAL = {"SUCCEEDED", "FAILED", "CANCELED"}


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def request(base_url, path, body=None, method=None, headers=None, timeout=5):
    request_headers = {"Accept": "application/json"}
    if body is not None:
        request_headers["Content-Type"] = "application/json"
    request_headers.update(headers or {})
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = Request(base_url + path, data=data, headers=request_headers, method=method)
    try:
        response = OPENER.open(req, timeout=timeout)
    except HTTPError as error:
        response = error
    with response:
        raw = response.read().decode("utf-8")
        return response.status, json.loads(raw) if raw else None


def successful(base_url, path, body=None, method=None, timeout=5):
    status, result = request(base_url, path, body, method, timeout=timeout)
    require(200 <= status < 300, f"{method or ('POST' if body is not None else 'GET')} {path}: {status} {result}")
    return result


def wait_state(base_url, run_id, expected, timeout=20):
    deadline = time.monotonic() + timeout
    latest = None
    while time.monotonic() < deadline:
        latest = successful(base_url, f"/api/v1/runs/{run_id}")
        state = latest["run"]["state"]
        if state in expected:
            return latest
        require(state not in TERMINAL, f"Run {run_id} unexpectedly finished {state}; wanted {expected}")
        time.sleep(0.1)
    raise AssertionError(f"Run {run_id} did not reach {expected}: {latest}")


def events(base_url, run_id):
    page = successful(base_url, f"/api/v1/runs/{run_id}/events?after=0&limit=100")
    entries = page["events"]
    require(entries, f"Run {run_id} has no durable events")
    require(len(entries) < 100, "Fixture exceeded smoke event page size; implement pagination before expanding it")
    require([entry["sequence"] for entry in entries] == list(range(1, len(entries) + 1)), "Durable sequences are not contiguous")
    require(len({entry["eventId"] for entry in entries}) == len(entries), "Duplicate durable event IDs")
    require(all(entry["runId"] == run_id for entry in entries), "Events are assigned to the wrong run")
    require(page["lastSequence"] == entries[-1]["sequence"], "Event page cursor does not describe the retained log")
    return page


def sse_replay(base_url, run_id, after, last_event_id=None):
    headers = {"Accept": "text/event-stream"}
    if last_event_id is not None:
        headers["Last-Event-ID"] = str(last_event_id)
    req = Request(f"{base_url}/api/v1/runs/{run_id}/events/stream?after={after}", headers=headers)
    received = []
    deadline = time.monotonic() + 10
    with OPENER.open(req, timeout=5) as response:
        require(response.status == 200, "SSE endpoint did not return 200")
        require("text/event-stream" in response.headers.get("Content-Type", ""), "SSE response has wrong content type")
        fields = {}
        data_lines = []
        while True:
            require(time.monotonic() < deadline, "Terminal SSE stream did not finish")
            raw = response.readline()
            if not raw:
                require(not data_lines, "SSE ended in an incomplete event")
                break
            line = raw.decode("utf-8").rstrip("\r\n")
            if not line:
                if data_lines:
                    payload = json.loads("\n".join(data_lines))
                    require(int(fields["id"]) == payload["sequence"], "SSE ID differs from durable sequence")
                    require(fields["event"] == payload["type"], "SSE event name differs from payload type")
                    received.append(payload)
                fields = {}
                data_lines = []
                continue
            if line.startswith(":"):
                continue
            key, _, value = line.partition(":")
            value = value[1:] if value.startswith(" ") else value
            if key == "data":
                data_lines.append(value)
            else:
                fields[key] = value
    return received


class Server:
    def __init__(self, java, jar, database, log_path, startup_timeout):
        self.java, self.jar, self.database = java, jar, database
        self.log_path, self.startup_timeout = log_path, startup_timeout
        self.process = None
        self.base_url = None

    def start(self):
        with self.log_path.open("wb") as log:
            self.process = subprocess.Popen(
                [self.java, "-Dfile.encoding=UTF-8", "-jar", str(self.jar),
                 "--server.address=127.0.0.1", "--server.port=0",
                 f"--execvori.database.path={self.database}"],
                cwd=ROOT, stdout=log, stderr=subprocess.STDOUT,
            )
        deadline = time.monotonic() + self.startup_timeout
        while time.monotonic() < deadline:
            content = self.log_path.read_text(encoding="utf-8", errors="replace")
            require(self.process.poll() is None, f"Server exited during startup:\n{content}")
            match = re.search(r"Netty started on port (\d+)", content)
            if match:
                self.base_url = f"http://127.0.0.1:{match.group(1)}"
                try:
                    status, health = request(self.base_url, "/actuator/health")
                    if status == 200 and health.get("status") == "UP":
                        return self.base_url
                except (URLError, TimeoutError):
                    pass
            time.sleep(0.2)
        raise AssertionError(f"Server not ready within {self.startup_timeout}s:\n{self.log_path.read_text(errors='replace')}")

    def stop(self, force=False):
        if self.process is None or self.process.poll() is not None:
            return
        if force:
            self.process.kill()
        else:
            self.process.terminate()
        try:
            self.process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait(timeout=5)


def exercise(args, jars, evidence, checks):
    def passed(name):
        checks.append(name)
        print(f"PASS {name}", flush=True)

    def cli(base_url, *arguments):
        result = subprocess.run(
            [args.java, "-Dfile.encoding=UTF-8", "-jar", str(jars["cli"]),
             "--server", base_url, *arguments],
            cwd=ROOT, capture_output=True, timeout=30,
        )
        stdout, stderr = result.stdout.decode("utf-8"), result.stderr.decode("utf-8")
        require(result.returncode == 0, f"CLI {arguments}: {result.returncode}\n{stdout}\n{stderr}")
        return json.loads(stdout)

    with tempfile.TemporaryDirectory(prefix="execvori-m1-") as temporary:
        workspace = Path(temporary) / "workspace"
        workspace.mkdir()
        database = Path(temporary) / "state" / "execvori.db"
        servers = []
        try:
            first = Server(args.java, jars["server"], database, evidence / "server-first.log", args.startup_timeout)
            servers.append(first)
            base = first.start()
            system = successful(base, "/api/v1/system")
            require(system["milestone"] in {"M1", "M2", "M3 candidate", "M4 implementation candidate", "M5 implementation candidate", "M6 implementation candidate", "M7 implementation candidate", "M8 implementation candidate", "M9 implementation candidate", "M10 implementation candidate", "M11 implementation candidate", "M12 implementation candidate", "M14 implementation candidate", "M15 implementation candidate", "M16 implementation candidate", "M17 implementation candidate"} and system["storageMode"] == "SQLITE", f"Wrong persistent system status: {system}")
            require(system["externalRuntimesAvailable"] is False, "Fixture must not advertise real providers")
            project = successful(base, "/api/v1/projects", {"name": "M1 smoke 项目", "workspace": str(workspace)})
            session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "stub"})
            session_id = session["id"]

            def start_run(scenario="normal", sid=session_id):
                result = successful(base, "/api/v1/runs", {
                    "sessionId": sid, "prompt": "验证持久化执行接口", "scenario": scenario,
                })
                return result["run"]["id"]

            normal_id = start_run()
            wait_state(base, normal_id, {"SUCCEEDED"})
            normal_page = events(base, normal_id)
            require(normal_page["terminal"] is True, "Completed event log must be marked terminal")
            require(database.is_file(), "Configured temporary SQLite DB was not created")
            projects = cli(base, "projects", "list")
            require(any(item["id"] == project["id"] for item in projects), "CLI cannot see persisted project")
            shown = cli(base, "runs", "show", normal_id)
            require(shown["run"]["state"] == "SUCCEEDED", "CLI cannot read persisted run")
            passed("SQLite project/session/run creation and persistent CLI reads")

            retained = normal_page["events"]
            require(len(retained) >= 3, "Normal fixture did not exercise several event types")
            replay = sse_replay(base, normal_id, after=1)
            require(replay == [item for item in retained if item["sequence"] > 1], "SSE replay differs from persisted log")
            resumed = sse_replay(base, normal_id, after=1, last_event_id=2)
            require(resumed == [item for item in retained if item["sequence"] > 2], "Last-Event-ID did not advance the replay cursor")
            require(sse_replay(base, normal_id, after=normal_page["lastSequence"]) == [], "Terminal reconnect duplicated events")
            passed("SSE replay and Last-Event-ID reconnect return exactly the retained events")

            approved_id = start_run("approval")
            wait_state(base, approved_id, {"WAITING_APPROVAL"})
            pending = successful(base, f"/api/v1/runs/{approved_id}/approvals")
            require(len(pending) == 1 and pending[0]["status"] == "PENDING", f"Missing pending approval: {pending}")
            successful(base, f"/api/v1/approvals/{pending[0]['id']}/decision", {"approved": True})
            wait_state(base, approved_id, {"SUCCEEDED"})
            resolved = successful(base, f"/api/v1/runs/{approved_id}/approvals")
            require(resolved[0]["status"] == "APPROVED", "Approval decision was not persisted")
            status, _ = request(base, f"/api/v1/approvals/{pending[0]['id']}/decision", {"approved": False})
            require(status == 409, f"A second decision should conflict, got {status}")
            passed("Approval pause, persisted decision, continuation and conflicting-decision rejection")

            canceled_id = start_run("wait")
            wait_state(base, canceled_id, {"RUNNING"})
            successful(base, f"/api/v1/runs/{canceled_id}/cancel", method="POST")
            wait_state(base, canceled_id, {"CANCELED"})
            require(events(base, canceled_id)["terminal"] is True, "Canceled run did not retain terminal events")
            passed("Cancellation reaches a durable terminal state")

            interrupted_id = start_run("wait")
            wait_state(base, interrupted_id, {"RUNNING"})
            interrupted_before = events(base, interrupted_id)["events"]
            second_session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "stub"})
            interrupted_approval_id = start_run("approval", second_session["id"])
            wait_state(base, interrupted_approval_id, {"WAITING_APPROVAL"})
            interrupted_pending = successful(base, f"/api/v1/runs/{interrupted_approval_id}/approvals")
            require(len(interrupted_pending) == 1 and interrupted_pending[0]["status"] == "PENDING", "Crash fixture lacks pending approval")
            approval_before = events(base, interrupted_approval_id)["events"]

            first.stop(force=True)
            second = Server(args.java, jars["server"], database, evidence / "server-restarted.log", args.startup_timeout)
            servers.append(second)
            base = second.start()
            wait_state(base, interrupted_id, {"PAUSED"})
            wait_state(base, interrupted_approval_id, {"PAUSED"})
            for run_id, before in ((interrupted_id, interrupted_before), (interrupted_approval_id, approval_before)):
                page = events(base, run_id)
                require(page["events"][:len(before)] == before, "Recovery replaced previously committed events")
                require(len(page["events"]) > len(before), "Recovery did not append an event")
                recovered = page["events"][-1]
                require(recovered["type"] == "STATE_CHANGED" and recovered["payload"]["current"] == "PAUSED",
                        f"Recovery did not record a transition to PAUSED: {recovered}")
                require(page["terminal"] is False, "Paused recovery state must not be reported as terminal")
            expired = successful(base, f"/api/v1/runs/{interrupted_approval_id}/approvals")
            require(expired[0]["id"] == interrupted_pending[0]["id"] and expired[0]["status"] == "EXPIRED",
                    f"Restart did not expire stale pending approval: {expired}")
            require(expired[0]["resolvedAt"] is not None, "Expired approval lacks a resolution timestamp")
            for run_id, state in ((normal_id, "SUCCEEDED"), (approved_id, "SUCCEEDED"), (canceled_id, "CANCELED")):
                wait_state(base, run_id, {state})
            require(events(base, normal_id)["events"] == retained, "Restart mutated a completed event log")
            persisted_sessions = successful(base, f"/api/v1/sessions?projectId={project['id']}")
            require({session_id, second_session["id"]}.issubset({item["id"] for item in persisted_sessions}),
                    "Restart lost a persisted session")
            passed("Hard crash preserves committed history, pauses interrupted runs and expires stale approvals")

            retried = successful(base, f"/api/v1/runs/{interrupted_id}/retry", method="POST")
            retry_id = retried["run"]["id"]
            require(retry_id != interrupted_id and retried["previousRunId"] == interrupted_id,
                    f"Retry did not create a linked new attempt: {retried}")
            wait_state(base, retry_id, {"RUNNING"})
            successful(base, f"/api/v1/runs/{retry_id}/cancel", method="POST")
            wait_state(base, retry_id, {"CANCELED"})
            wait_state(base, interrupted_id, {"PAUSED"})
            successful(base, f"/api/v1/runs/{interrupted_id}/cancel", method="POST")
            wait_state(base, interrupted_id, {"CANCELED"})
            successful(base, f"/api/v1/runs/{interrupted_approval_id}/cancel", method="POST")
            wait_state(base, interrupted_approval_id, {"CANCELED"})
            passed("Explicit retry creates a new linked attempt; paused originals remain independently cancelable")
        finally:
            for server in reversed(servers):
                server.stop()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=float, default=45)
    args = parser.parse_args()
    version = ET.parse(ROOT / "pom.xml").getroot().find("{http://maven.apache.org/POM/4.0.0}version").text
    jars = {name: ROOT / f"execvori-{name}" / "target" / f"execvori-{name}-{version}.jar" for name in ("server", "cli")}
    for jar in jars.values():
        require(jar.is_file(), f"Missing {jar}; build with ./mvnw -B -ntp clean verify first.")
    evidence = ROOT / "target" / "m1-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    checks = []
    result = {"status": "FAILED", "version": version, "checks": checks}
    try:
        exercise(args, jars, evidence, checks)
        result["status"] = "PASSED"
    except Exception as error:
        result["error"] = str(error)
        raise
    finally:
        (evidence / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"M1 smoke passed ({len(checks)} groups); evidence: target/m1-smoke/result.json")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, OSError, subprocess.SubprocessError, ValueError, KeyError) as error:
        print(f"M1 smoke FAILED: {error}", file=sys.stderr)
        sys.exit(1)
