#!/usr/bin/env python3
"""Packaged M2 protocol SIMULATION; never contacts an AI provider or proves real Codex execution."""

import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from urllib.error import URLError
from urllib.request import Request
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parent.parent
_SPEC = importlib.util.spec_from_file_location("execvori_m1_smoke", ROOT / "scripts" / "m1-smoke.py")
M1 = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(M1)
require = M1.require
request = M1.request
successful = M1.successful
wait_state = M1.wait_state


def project_version():
    return ET.parse(ROOT / "pom.xml").getroot().find("{http://maven.apache.org/POM/4.0.0}version").text


def packaged_jars(version):
    jars = {name: ROOT / f"execvori-{name}" / "target" / f"execvori-{name}-{version}.jar" for name in ("server", "cli")}
    for jar in jars.values():
        require(jar.is_file(), f"Missing {jar}; run ./mvnw -B -ntp clean verify first.")
    return jars


class ConfiguredServer(M1.Server):
    def __init__(self, java, jar, database, log_path, startup_timeout, properties):
        super().__init__(java, jar, database, log_path, startup_timeout)
        self.properties = properties

    def start(self):
        with self.log_path.open("wb") as log:
            self.process = subprocess.Popen(
                [self.java, "-Dfile.encoding=UTF-8", "-jar", str(self.jar),
                 "--server.address=127.0.0.1", "--server.port=0",
                 f"--execvori.database.path={self.database}", *self.properties],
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


def command(arguments, cwd=None, expected=0, timeout=30):
    result = subprocess.run([str(value) for value in arguments], cwd=cwd, capture_output=True, timeout=timeout)
    stdout, stderr = result.stdout.decode("utf-8"), result.stderr.decode("utf-8")
    require(result.returncode == expected, f"Command returned {result.returncode}, expected {expected}: {arguments}\n{stdout}\n{stderr}")
    return {"command": [str(value) for value in arguments], "exitCode": result.returncode,
            "stdout": stdout, "stderr": stderr}


def git(workspace, *arguments):
    return command(["git", "-C", workspace, *arguments])["stdout"]


def initialize_repository(workspace, files):
    workspace.mkdir(parents=True)
    for name, text in files.items():
        target = workspace / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8", newline="\n")
    git(workspace, "init", "--quiet", "--initial-branch=master", "--template=")
    git(workspace, "add", ".")
    hooks = workspace / ".git" / "acceptance-no-hooks"
    hooks.mkdir()
    git(workspace, "-c", "user.name=Execvori Smoke", "-c", "user.email=smoke@example.invalid",
        "-c", "commit.gpgsign=false", "-c", f"core.hooksPath={hooks}",
        "commit", "--quiet", "-m", "Initialize disposable acceptance repository")
    return git(workspace, "rev-parse", "HEAD").strip()


def create_project_session(base, workspace, name):
    project = successful(base, "/api/v1/projects", {"name": name, "workspace": str(workspace)})
    require(project["workspace"] == str(workspace), "Project workspace must round-trip as an absolute path string")
    session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "codex"})
    return project, session


def authorize(base, project, workspace):
    grant = successful(base, f"/api/v1/projects/{project['id']}/execution-authorization",
                       {"workspace": str(workspace), "authorized": True})
    require(grant["authorized"] is True, f"Workspace was not authorized: {grant}")
    return grant


def start_run(base, session, prompt):
    return successful(base, "/api/v1/runs", {"sessionId": session["id"], "prompt": prompt, "scenario": "normal"})["run"]["id"]


def all_events(base, run_id):
    rows, after = [], 0
    for _ in range(100):
        page = successful(base, f"/api/v1/runs/{run_id}/events?after={after}&limit=1000")
        batch = page["events"]
        rows.extend(batch)
        if not batch or batch[-1]["sequence"] >= page["lastSequence"]:
            break
        after = batch[-1]["sequence"]
    else:
        raise AssertionError("Acceptance event log exceeded its page bound")
    require([row["sequence"] for row in rows] == list(range(1, len(rows) + 1)), "Canonical event sequence is not contiguous")
    require(len({row["eventId"] for row in rows}) == len(rows), "Duplicate event IDs")
    return rows


def wait_runtime_started(base, run_id, timeout=30):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        for event in all_events(base, run_id):
            if event["type"] == "RUNTIME_STARTED":
                process_id = int(event["payload"]["processId"])
                require(process_id > 0, "Runtime process ID is invalid")
                return event["payload"]
        run = successful(base, f"/api/v1/runs/{run_id}")
        require(run["run"]["state"] not in M1.TERMINAL, f"Provider finished before startup evidence: {run}")
        time.sleep(0.1)
    raise AssertionError("No runtime-start event before the deadline")


