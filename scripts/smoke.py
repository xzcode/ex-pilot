#!/usr/bin/env python3
"""Exercise packaged foundation applications with Python's standard library and Java."""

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
OPENER = build_opener(ProxyHandler({}))  # A local smoke test must never use a remote proxy.


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def request(base_url, path, body=None, headers=None):
    request_headers = {"Accept": "application/json"}
    if body is not None:
        request_headers["Content-Type"] = "application/json"
    request_headers.update(headers or {})
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = Request(base_url + path, data=data, headers=request_headers)
    try:
        response = OPENER.open(req, timeout=5)
    except HTTPError as error:
        response = error
    with response:
        raw = response.read().decode("utf-8")
        return response.status, json.loads(raw) if raw else None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=float, default=45)
    args = parser.parse_args()
    version = ET.parse(ROOT / "pom.xml").getroot().find("{http://maven.apache.org/POM/4.0.0}version").text
    jars = {
        name: ROOT / f"execvori-{name}" / "target" / f"execvori-{name}-{version}.jar"
        for name in ("server", "cli")
    }
    for jar in jars.values():
        require(jar.is_file(), f"Missing {jar}; run ./mvnw -B -ntp clean verify first.")
    evidence = ROOT / "target" / "smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    checks = []

    def passed(name):
        checks.append(name)
        print(f"PASS {name}", flush=True)

    def cli(*arguments, expected_code=0):
        result = subprocess.run(
            [args.java, "-Dfile.encoding=UTF-8", "-jar", str(jars["cli"]), *arguments],
            cwd=ROOT, capture_output=True, timeout=30,
        )
        # Decode in this thread so a bad Windows output encoding is a clear failure.
        stdout = result.stdout.decode("utf-8")
        stderr = result.stderr.decode("utf-8")
        require(result.returncode == expected_code, f"CLI {arguments}: {result.returncode}\n{stdout}\n{stderr}")
        return stdout

    require("EX Pilot" in cli("--help"), "CLI help did not identify EX Pilot")
    require(version in cli("--version"), "CLI version does not match the Maven project")
    require("stub" in cli("runtimes"), "CLI does not list the stub runtime")
    output = cli("demo", "--prompt", "检查 M0 运行接口")
    require("SUCCEEDED" in output and "stub" in output.lower(), "CLI demo did not finish using the stub")
    cli("unknown-command", expected_code=2)
    passed("packaged CLI help, version, runtime discovery, Unicode demo and invalid command")

    log_path = evidence / "server.log"
    server = None
    database_directory = tempfile.TemporaryDirectory(prefix="execvori-foundation-")
    try:
        with log_path.open("w", encoding="utf-8") as log:
            server = subprocess.Popen(
                [args.java, "-Dfile.encoding=UTF-8", "-jar", str(jars["server"]),
                 "--server.address=127.0.0.1", "--server.port=0",
                 "--execvori.database.path=" + str(Path(database_directory.name) / "control.db")],
                cwd=ROOT, stdout=log, stderr=subprocess.STDOUT,
            )
            deadline = time.monotonic() + args.startup_timeout
            base_url = None
            while time.monotonic() < deadline:
                content = log_path.read_text(encoding="utf-8", errors="replace")
                require(server.poll() is None, f"Server exited during startup:\n{content}")
                match = re.search(r"Netty started on port (\d+)", content)
                if match:
                    base_url = f"http://127.0.0.1:{match.group(1)}"
                    try:
                        status, health = request(base_url, "/actuator/health")
                        if status == 200 and health.get("status") == "UP":
                            break
                    except (URLError, TimeoutError):
                        pass
                time.sleep(0.2)
            else:
                raise AssertionError(f"Server was not ready within {args.startup_timeout}s:\n{log_path.read_text()}")
            passed("packaged WebFlux server starts on an ephemeral loopback port; health UP")

            status, system = request(base_url, "/api/v1/system")
            require(status == 200 and system.get("milestone") in {"M1", "M2", "M3 candidate", "M4 implementation candidate", "M5 implementation candidate", "M6 implementation candidate", "M7 implementation candidate", "M8 implementation candidate", "M9 implementation candidate", "M10 implementation candidate", "M11 implementation candidate", "M12 implementation candidate", "M14 implementation candidate", "M15 implementation candidate", "M16 implementation candidate", "M17 implementation candidate"}, f"Unexpected system response: {system}")
            require(system.get("storageMode") == "SQLITE", f"Server must identify persistent storage: {system}")
            require(system.get("externalRuntimesAvailable") is False, f"Default configuration must not enable external adapters: {system}")
            status, runtimes = request(base_url, "/api/v1/runtimes")
            require(status == 200 and len(runtimes) == 1 and runtimes[0]["id"] == "stub", f"Unexpected runtimes: {runtimes}")
            passed("system capability report and stub runtime discovery")

            status, demo = request(base_url, "/api/v1/demo/run", {"prompt": "检查 M0 运行接口"})
            require(status == 200, f"Demo failed: {status} {demo}")
            require(demo["runtimeId"] == "stub" and demo["run"]["state"] == "SUCCEEDED", f"Unexpected demo result: {demo}")
            events = demo["events"]
            require(len(events) >= 3, f"Missing lifecycle events: {events}")
            require([event["sequence"] for event in events] == list(range(1, len(events) + 1)), "Event sequence must be gap-free and ordered")
            require(all(event["runId"] == demo["run"]["id"] for event in events), "Events must belong to the returned run")
            require(len({event["eventId"] for event in events}) == len(events), "Duplicate event IDs")
            require(events[-1]["type"] == "RUN_FINISHED", "Missing terminal event")
            passed("HTTP demo completes with consistent run ID, unique event IDs and ordered events")

            status, _ = request(base_url, "/api/v1/demo/run", {"prompt": "  "})
            require(status == 400, f"Blank input should return 400, got {status}")
            status, _ = request(base_url, "/api/v1/demo/run", {"prompt": "demo"}, {"Origin": "https://example.invalid"})
            require(status == 403, f"Untrusted browser origin should return 403, got {status}")
            status, _ = request(base_url, "/api/v1/does-not-exist")
            require(status == 404, f"Unknown route should return 404, got {status}")
            passed("blank prompt rejected; browser origin rejected; unknown route returns 404")
    finally:
        if server is not None and server.poll() is None:
            server.terminate()
            try:
                server.wait(timeout=10)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait(timeout=5)
        database_directory.cleanup()

    result = {"status": "PASSED", "version": version, "checks": checks}
    (evidence / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Foundation smoke passed ({len(checks)} groups); evidence: target/smoke/result.json")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, OSError, subprocess.SubprocessError, ValueError) as error:
        print(f"Foundation smoke FAILED: {error}", file=sys.stderr)
        sys.exit(1)
