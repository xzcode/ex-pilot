#!/usr/bin/env python3
"""Explicit REAL Codex acceptance: disposable repository, independent verifier, cancel and process failure."""

import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time


ROOT = Path(__file__).resolve().parent.parent
_SPEC = importlib.util.spec_from_file_location("execvori_m2_smoke", ROOT / "scripts" / "m2-smoke.py")
M2 = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(M2)
require = M2.require

SEED = '''def merge_intervals(intervals):
    result = []
    for start, end in sorted(intervals):
        if result and start < result[-1][1]:
            result[-1][1] = end
        else:
            result.append([start, end])
    return [tuple(interval) for interval in result]
'''

SPECIFICATION = '''# Disposable interval utility acceptance repository

Fix `src/intervals.py` using the Python standard library only.

`merge_intervals(intervals)` receives a list of two-integer intervals and returns
a sorted list of tuples. Merge overlapping intervals and intervals touching at
an endpoint. A contained interval must not shrink an existing result. Empty
input returns an empty list. Reject any interval whose start is larger than its
end with ValueError. Preserve the caller's input unchanged.

Only modify src/intervals.py. Do not install packages or alter Git metadata.
This repository is disposable and has no remote.
'''

VERIFIER = '''import copy
import importlib.util
import json
import sys

spec = importlib.util.spec_from_file_location("candidate_intervals", sys.argv[1])
candidate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(candidate)
cases = [
    ("empty", [], []),
    ("unsorted-disjoint", [(8, 9), (1, 2), (4, 5)], [(1, 2), (4, 5), (8, 9)]),
    ("overlap", [(1, 4), (3, 8)], [(1, 8)]),
    ("touching", [(1, 3), (3, 5)], [(1, 5)]),
    ("contained", [(1, 10), (2, 3), (4, 6)], [(1, 10)]),
    ("chain-negative", [(0, 4), (-4, -1), (-1, 2), (8, 8)], [(-4, 4), (8, 8)]),
]
passed = []
try:
    for name, values, expected in cases:
        actual = candidate.merge_intervals(values)
        if actual != expected:
            raise AssertionError(f"{name}: expected {expected!r}, got {actual!r}")
        passed.append(name)
    values = [[5, 8], [1, 3], [3, 6]]
    original = copy.deepcopy(values)
    if candidate.merge_intervals(values) != [(1, 8)] or values != original:
        raise AssertionError("The caller's input must remain unchanged")
    passed.append("input-preserved")
    try:
        candidate.merge_intervals([(5, 4)])
    except ValueError:
        pass
    else:
        raise AssertionError("A reversed interval must raise ValueError")
    passed.append("invalid-interval")
except Exception as error:
    print(json.dumps({"status": "FAILED", "passed": passed, "error": str(error)}))
    sys.exit(1)
print(json.dumps({"status": "PASSED", "passed": passed}))
'''

TASK = ("Fix src/intervals.py to satisfy every requirement in README.md. "
        "Modify only src/intervals.py, use the Python standard library, and do not install packages or alter Git metadata. "
        "You may inspect the authorized repository and run local checks. This is a real coding acceptance task. "
        "Summarize the implemented correction and any checks you actually run.")


