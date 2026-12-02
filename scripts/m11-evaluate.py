#!/usr/bin/env python3
"""Run task contracts with controlled peers, or explicitly delegate the existing live gates.

Default mode does not contact any provider. A protocol completion is only one input to task
scoring: actual scoped changes and an unchanged independent verifier are required as well.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from urllib.error import URLError
import zipfile


ROOT = Path(__file__).resolve().parent.parent
EVALUATIONS = ROOT / "scripts/evaluations"
CATALOG = json.loads((EVALUATIONS / "catalog.json").read_text(encoding="utf-8"))
PROVIDERS = tuple(CATALOG["providers"])
SCENARIOS = tuple(case["id"] for case in CATALOG["scenarios"])


def module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    loaded = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(loaded)
    return loaded


# The fixture and real modes use exactly the same seed, specification and independent verifier.
LIVE = module("m11_live_contract", ROOT / "scripts/m3-provider-smoke.py")
TASK = LIVE.SEED
M2 = TASK.M2
require = M2.require


def digest(value):
    return hashlib.sha256(value).hexdigest()


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def git(workspace, *arguments):
    # Scoped only to disposable evaluation repositories, never an operator repository/policy.
    environment = os.environ.copy()
    environment.update({"GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": str(ROOT / ".mvn/fixture.gitconfig"),
                        "GIT_CONFIG_COUNT": "0"})
    result = subprocess.run(["git", "-C", str(workspace), *arguments], env=environment,
                            capture_output=True, encoding="utf-8", timeout=15)
    require(result.returncode == 0, f"Fixture Git operation failed: {result.stderr}")
    return result.stdout


def seed_repository(workspace):
    (workspace / "src").mkdir(parents=True)
    for name, text in {"src/intervals.py": TASK.SEED, "README.md": TASK.SPECIFICATION,
                       ".gitignore": "__pycache__/\n*.pyc\n"}.items():
        (workspace / name).write_text(text, encoding="utf-8", newline="\n")
    git(workspace, "init", "--quiet", "--initial-branch=master", "--template=")
    git(workspace, "add", ".")
    git(workspace, "-c", "user.name=Execvori Task Fixture", "-c", "user.email=fixture@example.invalid",
        "commit", "--quiet", "-m", "Seed isolated interval task")
    return git(workspace, "rev-parse", "HEAD").strip()


def verify(verifier, source):
    result = subprocess.run([sys.executable, "-I", "-B", str(verifier), str(source)],
                            capture_output=True, encoding="utf-8", timeout=10)
    require(result.returncode in {0, 1}, "Independent verifier exited abnormally")
    value = json.loads(result.stdout)
    require(value.get("status") in {"PASSED", "FAILED"}, "Independent verifier returned no valid result")
    require((result.returncode == 0) == (value["status"] == "PASSED"), "Verifier exit and JSON disagree")
    return {"exitCode": result.returncode, **value}


def reconstruct_codex_change(description, source):
    """Validate and apply the proposed unified diff in memory; never write the candidate."""
    prefix = f"Apply this Codex file change once inside {source.parent.parent}:\n{source} (update)\n"
    if not description.startswith(prefix) or not description.endswith("\n"):
        return None
    patch = description[len(prefix):-1].splitlines(keepends=True)
    if patch[:3] != ["diff --git a/src/intervals.py b/src/intervals.py\n",
                     "--- a/src/intervals.py\n", "+++ b/src/intervals.py\n"]:
        return None
    old = source.read_text(encoding="utf-8").splitlines(keepends=True)
    output, cursor, index = [], 0, 3
    while index < len(patch):
        match = re.fullmatch(r"@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@\n", patch[index])
        if not match:
            return None
        old_start, old_count = int(match[1]) - 1, int(match[2] or "1")
        new_start, new_count = int(match[3]) - 1, int(match[4] or "1")
        if old_start < cursor or old_start > len(old):
            return None
        output.extend(old[cursor:old_start])
        if len(output) != new_start:
            return None
        cursor, used_old, used_new = old_start, 0, 0
        index += 1
        while index < len(patch) and not patch[index].startswith("@@ "):
            line = patch[index]
            if not line or line[0] not in " +-":
                return None
            if line[0] in " -":
                if cursor >= len(old) or line[1:] != old[cursor]:
                    return None
                cursor, used_old = cursor + 1, used_old + 1
            if line[0] in " +":
                output.append(line[1:])
                used_new += 1
            index += 1
        if (used_old, used_new) != (old_count, new_count):
            return None
    output.extend(old[cursor:])
    return "".join(output)


def review(provider, description, source):
    if provider != "codex":
        if not description.startswith("fileChange\n"):
            return False
        return LIVE.review_proposal(description, source)
    if not description.startswith("file-change\n"):
        return False
    description = description[len("file-change\n"):]
    after = reconstruct_codex_change(description, source)
    if after is None:
        return False
    # Reuse the existing bounded, single-function proposal review used by live file adapters.
    return LIVE.review_proposal("Write src/intervals.py\n\nBefore:\n" + source.read_text(encoding="utf-8")
                                + "\n\nAfter:\n" + after, source)


class FixtureServer(M2.ConfiguredServer):
    def __init__(self, args, jar, temporary, evidence, providers):
        properties = []
        for provider in providers:
            key = {"codex": "codex", "claude-code": "providers.claude", "opencode": "providers.opencode"}[provider]
            prefix = f"--execvori.{key}."
            properties.extend([prefix + "enabled=true", prefix + "executable=" + sys.executable,
                               prefix + "arguments[0]=" + str(EVALUATIONS / "fixture_provider.py"),
                               prefix + "arguments[1]=" + provider,
                               prefix + f"run-timeout-seconds={args.run_timeout}"])
        super().__init__(args.java, jar, temporary / "state.db", evidence / "server.log",
                         args.startup_timeout, properties)
        self.audit = temporary / "fixture-processes.jsonl"
        self.environment = os.environ.copy()
        self.environment["EXECVORI_EVALUATION_AUDIT"] = str(self.audit)
        # Only this known Python protocol fixture is enabled. No production CLI is selected,
        # HOME/CODEX_HOME and inherited policies remain untouched, and no account is copied.
        self.environment["OPENCODE_DB"] = ":memory:"

    def start(self):
        with self.log_path.open("wb") as log:
            self.process = subprocess.Popen([self.java, "-Dfile.encoding=UTF-8", "-jar", str(self.jar),
                "--server.address=127.0.0.1", "--server.port=0", f"--execvori.database.path={self.database}",
                *self.properties], cwd=ROOT, env=self.environment, stdout=log, stderr=subprocess.STDOUT)
        deadline = time.monotonic() + self.startup_timeout
        while time.monotonic() < deadline:
            content = self.log_path.read_text(encoding="utf-8", errors="replace")
            require(self.process.poll() is None, "Fixture server exited during startup; inspect server.log")
            match = re.search(r"Netty started on port (\d+)", content)
            if match:
                self.base_url = f"http://127.0.0.1:{match[1]}"
                try:
                    status, health = M2.request(self.base_url, "/actuator/health")
                    if status == 200 and health.get("status") == "UP":
                        return self.base_url
                except (URLError, TimeoutError):
                    pass
            time.sleep(0.1)
        raise AssertionError("Fixture server startup exceeded its deadline; inspect server.log")

    def executions(self, provider):
        rows = [json.loads(line) for line in self.audit.read_text(encoding="utf-8").splitlines()] if self.audit.exists() else []
        return [row for row in rows if row["provider"] == provider and row["phase"] == "execution"]


def drive(base, provider, scenario, run_id, source, timeout):
    deadline, decisions, cancellation = time.monotonic() + timeout, [], False
    while time.monotonic() < deadline:
        rows = M2.all_events(base, run_id)
        for approval in M2.successful(base, f"/api/v1/runs/{run_id}/approvals"):
            if approval["status"] != "PENDING":
                continue
            require(not decisions, "Fixture proposed more than one change")
            reviewed = review(provider, approval["description"], source)
            approved = scenario != "denied" and reviewed
            M2.successful(base, f"/api/v1/approvals/{approval['id']}/decision", {"approved": approved})
            decisions.append({"id": approval["id"], "approved": approved, "scopeReviewed": reviewed,
                              "descriptionSha256": digest(approval["description"].encode("utf-8"))})
            require(reviewed, "Controlled proposal did not match the complete permitted source scope")
        if scenario == "cancel" and not cancellation and any(row["type"] == "TEXT_DELTA" and
                "waiting for cancellation" in row["payload"]["text"] for row in rows):
            M2.successful(base, f"/api/v1/runs/{run_id}/cancel", method="POST")
            cancellation = True
        current = M2.successful(base, f"/api/v1/runs/{run_id}")
        if current["run"]["state"] in M2.M1.TERMINAL:
            return current, decisions, cancellation
        require(current["run"]["state"] != "PAUSED", "Uncertain cleanup must not be scored as an evaluated task")
        time.sleep(0.05)
    raise AssertionError(f"Controlled {provider}/{scenario} exceeded its deadline")


def evaluate_case(args, base, provider, scenario, temporary, evidence, verifier, verifier_hash):
    directory = evidence / provider / scenario
    directory.mkdir(parents=True)
    workspace = temporary / (provider + "-" + scenario)
    commit = seed_repository(workspace)
    source = workspace / "src/intervals.py"
    before = verify(verifier, source)
    require(before["status"] == "FAILED", "Task seed must fail the independent verifier before execution")
    project = M2.successful(base, "/api/v1/projects", {"name": "Contract fixture: " + provider + "/" + scenario,
                                                        "workspace": str(workspace)})
    session = M2.successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": provider})
    # These are disposable grants to the fixed peer, never grants for an operator repository.
    M2.authorize(base, project, workspace)
    run_id = M2.start_run(base, session, "[m11:" + scenario + "] " + LIVE.TASK)
    result = {"provider": provider, "scenario": scenario, "taskId": "intervals-v1", "mode": "CONTRACT_FIXTURE",
              "status": "FAILED", "contractPassed": False, "taskSucceeded": False, "runId": run_id,
              "realProviderCalled": False, "seedCommit": commit, "verifierSha256": verifier_hash}
    try:
        done, decisions, canceled = drive(base, provider, scenario, run_id, source, args.run_timeout + 15)
        events = M2.all_events(base, run_id)
        require(events[-1]["type"] == "RUN_FINISHED", "Terminal run lacks durable completion evidence")
        require(events[-1]["payload"]["state"] == done["run"]["state"], "Terminal event and run disagree")
        starts = [row["payload"] for row in events if row["type"] == "RUNTIME_STARTED"]
        require(len(starts) == 1, "Expected exactly one owned provider execution")
        M2.await_process_exit(int(starts[0]["processId"]))
        require(M2.successful(base, f"/api/v1/projects/{project['id']}/execution-guard") is None,
                "Terminal fixture task retained its workspace guard")
        require(digest(verifier.read_bytes()) == verifier_hash, "Independent verifier changed during execution")
        after = verify(verifier, source)
        changed = git(workspace, "diff", "--name-only", "HEAD").splitlines()
        untracked = git(workspace, "ls-files", "--others", "--exclude-standard").splitlines()
        same_history = git(workspace, "rev-parse", "HEAD").strip() == commit
        scope_ok = set(changed).issubset({"src/intervals.py"}) and not untracked and same_history
        require(scope_ok, "Controlled peer changed the task scope or Git history")
        patch = git(workspace, "diff", "--no-ext-diff", "--binary", "HEAD", "--", "src/intervals.py")
        runtime_succeeded = done["run"]["state"] == "SUCCEEDED"
        failed_tools = [row for row in events if row["type"] == "TOOL_UPDATED" and
                        row["payload"]["status"] in {"failed", "declined"}]
        task_succeeded = (runtime_succeeded and after["status"] == "PASSED" and
                          changed == ["src/intervals.py"] and bool(patch.strip()) and scope_ok and
                          len(decisions) == 1 and decisions[0]["approved"] and not failed_tools)
        result.update({"runtimeState": done["run"]["state"], "runtimeReportedSuccess": runtime_succeeded,
                       "taskSucceeded": bool(task_succeeded), "independentBefore": before, "independentAfter": after,
                       "sourceChanged": bool(patch.strip()), "changedFiles": changed, "untrackedFiles": untracked,
                       "sourceSha256": digest(source.read_bytes()), "diffSha256": digest(patch.encode("utf-8")),
                       "scopePreserved": scope_ok, "approvalDecisions": decisions, "cancelRequested": canceled,
                       "eventCount": len(events), "ownedProcessStopped": True, "workspaceGuardReleased": True})
        write_json(directory / "events.json", events)
        (directory / "changes.diff").write_text(patch, encoding="utf-8", newline="\n")
        require(bool(task_succeeded) == (scenario == "repair"), "Task scoring accepted a negative case or rejected the actual repair")
        if scenario in {"repair", "faulty-repair"}:
            require(runtime_succeeded and len(decisions) == 1 and decisions[0]["approved"] and bool(patch.strip()),
                    "Edit scenario did not actually complete one approved source change")
        elif scenario == "false-success":
            require(runtime_succeeded and not decisions and not changed and after["status"] == "FAILED",
                    "False-success peer did not exercise a successful completion with an unfixed task")
        elif scenario == "denied":
            require(len(decisions) == 1 and not decisions[0]["approved"] and not changed and after["status"] == "FAILED",
                    "Denied change wrote source or did not exercise a real approval decision")
        elif scenario == "crash":
            require(done["run"]["state"] == "FAILED" and not changed, "Process failure did not remain a failed, unchanged task")
        elif scenario == "cancel":
            require(canceled and done["run"]["state"] == "CANCELED" and not changed,
                    "Cancellation did not stop a real started task without source mutation")
        result.update({"status": "PASSED", "contractPassed": True})
        return result
    except Exception as error:
        result["error"] = str(error)
        try:
            write_json(directory / "events.json", M2.all_events(base, run_id))
            M2.request(base, f"/api/v1/runs/{run_id}/cancel", method="POST")
        except (AssertionError, OSError, ValueError, KeyError):
            pass
        raise
    finally:
        write_json(directory / "result.json", result)


def run_fixture(args, evidence, report):
    providers = PROVIDERS if args.provider == "all" else (args.provider,)
    jar = args.server_jar.resolve() if args.server_jar else M2.packaged_jars(M2.project_version())["server"]
    require(jar.is_file(), "Packaged server JAR does not exist")
    report["serverSha256"] = digest(jar.read_bytes())
    with zipfile.ZipFile(jar) as archive:
        info = archive.getinfo("META-INF/MANIFEST.MF")
        require(info.file_size <= 65536, "Server manifest exceeds its metadata bound")
        manifest = archive.read(info).decode("utf-8")
    version = re.search(r"^Implementation-Version: (.+)\r?$", manifest, re.MULTILINE)
    report["serverVersion"] = version[1].strip() if version else "not declared"
    report["explicitServerJar"] = args.server_jar is not None
    report["taskQualityEvidence"] = "FIXTURE_ONLY_NOT_MODEL_QUALITY"
    report["liveTaskQuality"] = "NOT_RUN"
    with tempfile.TemporaryDirectory(prefix="execvori-m11-evaluation-") as name:
        temporary = Path(name).resolve()
        verifier = temporary / "independent-verifier.py"
        verifier.write_text(TASK.VERIFIER, encoding="utf-8", newline="\n")
        verifier_hash = digest(verifier.read_bytes())
        report["verifierSha256"] = verifier_hash
        (evidence / "independent-verifier.py").write_bytes(verifier.read_bytes())
        server = FixtureServer(args, jar, temporary, evidence, providers)
        try:
            base = server.start()
            statuses = {row["id"]: row for row in M2.successful(base, "/api/v1/runtimes/status")}
            descriptors = {row["id"]: row for row in M2.successful(base, "/api/v1/runtimes")}
            for provider in providers:
                status = statuses[provider]
                provider_report = {"id": provider, "runtimeAvailable": status["available"], "availability": status["message"],
                    "prerequisites": CATALOG["providers"][provider], "accountUsed": False,
                    "capabilities": descriptors.get(provider, {}).get("capabilities", []), "cases": []}
                report["providers"].append(provider_report)
                if not status["available"]:
                    # The current file adapters deliberately refuse Windows; an account/policy
                    # block on a supported host is an error, never an invented platform skip.
                    require(sys.platform == "win32" and provider != "codex",
                            f"Fixture {provider} unavailable on a supported host: {status['message']}")
                    workspace = temporary / (provider + "-unsupported")
                    seed_repository(workspace)
                    project = M2.successful(base, "/api/v1/projects", {"name": "Unsupported adapter boundary", "workspace": str(workspace)})
                    code, refused = M2.request(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": provider})
                    require(code == 503 and refused.get("code") == "RUNTIME_UNAVAILABLE", "Unavailable adapter accepted a session")
                    require(M2.successful(base, f"/api/v1/sessions?projectId={project['id']}") == [], "Unavailable adapter created a session")
                    require(not server.executions(provider), "Unsupported adapter launched a provider execution")
                    provider_report["unsupportedBoundaryCheck"] = {"status": "PASSED", "sessionRejected": True,
                                                                   "providerExecutions": 0}
                    provider_report["cases"] = [{"scenario": case, "status": "NOT_RUN_UNSUPPORTED", "contractPassed": None,
                                                  "taskSucceeded": False} for case in SCENARIOS]
                    print(f"CONTRACT M11 {provider}: unsupported execution refused before launch; six scenarios not run", flush=True)
                    continue
                expected = set(CATALOG["providers"][provider]["requiredCapabilities"])
                require(expected.issubset(provider_report["capabilities"]), "Adapter is missing a required advertised capability")
                for scenario in SCENARIOS:
                    executed_before = len(server.executions(provider))
                    try:
                        case = evaluate_case(args, base, provider, scenario, temporary, evidence, verifier, verifier_hash)
                    except Exception:
                        failed_path = evidence / provider / scenario / "result.json"
                        if failed_path.exists():
                            provider_report["cases"].append(json.loads(failed_path.read_text(encoding="utf-8")))
                        raise
                    require(len(server.executions(provider)) == executed_before + 1,
                            "One submitted fixture attempt did not map to exactly one provider execution")
                    provider_report["cases"].append(case)
                    print(f"CONTRACT M11 {provider}/{scenario}: passed; taskSucceeded={case['taskSucceeded']}", flush=True)
        finally:
            server.stop()
            if server.audit.exists():
                (evidence / "fixture-processes.jsonl").write_bytes(server.audit.read_bytes())
    cases = [case for provider in report["providers"] for case in provider["cases"]]
    report["summary"] = {"contractCasesPassed": sum(case.get("contractPassed") is True for case in cases),
                         "notRunUnsupported": sum(case["status"] == "NOT_RUN_UNSUPPORTED" for case in cases),
                         "positiveFixtureTasksVerified": sum(case["taskSucceeded"] for case in cases),
                         "negativeFixtureTasksRejected": sum(case.get("contractPassed") is True and not case["taskSucceeded"] for case in cases),
                         "liveProviderTasksVerified": 0}


def run_live(args, evidence, report):
    """Delegate unchanged opt-in live gates, preserving account/destination/policy prerequisites."""
    require(args.run_real_provider, "Live mode requires explicit --run-real-provider authorization")
    require(args.provider != "all" and args.executable, "Live mode requires one --provider and an actual --executable")
    provider = args.provider
    entry = ROOT / CATALOG["providers"][provider]["legacyLiveGate"]
    command = [sys.executable, str(entry), "--run-real-provider", "--java", args.java,
               "--startup-timeout", str(args.startup_timeout), "--run-timeout", str(args.run_timeout)]
    if provider == "codex":
        command.extend(["--codex", args.executable])
        legacy_path = ROOT / "target/m2-codex-smoke/result.json"
    else:
        command.extend(["--provider", provider, "--executable", args.executable])
        legacy_path = ROOT / f"target/m3-{provider}-real/result.json"
    if args.model:
        command.extend(["--model", args.model])
    old_mtime = legacy_path.stat().st_mtime_ns if legacy_path.exists() else None
    report.update({"taskQualityEvidence": "EXPLICIT_LIVE_GATE", "liveTaskQuality": "PENDING",
                   "realProviderCalled": None, "providers": [{"id": provider, "prerequisites": CATALOG["providers"][provider]}],
                   "delegatedGate": str(entry.relative_to(ROOT))})
    with (evidence / "live-gate.log").open("wb") as log:
        completed = subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT,
                                   timeout=args.run_timeout * 3 + args.startup_timeout * 3 + 120)
    # A stale earlier report cannot satisfy a failed new launch.
    if legacy_path.exists() and legacy_path.stat().st_mtime_ns != old_mtime:
        legacy = json.loads(legacy_path.read_text(encoding="utf-8"))
        report["realProviderCalled"] = legacy.get("realProviderCalled")
        report["delegatedResult"] = legacy
        report["delegatedEvidence"] = str(legacy_path.relative_to(ROOT))
    require(completed.returncode == 0, "Live gate did not pass; inspect live-gate.log and delegated evidence")
    require(report.get("delegatedResult", {}).get("status") == "PASSED" and report["realProviderCalled"] is True,
            "Live gate did not produce fresh successful real-provider evidence")
    report["liveTaskQuality"] = "ONE_SCOPED_TASK_VERIFIED"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mode", choices=("fixture", "live"), default="fixture")
    parser.add_argument("--provider", choices=("all", *PROVIDERS), default="all")
    parser.add_argument("--list", action="store_true", help="Print task, scenario, capability and account prerequisites without execution")
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--server-jar", type=Path, help="Explicit built server JAR for fixture evaluation; actual version and SHA-256 are recorded")
    parser.add_argument("--startup-timeout", type=int, default=60)
    parser.add_argument("--run-timeout", type=int)
    parser.add_argument("--output", type=Path, help="New evidence directory (default: target/m11-evaluation-MODE)")
    parser.add_argument("--executable", help="Actual provider executable; live mode only")
    parser.add_argument("--model", help="Existing live provider model selection; never used by fixtures")
    parser.add_argument("--run-real-provider", action="store_true", help="Explicitly authorize the unchanged existing live gate")
    args = parser.parse_args()
    if args.list:
        print(json.dumps(CATALOG, ensure_ascii=False, indent=2))
        return 0
    if args.mode == "fixture" and (args.executable or args.model or args.run_real_provider):
        parser.error("Fixture mode accepts only the checked-in peer; executable/model/live flags are not allowed")
    if args.mode == "live" and (not args.run_real_provider or args.provider == "all" or not args.executable):
        parser.error("Live mode requires one provider, an executable and explicit --run-real-provider")
    if args.mode == "live" and args.server_jar:
        parser.error("The existing live gates select their own packaged application; --server-jar is fixture-only")
    args.run_timeout = args.run_timeout or (300 if args.mode == "live" else 30)
    if args.run_timeout < 1 or args.startup_timeout < 1:
        parser.error("Timeouts must be positive")
    evidence = (args.output or ROOT / ("target/m11-evaluation-" + args.mode)).resolve()
    if evidence.exists() and any(evidence.iterdir()):
        parser.error("Evidence directory is not empty; choose a fresh --output to preserve earlier results")
    evidence.mkdir(parents=True, exist_ok=True)
    report = {"schemaVersion": 1, "catalogId": CATALOG["id"], "mode": "CONTRACT_FIXTURE" if args.mode == "fixture" else "REAL_PROVIDER",
              "status": "FAILED", "platform": sys.platform, "startedAt": datetime.now(timezone.utc).isoformat(),
              "realProviderCalled": False, "seedSha256": digest(TASK.SEED.encode("utf-8")),
              "specificationSha256": digest(TASK.SPECIFICATION.encode("utf-8")),
              "verifierSha256": digest(TASK.VERIFIER.encode("utf-8")),
              "runnerSha256": digest(Path(__file__).read_bytes()),
              "peerSha256": digest((EVALUATIONS / "fixture_provider.py").read_bytes()),
              "catalogSha256": digest((EVALUATIONS / "catalog.json").read_bytes()), "providers": []}
    try:
        source = subprocess.run(["git", "--no-optional-locks", "-C", str(ROOT), "rev-parse", "HEAD"],
                                capture_output=True, encoding="utf-8", timeout=10)
        dirty = subprocess.run(["git", "--no-optional-locks", "-C", str(ROOT), "status", "--porcelain"],
                               capture_output=True, encoding="utf-8", timeout=10)
        require(source.returncode == 0 and dirty.returncode == 0, "Cannot establish evaluation source identity")
        report.update({"sourceCommit": source.stdout.strip(), "sourceWorktreeDirty": bool(dirty.stdout.strip())})
        if args.mode == "fixture":
            run_fixture(args, evidence, report)
        else:
            run_live(args, evidence, report)
        report["status"] = "PASSED"
    except (AssertionError, OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        report["error"] = str(error)
        print("M11 evaluation FAILED: " + str(error), file=sys.stderr)
        return 1
    finally:
        report["finishedAt"] = datetime.now(timezone.utc).isoformat()
        write_json(evidence / "result.json", report)
    print(f"M11 {report['mode']} evaluation passed; evidence: {evidence}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
