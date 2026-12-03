#!/usr/bin/env python3
"""Actual packaged M11 data-protection and product gate. No live provider/account calls."""
import argparse
from contextlib import closing
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import time
import uuid

from product_metadata import check_versions, cli_information, jar_information

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("m11_existing_http", ROOT / "scripts/m1-smoke.py")
M1 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M1)
require, successful = M1.require, M1.successful


def digest(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def data_dump(path):
    with closing(sqlite3.connect(Path(path).resolve().as_uri() + "?mode=ro", uri=True)) as connection:
        return "\n".join(connection.iterdump())


class Server:
    def __init__(self, java, jar, database, log, timeout):
        self.java, self.jar, self.database, self.log, self.timeout = java, jar, database, log, timeout
        self.process = None

    def start(self):
        self.log.parent.mkdir(parents=True, exist_ok=True)
        with self.log.open("wb") as output:
            self.process = subprocess.Popen([str(self.java), "-jar", str(self.jar), "--server.port=0",
                "--server.address=127.0.0.1", "--execvori.desktop.enabled=true",
                "--spring.main.banner-mode=off", "--logging.level.root=ERROR",
                f"--execvori.database.path={self.database}"], stdin=subprocess.PIPE,
                stdout=output, stderr=subprocess.STDOUT, cwd=ROOT)
        deadline = time.monotonic() + self.timeout
        while time.monotonic() < deadline:
            content = self.log.read_text(encoding="utf-8", errors="replace")
            require(self.process.poll() is None, f"M11 server exited during startup: {content}")
            match = re.search(r"EXECVORI_DESKTOP_READY=(\{[^\n]+\})", content)
            if match:
                ready = json.loads(match.group(1))
                require(ready["pid"] == self.process.pid, "Readiness identifies a different process")
                return f"http://127.0.0.1:{ready['port']}"
            time.sleep(.1)
        raise AssertionError("The M11 owned server did not become ready")

    def stop(self):
        if self.process is None or self.process.poll() is not None:
            return
        self.process.stdin.close()
        try:
            code = self.process.wait(timeout=35)
        except subprocess.TimeoutExpired:
            # Only this test's default-off, stub-only process; this is not product recovery.
            self.process.kill()
            self.process.wait(timeout=5)
            raise AssertionError("M11 fixture server did not stop gracefully")
        require(code == 0, f"M11 fixture server exited {code}")


def refused_start(java, jar, database, log):
    with log.open("wb") as output:
        process = subprocess.Popen([str(java), "-jar", str(jar), "--server.port=0",
            "--server.address=127.0.0.1", f"--execvori.database.path={database}"],
            stdout=output, stderr=subprocess.STDOUT, cwd=ROOT)
    try:
        code = process.wait(timeout=45)
    except subprocess.TimeoutExpired:
        process.kill(); process.wait(timeout=5)
        raise AssertionError("An incompatible/quarantined database was not refused")
    require(code != 0 and "Netty started on port" not in log.read_text(encoding="utf-8", errors="replace"),
            "An incompatible/quarantined database became executable")


def seed_v7(database, workspace):
    project_id = str(uuid.uuid4())
    with closing(sqlite3.connect(database)) as connection:
        connection.execute("CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, checksum TEXT NOT NULL, applied_at TEXT NOT NULL)")
        migrations = sorted((ROOT / "execvori-storage/src/main/resources/db/migration").glob("V*.sql"))[:7]
        for version, file in enumerate(migrations, 1):
            source = file.read_bytes()
            connection.executescript(source.decode("utf-8"))
            connection.execute("INSERT INTO schema_migrations VALUES(?,?,?,?)", (version, file.name,
                hashlib.sha256(source).hexdigest(), "2026-01-01T00:00:00Z"))
        connection.execute("PRAGMA user_version=7")
        connection.execute("INSERT INTO projects(id,name,workspace,created_at) VALUES(?,?,?,?)",
            (project_id, "Preserved pre-M10 project", str(workspace), "2026-01-01T00:00:00Z"))
        connection.commit()
    return project_id


def exercise(args, jars, evidence, checks, facts):
    def passed(label):
        checks.append(label)
        print("PASS M11 " + label, flush=True)

    def cli(*arguments, succeeds=True):
        result = subprocess.run([str(args.java), "-jar", str(jars["cli"]), *map(str, arguments)],
            capture_output=True, encoding="utf-8", timeout=30, cwd=ROOT)
        if succeeds:
            require(result.returncode == 0, f"Packaged CLI failed: {result.stderr}")
            return json.loads(result.stdout)
        require(result.returncode != 0, "Unsafe or invalid maintenance request succeeded")
        return result

    product = jar_information(jars["server"])
    require(cli_information(jars["cli"]) == product, "CLI and server build metadata disagree")
    if os.environ.get("GITHUB_SHA"):
        require(product["buildRevision"] == os.environ["GITHUB_SHA"], "Build does not identify the actual CI checkout")
    facts["product"] = product
    facts["serverSha256"], facts["cliSha256"] = digest(jars["server"]), digest(jars["cli"])
    with tempfile.TemporaryDirectory(prefix="execvori-m11-") as temporary:
        root = Path(temporary)
        workspace = root / "工作区 with spaces"; workspace.mkdir()
        # An unmodified Windows JDK can encode argv through its legacy process code
        # page before Java starts. The bundled launcher's existing UTF-8 manifest
        # owns Unicode-argument acceptance; core still verifies Unicode stored data.
        unicode_arguments = os.name != "nt" or bool(args.resources)
        database = root / ("controller 中文.sqlite" if unicode_arguments else "controller with spaces.sqlite")
        if not unicode_arguments:
            require(str(root).isascii(), "Use an ASCII temporary directory or the bundled Windows runtime for this host-JDK gate")
        facts["pathCoverage"] = {"unicodePathArguments": unicode_arguments, "spacesInPaths": True,
                                 "unicodeStoredHistory": False, "runtimeMode": "BUNDLED" if args.resources else "HOST_JDK"}
        servers = []
        try:
            active = Server(args.java, jars["server"], database, evidence / "initial-server.log", args.startup_timeout)
            servers.append(active); base = active.start()
            info = successful(base, "/api/v1/system/info")
            require(info["version"] == product["releaseVersion"] and info["milestone"] == product["milestone"]
                    and info["buildRevision"] == product["buildRevision"]
                    and info["database"] == {"schemaVersion": 12, "compatibility": "CURRENT", "automaticUpgradeBackup": True}
                    and info["updates"] == {"mode": "MANUAL", "signed": False}, "Product diagnostics misstate the package")
            require(set(info) == {"product", "version", "milestone", "channel", "buildRevision", "javaVersion",
                    "osName", "osArchitecture", "database", "updates"}, "Diagnostics contains unexpected/private fields")
            require(cli("--server", base, "system", "info") == info, "HTTP and packaged CLI diagnostics differ")
            passed("Matching product/build metadata and redacted local HTTP/CLI diagnostics")

            project = successful(base, "/api/v1/projects", {"name": "M11 retained history 中文", "workspace": str(workspace)})
            session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "stub"})
            run = successful(base, "/api/v1/runs", {"sessionId": session["id"], "prompt": "Preserve this verified history 中文", "scenario": "normal"})
            run_id = run["run"]["id"]
            M1.wait_state(base, run_id, {"SUCCEEDED"})
            events = M1.events(base, run_id)
            blocked = root / "must-not-exist.sqlite"
            cli("storage", "inspect", "--database", database, succeeds=False)
            cli("storage", "backup", "--database", database, "--output", blocked, succeeds=False)
            cli("--server", base, "storage", "backup", "--database", database, "--output", blocked, succeeds=False)
            require(not blocked.exists(), "Refused maintenance created an output database")
            require(M1.events(base, run_id) == events, "Refused maintenance changed durable history")
            active.stop()
            inspected = cli("storage", "inspect", "--database", database)
            require(inspected["schemaVersion"] == 12 and inspected["integrity"] == "ok"
                    and not inspected["recoveryQuarantined"], "Stopped database inspection is incorrect")
            passed("Cross-process database ownership prevents online maintenance without changing history")

            before_hash, before_dump = digest(database), data_dump(database)
            require("工作区 with spaces" in before_dump and "M11 retained history 中文" in before_dump
                    and "Preserve this verified history 中文" in before_dump, "Unicode workspace/name/prompt history was not retained")
            facts["pathCoverage"]["unicodeStoredHistory"] = True
            backup = root / ("备份 snapshot.sqlite" if unicode_arguments else "backup snapshot.sqlite")
            receipt = cli("storage", "backup", "--database", database, "--output", backup)
            require(receipt["kind"] == "BACKUP" and receipt["consistent"] and receipt["recoveryQuarantined"]
                    and receipt["sha256"] == digest(backup), "Backup receipt is not verified/quarantined")
            require(json.loads(Path(receipt["manifest"]).read_text(encoding="utf-8")) == receipt, "Backup manifest differs from receipt")
            require(digest(database) == before_hash and data_dump(backup) == before_dump, "Backup changed source or historical rows")
            if os.name != "nt":
                require(backup.stat().st_mode & 0o077 == 0 and Path(receipt["manifest"]).stat().st_mode & 0o077 == 0,
                        "Snapshot/manifest is not owner-only")
            facts["backup"] = {key: receipt[key] for key in ["schemaVersion", "bytes", "sha256", "consistent", "recoveryQuarantined", "kind"]}
            passed("Packaged offline CLI creates a consistent checksummed snapshot preserving exact business history")

            recovered = root / ("恢复 recovery.sqlite" if unicode_arguments else "restored recovery.sqlite")
            cli("storage", "restore", "--backup", backup, "--sha256", "0" * 64, "--output", recovered, succeeds=False)
            require(not recovered.exists(), "Wrong-hash recovery published a file")
            recovery = cli("storage", "restore", "--backup", backup, "--sha256", receipt["sha256"], "--output", recovered)
            require(recovery["kind"] == "RECOVERY_COPY" and recovery["recoveryQuarantined"]
                    and recovery["sha256"] == digest(recovered) and data_dump(recovered) == before_dump,
                    "Restored history is not preserved in an isolated verified copy")
            cli("storage", "restore", "--backup", backup, "--sha256", receipt["sha256"], "--output", database, succeeds=False)
            require(digest(database) == before_hash, "Recovery replaced the existing database")
            for index, snapshot in enumerate([backup, recovered]):
                saved_hash = digest(snapshot)
                refused_start(args.java, jars["server"], snapshot, evidence / f"quarantine-{index}.log")
                require(digest(snapshot) == saved_hash, "Refusing a quarantined snapshot changed it")
                require(cli("storage", "inspect", "--database", snapshot)["recoveryQuarantined"], "Snapshot isolation marker was lost")
            reopened = Server(args.java, jars["server"], database, evidence / "reopened-server.log", args.startup_timeout)
            servers.append(reopened); base = reopened.start()
            require(M1.events(base, run_id) == events, "Maintenance/restart rewrote the completed run")
            reopened.stop()
            passed("Wrong SHA and existing targets are refused; recovery copies cannot replay tasks or replace the active database")

            legacy = root / "schema7.sqlite"
            legacy_project = seed_v7(legacy, workspace)
            upgraded = Server(args.java, jars["server"], legacy, evidence / "upgrade-server.log", args.startup_timeout)
            servers.append(upgraded); base = upgraded.start()
            retained = successful(base, f"/api/v1/projects/{legacy_project}")
            require(retained["name"] == "Preserved pre-M10 project", "Schema upgrade lost existing project data")
            upgraded.stop()
            backup_directory = legacy.with_name(legacy.name + ".backups")
            copies = list(backup_directory.glob("*.sqlite"))
            require(len(copies) == 1, "Schema migration did not retain exactly one pre-upgrade snapshot")
            legacy_snapshot = cli("storage", "inspect", "--database", copies[0])
            require(legacy_snapshot["schemaVersion"] == 7 and legacy_snapshot["kind"] == "BACKUP"
                    and legacy_snapshot["recoveryQuarantined"], "Upgrade snapshot does not contain the prior schema")
            restarted = Server(args.java, jars["server"], legacy, evidence / "upgrade-restart.log", args.startup_timeout)
            servers.append(restarted); restarted.start(); restarted.stop()
            require(len(list(backup_directory.glob("*.sqlite"))) == 1, "Same-schema restart creates redundant upgrade backups")
            future = root / "future.sqlite"; shutil.copy2(legacy, future)
            with closing(sqlite3.connect(future)) as connection:
                connection.execute("PRAGMA user_version=999"); connection.commit()
            future_hash = digest(future)
            refused_start(args.java, jars["server"], future, evidence / "future-refusal.log")
            require(digest(future) == future_hash, "Future-schema refusal modified the existing database")
            passed("Actual schema migration creates a prior-version snapshot; compatible restart and future-version refusal preserve data")
        finally:
            for server in reversed(servers): server.stop()

    if not args.skip_evaluations:
        output = evidence / "evaluation"
        command = [sys.executable, str(ROOT / "scripts/m11-evaluate.py"), "--java", str(args.java), "--output", str(output)]
        subprocess.run(command, cwd=ROOT, check=True, timeout=240)
        evaluation = json.loads((output / "result.json").read_text(encoding="utf-8"))
        require(evaluation["status"] == "PASSED" and not evaluation["realProviderCalled"], "Contract evaluation did not pass its fixture gate")
        facts["evaluation"] = evaluation["summary"]
        passed("Three-adapter task contracts use real edits and an independent verifier; false successes remain failed tasks")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--resources", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--startup-timeout", type=float, default=60)
    parser.add_argument("--skip-evaluations", action="store_true")
    args = parser.parse_args()
    version = check_versions()["version"]
    jars = {name: ROOT / f"execvori-{name}/target/execvori-{name}-{version}.jar" for name in ["server", "cli"]}
    if args.resources:
        args.resources = args.resources.resolve()
        args.java = args.resources / ("runtime/bin/java.exe" if os.name == "nt" else "runtime/bin/java")
        jars = {name: args.resources / f"{name}/execvori-{name}.jar" for name in ["server", "cli"]}
        require(args.skip_evaluations, "Bundled-runtime data gate requires --skip-evaluations; core CI runs adapter evaluation separately")
    evidence = (args.output or ROOT / "target" / ("m11-desktop-smoke" if args.resources else "m11-smoke")).resolve()
    require(not evidence.exists() or not any(evidence.iterdir()), "Use a fresh M11 evidence directory")
    evidence.mkdir(parents=True, exist_ok=True)
    result = {"status": "FAILED", "version": version, "realProviderCalled": False,
              "bundledRuntime": bool(args.resources), "checks": [], "facts": {}}
    try:
        exercise(args, jars, evidence, result["checks"], result["facts"])
        result["status"] = "PASSED"
    except Exception as error:
        result["error"] = str(error)
        raise
    finally:
        (evidence / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"M11 smoke passed ({len(result['checks'])} groups)")


if __name__ == "__main__":
    main()