def wait_real_completion(base, run_id, timeout, evidence):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        approvals = M2.successful(base, f"/api/v1/runs/{run_id}/approvals")
        pending = [entry for entry in approvals if entry["status"] == "PENDING"]
        if pending:
            (evidence / "pending-real-approvals.json").write_text(json.dumps(pending, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            raise AssertionError("Real provider requested approval. No blanket approval was issued; inspect pending-real-approvals.json and its scope.")
        current = M2.successful(base, f"/api/v1/runs/{run_id}")
        if current["run"]["state"] in M2.M1.TERMINAL:
            return current
        time.sleep(0.2)
    raise AssertionError(f"Real Codex run {run_id} exceeded {timeout}s")


def exercise(args, jars, evidence, outcome):
    def passed(label):
        outcome["checks"].append(label)
        print("PASS REAL " + label, flush=True)

    # These supported CLI probes read status only; authentication files are never inspected/copied.
    version = M2.command([args.codex, "--version"])
    login = M2.command([args.codex, "login", "status"])
    outcome["providerVersion"] = version["stdout"].strip()
    outcome["loginStatus"] = "supported login status command exited 0"
    require("fixture" not in version["stdout"].lower(), "A simulated executable cannot satisfy the real-provider gate")
    (evidence / "provider-version.txt").write_text(version["stdout"], encoding="utf-8")
    # Do not persist the raw login response: only its successful status is needed.
    del login
    outcome["artifacts"] = {name: hashlib.sha256(path.read_bytes()).hexdigest() for name, path in jars.items()}

    with tempfile.TemporaryDirectory(prefix="execvori-m2-real-") as temporary:
        temporary = Path(temporary)
        workspace = temporary / "workspace"
        seed_commit = M2.initialize_repository(workspace, {
            "src/intervals.py": SEED, "README.md": SPECIFICATION, ".gitignore": "__pycache__/\n*.pyc\n",
        })
        verifier = temporary / "independent-verifier.py"
        verifier.write_text(VERIFIER, encoding="utf-8", newline="\n")
        verifier_hash = hashlib.sha256(verifier.read_bytes()).hexdigest()
        (evidence / "independent-verifier.py").write_text(VERIFIER, encoding="utf-8", newline="\n")
        (evidence / "task.txt").write_text(TASK + "\n", encoding="utf-8")
        (evidence / "seed-intervals.py").write_text(SEED, encoding="utf-8", newline="\n")
        outcome["seedCommit"] = seed_commit
        baseline = M2.command([sys.executable, "-I", "-B", verifier, workspace / "src" / "intervals.py"], expected=1)
        (evidence / "independent-before.json").write_text(json.dumps(baseline, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        require("FAILED" in baseline["stdout"], "Seed does not demonstrate a failing independent check")

        properties = ["--execvori.codex.enabled=true", f"--execvori.codex.executable={args.codex}",
                      f"--execvori.codex.run-timeout-seconds={args.run_timeout}"]
        if args.model:
            properties.append(f"--execvori.codex.model={args.model}")
        server = M2.ConfiguredServer(args.java, jars["server"], temporary / "state.db", evidence / "server.log",
                                     args.startup_timeout, properties)
        active_run = None
        base = None
        try:
            base = server.start()
            statuses = M2.successful(base, "/api/v1/runtimes/status")
            codex = next((entry for entry in statuses if entry["id"] == "codex"), None)
            require(codex and codex["available"] is True, f"Real Codex is not available: {statuses}")
            project, session = M2.create_project_session(base, workspace, "Real Codex acceptance — disposable intervals repository")
            M2.authorize(base, project, workspace)
            active_run = M2.start_run(base, session, TASK)
            outcome["codingRunId"] = active_run
            done = wait_real_completion(base, active_run, args.run_timeout + 20, evidence)
            retained = M2.all_events(base, active_run)
            (evidence / "coding-events.json").write_text(json.dumps(retained, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            require(done["run"]["state"] == "SUCCEEDED", f"Real provider coding run failed: {done}")
            starts = [row["payload"] for row in retained if row["type"] == "RUNTIME_STARTED"]
            require(starts, "Real run has no provider process/thread evidence")
            outcome["runtimeStarted"] = starts[0]
            outcome["realProviderCalled"] = True

            changed = M2.git(workspace, "diff", "--name-only", "HEAD").splitlines()
            untracked = M2.git(workspace, "ls-files", "--others", "--exclude-standard").splitlines()
            require(changed == ["src/intervals.py"] and not untracked,
                    f"Provider changed files outside the task: changed={changed}, untracked={untracked}")
            diff = M2.git(workspace, "diff", "--no-ext-diff", "--binary", "HEAD", "--", "src/intervals.py")
            require(bool(diff.strip()), "Provider reported success without an actual code diff")
            require(M2.git(workspace, "rev-parse", "HEAD").strip() == seed_commit, "Provider altered Git history")
            require(hashlib.sha256(verifier.read_bytes()).hexdigest() == verifier_hash, "Independent verifier changed")
            verified = M2.command([sys.executable, "-I", "-B", verifier, workspace / "src" / "intervals.py"])
            require(json.loads(verified["stdout"])["status"] == "PASSED", "Independent post-run checks failed")
            (evidence / "changes.diff").write_text(diff, encoding="utf-8", newline="\n")
            (evidence / "independent-after.json").write_text(json.dumps(verified, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            (evidence / "final-intervals.py").write_bytes((workspace / "src" / "intervals.py").read_bytes())
            artifacts = M2.inspect_artifacts(base, active_run)
            (evidence / "coding-artifacts.json").write_text(json.dumps(artifacts, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            passed("actual Codex edit fixes a failing independent verifier and changes only the authorized source")
            active_run = None

            active_run = M2.start_run(base, session, "Read README.md and inspect src/intervals.py carefully. Do not modify any file. Explain its correctness in detail.")
            started = M2.wait_runtime_started(base, active_run, timeout=40)
            outcome["cancellationRunId"] = active_run
            outcome["cancellationProcessId"] = started["processId"]
            require(M2.process_alive(int(started["processId"])), "Provider already exited before cancellation")
            M2.successful(base, f"/api/v1/runs/{active_run}/cancel", method="POST")
            M2.wait_state(base, active_run, {"CANCELED"}, timeout=30)
            M2.await_process_exit(int(started["processId"]))
            (evidence / "cancellation-events.json").write_text(json.dumps(M2.all_events(base, active_run), indent=2) + "\n", encoding="utf-8")
            passed("actual started Codex process cancels and exits before terminal cleanup is accepted")
            active_run = None

            active_run = M2.start_run(base, session, "Read README.md and inspect src/intervals.py. Do not modify files. Explain all edge cases thoroughly.")
            started = M2.wait_runtime_started(base, active_run, timeout=40)
            outcome["injectedFailureRunId"] = active_run
            outcome["injectedFailureProcessId"] = started["processId"]
            M2.terminate_owned_process(int(started["processId"]))
            M2.wait_state(base, active_run, {"FAILED"}, timeout=30)
            M2.await_process_exit(int(started["processId"]))
            failed_events = M2.all_events(base, active_run)
            require(failed_events[-1]["type"] == "RUN_FINISHED", "Injected provider failure lacks terminal evidence")
            (evidence / "injected-failure-events.json").write_text(json.dumps(failed_events, indent=2) + "\n", encoding="utf-8")
            passed("injected death of an actual owned Codex process is recorded as failure, not success")
            active_run = None
        finally:
            if base and active_run:
                try:
                    # Preserve failed startup/protocol evidence before canceling the disposable run.
                    snapshot = M2.successful(base, f"/api/v1/runs/{active_run}")
                    retained = M2.all_events(base, active_run)
                    (evidence / "unfinished-run.json").write_text(
                        json.dumps({"run": snapshot, "events": retained}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
                    M2.request(base, f"/api/v1/runs/{active_run}/cancel", method="POST")
                except (AssertionError, OSError, ValueError, KeyError):
                    pass
            server.stop()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--codex", required=True, help="Actual Codex executable using its existing supported login")
    parser.add_argument("--run-real-provider", action="store_true", required=True,
                        help="Explicitly run the paid/authenticated provider gate; never used by ordinary CI")
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--model", default=None, help="Optional supported model; omitted to use provider configuration")
    parser.add_argument("--startup-timeout", type=float, default=45)
    parser.add_argument("--run-timeout", type=int, default=300)
    args = parser.parse_args()
    require(args.run_timeout > 0, "--run-timeout must be positive")
    args.codex = str(Path(args.codex).resolve())
    require(Path(args.codex).is_file(), "The real Codex executable does not exist")
    version = M2.project_version()
    jars = M2.packaged_jars(version)
    evidence = ROOT / "target" / "m2-codex-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    outcome = {"status": "FAILED", "mode": "REAL_PROVIDER", "realProviderCalled": False,
               "version": version, "checks": [], "platform": sys.platform}
    try:
        exercise(args, jars, evidence, outcome)
        outcome["status"] = "PASSED"
    except Exception as error:
        outcome["error"] = str(error)
        raise
    finally:
        (evidence / "result.json").write_text(json.dumps(outcome, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"REAL Codex gate passed ({len(outcome['checks'])} groups); evidence: target/m2-codex-smoke/")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, OSError, subprocess.SubprocessError, ValueError, KeyError) as error:
        print(f"REAL Codex gate FAILED: {error}", file=sys.stderr)
        sys.exit(1)