def process_alive(pid):
    if os.name == "nt":
        import ctypes
        from ctypes import wintypes
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
        kernel.OpenProcess.restype = wintypes.HANDLE
        kernel.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
        kernel.CloseHandle.argtypes = [wintypes.HANDLE]
        handle = kernel.OpenProcess(0x1000, False, pid)
        if not handle:
            return False
        try:
            status = wintypes.DWORD()
            require(kernel.GetExitCodeProcess(handle, ctypes.byref(status)), "Could not query owned process state")
            return status.value == 259
        finally:
            kernel.CloseHandle(handle)
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False


def await_process_exit(pid, timeout=10):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if not process_alive(pid):
            return
        time.sleep(0.1)
    raise AssertionError(f"Owned provider process {pid} survived terminal cleanup")


def terminate_owned_process(pid):
    require(process_alive(pid), "Cannot inject process failure after the provider has already exited")
    if os.name == "nt":
        import ctypes
        from ctypes import wintypes
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
        kernel.OpenProcess.restype = wintypes.HANDLE
        kernel.TerminateProcess.argtypes = [wintypes.HANDLE, wintypes.UINT]
        kernel.CloseHandle.argtypes = [wintypes.HANDLE]
        handle = kernel.OpenProcess(0x0001, False, pid)
        require(bool(handle), "Could not open the owned provider process for failure injection")
        try:
            require(kernel.TerminateProcess(handle, 23), "Could not terminate the owned provider process")
        finally:
            kernel.CloseHandle(handle)
    else:
        os.kill(pid, signal.SIGKILL)


def drive_approvals(base, run_id, approved=True, timeout=30):
    deadline = time.monotonic() + timeout
    decided = set()
    while time.monotonic() < deadline:
        for approval in successful(base, f"/api/v1/runs/{run_id}/approvals"):
            if approval["status"] == "PENDING" and approval["id"] not in decided:
                successful(base, f"/api/v1/approvals/{approval['id']}/decision", {"approved": approved})
                decided.add(approval["id"])
        current = successful(base, f"/api/v1/runs/{run_id}")
        if current["run"]["state"] in M1.TERMINAL:
            return current, decided
        time.sleep(0.1)
    raise AssertionError(f"Approval-driven run {run_id} did not complete before its deadline")


def artifact_content(base, run_id, artifact_id):
    req = Request(f"{base}/api/v1/runs/{run_id}/artifacts/{artifact_id}/content", headers={"Accept": "text/plain"})
    with M1.OPENER.open(req, timeout=5) as response:
        require(response.status == 200, "Artifact content request failed")
        return response.read()


def inspect_artifacts(base, run_id):
    records = successful(base, f"/api/v1/runs/{run_id}/artifacts")
    require(records, "Provider run retained no artifacts")
    inspected = []
    for record in records:
        content = artifact_content(base, run_id, record["id"])
        require(len(content) == record["byteCount"], "Artifact byte count differs from content")
        require(hashlib.sha256(content).hexdigest() == record["sha256"], "Artifact content checksum differs from metadata")
        require(bool(record["provenance"]), "Artifact has no provenance label")
        inspected.append({"metadata": record, "content": content.decode("utf-8")})
    return inspected


