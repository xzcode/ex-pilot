#!/usr/bin/env python3
"""Real packaged Java lifecycle gate; no provider calls. Runs on Linux, Windows and macOS."""

import argparse
import json
import os
from pathlib import Path
import queue
import subprocess
import tempfile
import threading
import time
import urllib.request
from product_metadata import product_version

ROOT = Path(__file__).resolve().parents[1]
PREFIX = "EXECVORI_DESKTOP_READY="
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def request(port, path, body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=data,
                                 headers={"Content-Type": "application/json"})
    with OPENER.open(req, timeout=5) as response:
        return json.load(response)


def start(java, jar, database):
    process = subprocess.Popen([str(java), "-jar", str(jar), "--server.address=127.0.0.1", "--server.port=0",
                                "--execvori.desktop.enabled=true", f"--execvori.database.path={database}",
                                "--spring.main.banner-mode=off", "--logging.level.root=ERROR"],
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                               text=True, encoding="utf-8")
    ready = queue.Queue()

    def drain():
        for line in process.stdout:
            if line.startswith(PREFIX):
                ready.put(json.loads(line[len(PREFIX):]))

    threading.Thread(target=drain, daemon=True).start()
    try:
        data = ready.get(timeout=60)
        assert data["pid"] == process.pid and 0 < data["port"] <= 65535
        return process, data["port"]
    except BaseException:
        stop(process)
        raise


def stop(process):
    if process.stdin:
        process.stdin.close()
    try:
        code = process.wait(timeout=35)
    except subprocess.TimeoutExpired:
        # The isolated smoke calls only the offline stub; never apply this fallback in the app.
        process.terminate()
        process.wait(timeout=5)
        raise AssertionError("Desktop parent EOF did not gracefully stop the owned test server")
    assert code == 0, f"Owned server exited with {code}"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--resources", type=Path, help="Test a staged native bundle with its own Java runtime")
    args = parser.parse_args()
    if args.resources:
        java = args.resources / ("runtime/bin/java.exe" if os.name == "nt" else "runtime/bin/java")
        jar = args.resources / "server/execvori-server.jar"
    else:
        java = "java"
        jar = ROOT / f"execvori-server/target/execvori-server-{product_version()}.jar"
    results = []
    with tempfile.TemporaryDirectory(prefix="execvori-desktop-") as temporary:
        path = Path(temporary)
        database = path / "desktop.db"
        process, port = start(java, jar, database)
        try:
            project = request(port, "/api/v1/projects", {"name": "Desktop smoke", "workspace": str(path)})
            session = request(port, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "stub"})
            run = request(port, "/api/v1/runs", {"sessionId": session["id"], "prompt": "Retain this desktop history", "scenario": "normal"})
            deadline = time.monotonic() + 15
            while time.monotonic() < deadline:
                run = request(port, f"/api/v1/runs/{run['run']['id']}")
                if run["run"]["state"] == "SUCCEEDED":
                    break
                time.sleep(.1)
            assert run["run"]["state"] == "SUCCEEDED", run
            results.append("Owned ephemeral loopback server executes and retains a stub run")
        finally:
            stop(process)
        results.append("Closing the parent pipe gracefully stops the child and releases SQLite ownership")
        process, new_port = start(java, jar, database)
        try:
            retained = request(new_port, f"/api/v1/runs/{run['run']['id']}")
            assert retained["run"]["state"] == "SUCCEEDED"
            events = request(new_port, f"/api/v1/runs/{run['run']['id']}/events")
            assert events["terminal"] and events["events"]
        finally:
            stop(process)
        results.append("Restart reacquires the same database and replays committed terminal history")
    evidence = ROOT / "target/m3-desktop-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    result = {"status": "passed", "realProviderCalled": False, "bundledRuntime": bool(args.resources), "checks": results}
    (evidence / "result.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