def run_fixture(args, jars, evidence, checks):
    def passed(label):
        checks.append(label)
        print("PASS SIMULATION " + label, flush=True)

    with tempfile.TemporaryDirectory(prefix="execvori-m2-fixture-") as temporary:
        workspace = Path(temporary) / "workspace"
        initialize_repository(workspace, {"fixture-output.txt": "before fixture\n", ".gitignore": "__pycache__/\n"})
        server = ConfiguredServer(args.java, jars["server"], Path(temporary) / "state.db", evidence / "server.log",
                                  args.startup_timeout, ["--execvori.codex.enabled=true",
                                      f"--execvori.codex.executable={sys.executable}",
                                      f"--execvori.codex.arguments[0]={ROOT / 'scripts' / 'fixtures' / 'codex_app_server.py'}",
                                      "--execvori.codex.run-timeout-seconds=60"])
        try:
            base = server.start()
            system = successful(base, "/api/v1/system")
            require(system["milestone"] in {"M2", "M3 candidate", "M4 implementation candidate", "M5 implementation candidate", "M6 implementation candidate", "M7 implementation candidate", "M8 implementation candidate", "M9 implementation candidate", "M10 implementation candidate", "M11 implementation candidate", "M12 implementation candidate", "M14 implementation candidate", "M15 implementation candidate", "M16 implementation candidate", "M17 implementation candidate"}, f"Wrong milestone: {system}")
            statuses = successful(base, "/api/v1/runtimes/status")
            codex = next((entry for entry in statuses if entry["id"] == "codex"), None)
            require(codex and codex["available"] is True and "fixture" in codex["version"].lower(),
                    f"Fixture discovery is not explicit: {statuses}")
            cli = [args.java, "-Dfile.encoding=UTF-8", "-jar", jars["cli"], "--server", base]
            require(json.loads(command([*cli, "runtimes", "status"])["stdout"]) == statuses,
                    "Packaged CLI runtime discovery differs from the API")
            project, session = create_project_session(base, workspace, "Protocol fixture — not a real provider")
            status, denied = request(base, "/api/v1/runs", {"sessionId": session["id"], "prompt": "[fixture:success]", "scenario": "normal"})
            require(status == 403 and denied.get("code") == "WORKSPACE_NOT_AUTHORIZED", f"Ungranted workspace was accepted: {status} {denied}")
            require(successful(base, f"/api/v1/runs?sessionId={session['id']}") == [], "Denied execution created a run")
            authorize(base, project, workspace)
            passed("runtime discovery and explicit workspace authorization")

            run_id = start_run(base, session, "[fixture:approval] Validate an in-workspace file approval with a string request ID.")
            done, decisions = drive_approvals(base, run_id, timeout=40)
            require(done["run"]["state"] == "SUCCEEDED" and len(decisions) == 1, f"Correlated file approval did not succeed: {done} {decisions}")
            retained = all_events(base, run_id)
            require(any(event["type"] == "RUNTIME_STARTED" for event in retained), "No provider process startup evidence")
            require(any(event["type"] == "TOOL_UPDATED" for event in retained), "No structured tool evidence")
            artifacts = inspect_artifacts(base, run_id)
            listed = json.loads(command([*cli, "runs", "artifacts", run_id])["stdout"])
            require(listed == [entry["metadata"] for entry in artifacts], "Packaged CLI artifact metadata differs from the API")
            first_artifact = artifacts[0]
            streamed = command([*cli, "runs", "artifact", run_id, first_artifact["metadata"]["id"]])["stdout"]
            require(streamed == first_artifact["content"], "CLI artifact content was changed or gained an extra newline")
            require(any("SIMULATED" in item["content"] or "diff --git" in item["content"] for item in artifacts), "Fixture evidence was not retained")
            require((workspace / "fixture-output.txt").read_text() == "after simulated fixture\n", "Controlled fixture edit was lost")
            (evidence / "events.json").write_text(json.dumps(retained, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            (evidence / "artifacts.json").write_text(json.dumps(artifacts, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            passed("validated file approval correlation, structured tools and checksum-verified API/CLI artifacts")

            denial_id = start_run(base, session, "[fixture:deny] Reject the simulated provider request.")
            denied_run, denials = drive_approvals(base, denial_id, approved=False)
            require(denials and denied_run["run"]["state"] == "FAILED", f"Approval denial did not fail the provider run: {denied_run}")
            command_denial_id = start_run(base, session, "[fixture:command-deny] Request a command escalation that must be declined.")
            wait_state(base, command_denial_id, {"FAILED"})
            require(successful(base, f"/api/v1/runs/{command_denial_id}/approvals") == [],
                    "Unsafe command escalation was exposed as an approvable request")
            passed("file denial fails the run and command escalation is declined without a user approval grant")

            cancel_id = start_run(base, session, "[fixture:wait]")
            started = wait_runtime_started(base, cancel_id)
            response = successful(base, f"/api/v1/runs/{cancel_id}/cancel", method="POST")
            require(response.get("cancellationRequestedAt") is not None or response["run"]["state"] == "CANCELED",
                    "Cancellation request was not recorded")
            wait_state(base, cancel_id, {"CANCELED"})
            await_process_exit(int(started["processId"]))
            passed("cancellation reaches terminal state after owned process cleanup")

            failure_id = start_run(base, session, "[fixture:process-fail]")
            wait_state(base, failure_id, {"FAILED"})
            require(all_events(base, failure_id)[-1]["type"] == "RUN_FINISHED", "Process failure lacks terminal evidence")
            passed("unexpected protocol-process exit is persisted as failure")

            interrupted_id = start_run(base, session, "[fixture:wait] Hold a guarded attempt across controller process loss.")
            interrupted_start = wait_runtime_started(base, interrupted_id)
            guard = successful(base, f"/api/v1/projects/{project['id']}/execution-guard")
            require(guard and guard["runId"] == interrupted_id, "Executing workspace has no durable ownership guard")
            old_event_ids = [entry["eventId"] for entry in all_events(base, interrupted_id)]
            # Kill only the Popen handle created above. The controlled peer exits on pipe EOF;
            # unlike a real detached tool, it has no independent work to adopt or terminate.
            server.stop(force=True)
            await_process_exit(int(interrupted_start["processId"]), timeout=15)
            server.log_path = evidence / "restart-server.log"
            base = server.start()
            cli = [args.java, "-Dfile.encoding=UTF-8", "-jar", jars["cli"], "--server", base]
            wait_state(base, interrupted_id, {"PAUSED"})
            retained_guard = successful(base, f"/api/v1/projects/{project['id']}/execution-guard")
            require(retained_guard == guard, "Restart silently cleared or rewrote the execution guard")
            status, _ = request(base, f"/api/v1/runs/{interrupted_id}/retry", method="POST")
            require(status == 403, "Retry was allowed before the interrupted workspace was reconciled")
            status, _ = request(base, f"/api/v1/runs/{interrupted_id}/cancel", method="POST")
            require(status == 409, "Cancel bypassed the unresolved workspace guard")
            guard_cli = json.loads(command([*cli, "projects", "guard", project["id"]])["stdout"])
            require(guard_cli == retained_guard, "Packaged CLI guard evidence differs from the API")
            receipt = json.loads(command([*cli, "projects", "reconcile", project["id"], "--run", interrupted_id,
                                          "--confirm-stopped"])["stdout"])
            require(receipt["runId"] == interrupted_id, "Reconciliation did not identify the stopped guarded attempt")
            require(successful(base, f"/api/v1/projects/{project['id']}/execution-guard") is None,
                    "Confirmed reconciliation left the old guard in place")
            recovered_events = all_events(base, interrupted_id)
            require([entry["eventId"] for entry in recovered_events[:len(old_event_ids)]] == old_event_ids,
                    "Guard recovery altered prior event identities")
            require(any(entry["type"] == "STATE_CHANGED" and entry["payload"]["current"] == "PAUSED"
                        for entry in recovered_events), "Guard recovery has no persisted pause event")
            successful(base, f"/api/v1/runs/{interrupted_id}/cancel", method="POST")
            wait_state(base, interrupted_id, {"CANCELED"})
            resumed_id = start_run(base, session, "[fixture:success] Execute a new attempt after explicit reconciliation.")
            wait_state(base, resumed_id, {"SUCCEEDED"})
            (evidence / "crash-guard.json").write_text(json.dumps({"before": guard, "afterRestart": retained_guard,
                "reconciled": receipt, "events": recovered_events}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            passed("hard-kill recovery retains the workspace guard until stopped-process confirmation and explicit reconciliation")

            revoked = successful(base, f"/api/v1/projects/{project['id']}/execution-authorization/revoke", method="POST")
            require(revoked["authorized"] is False, "Workspace grant was not revoked")
            status, _ = request(base, "/api/v1/runs", {"sessionId": session["id"], "prompt": "[fixture:success]", "scenario": "normal"})
            require(status == 403, "Revoked workspace was allowed to execute")
            passed("revocation blocks subsequent provider execution")
        finally:
            server.stop()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=float, default=45)
    args = parser.parse_args()
    version = project_version()
    jars = packaged_jars(version)
    evidence = ROOT / "target" / "m2-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    checks = []
    outcome = {"status": "FAILED", "mode": "SIMULATED_PROTOCOL", "realProviderCalled": False, "version": version, "checks": checks}
    try:
        run_fixture(args, jars, evidence, checks)
        outcome["status"] = "PASSED"
    except Exception as error:
        outcome["error"] = str(error)
        raise
    finally:
        (evidence / "result.json").write_text(json.dumps(outcome, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"M2 protocol SIMULATION passed ({len(checks)} groups); no real-provider gate was attempted.")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, OSError, subprocess.SubprocessError, ValueError, KeyError) as error:
        print(f"M2 protocol SIMULATION FAILED: {error}", file=sys.stderr)
        sys.exit(1)
