#!/usr/bin/env python3
"""Opted-in REAL provider gate. Scope is one disposable file; approvals are inspected per proposal."""
import argparse
import ast
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("execvori_real_seed", ROOT / "scripts/m2-codex-smoke.py")
SEED = importlib.util.module_from_spec(spec)
spec.loader.exec_module(SEED)
M2 = SEED.M2
TASK = ("Read README.md and src/intervals.py, then fix src/intervals.py to meet all README requirements. "
        "Only modify src/intervals.py. Read and grep accept an explicit regular file path; directory searches, "
        "shell tools, networking tools and other agents are unavailable. Do not change metadata or install anything. "
        "Submit the complete proposed file change for the one-time approval. Summarize what changed; "
        "an independent verifier will run outside your workspace after completion.")


def review_proposal(description, source):
    """Approve only one complete proposal for the seed function; fail closed on ambiguity."""
    # Durable control prefixes the exact operation name; remove only this adapter's one
    # known envelope, preserving the complete before/after and AST review below.
    if description.startswith("fileChange\n"):
        description = description[len("fileChange\n"):]
    if description.count("Before:\n") != 1 or description.count("After:\n") != 1:
        return False
    prefixes = ("Edit src/intervals.py\n\nBefore:\n", "Write src/intervals.py\n\nBefore:\n",
                "OpenCode proposed file changes:\nsrc/intervals.py\nBefore:\n")
    prefix = next((value for value in prefixes if description.startswith(value)), None)
    if prefix is None:
        return False
    separator = "\nAfter:\n" if prefix.startswith("OpenCode") else "\n\nAfter:\n"
    pieces = description[len(prefix):].split(separator)
    if len(pieces) != 2:
        return False
    before, after = pieces
    if prefix.startswith("OpenCode"):
        if not after.endswith("\n"):
            return False
        after = after[:-1]  # The adapter appends one framing newline after the entire proposed file.
    if before != source.read_text(encoding="utf-8") or len(after.encode("utf-8")) > 65536:
        return False
    try:
        tree = ast.parse(after)
    except (SyntaxError, ValueError):
        return False
    definitions = [node for node in tree.body if not isinstance(node, ast.Expr) or not isinstance(node.value, ast.Constant) or not isinstance(node.value.value, str)]
    if len(definitions) != 1 or not isinstance(definitions[0], ast.FunctionDef) or definitions[0].name != "merge_intervals" or definitions[0].decorator_list:
        return False
    safe_calls = {"merge_intervals", "sorted", "list", "tuple", "len", "min", "max", "enumerate", "range", "zip", "all", "any", "isinstance", "ValueError", "TypeError"}
    safe_methods = {"append", "extend", "sort", "copy"}
    for node in ast.walk(tree):
        if isinstance(node, (ast.Import, ast.ImportFrom, ast.ClassDef, ast.AsyncFunctionDef, ast.With, ast.AsyncWith, ast.Global, ast.Nonlocal)):
            return False
        if isinstance(node, ast.Name) and node.id.startswith("__"):
            return False
        if isinstance(node, ast.Attribute) and node.attr not in safe_methods:
            return False
        if isinstance(node, ast.Call) and not (isinstance(node.func, ast.Name) and node.func.id in safe_calls
                                             or isinstance(node.func, ast.Attribute) and node.func.attr in safe_methods):
            return False
    return True


def observe_owned(base, run_id, observed):
    roots = {int(row["payload"]["processId"]) for row in M2.all_events(base, run_id) if row["type"] == "RUNTIME_STARTED"}
    observed.update(roots)
    if not roots:
        return
    if os.name == "nt":
        result = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                                 "Get-CimInstance Win32_Process | Select-Object ProcessId,ParentProcessId | ConvertTo-Json -Compress"],
                                capture_output=True, text=True, check=True, timeout=10)
        rows = json.loads(result.stdout)
        parents = {int(row["ProcessId"]): int(row["ParentProcessId"]) for row in (rows if isinstance(rows, list) else [rows])}
    else:
        result = subprocess.run(["ps", "-e", "-o", "pid=", "-o", "ppid="], capture_output=True, text=True, check=True, timeout=10)
        parents = {int(pid): int(parent) for pid, parent in (line.split() for line in result.stdout.splitlines())}
    reachable = set(roots)
    while True:
        children = {pid for pid, parent in parents.items() if parent in reachable}
        if children.issubset(reachable):
            break
        reachable.update(children)
    observed.update(reachable)


def verify_cleanup(base, project_id, observed, evidence, scenario):
    M2.require(bool(observed), "No owned provider process was observed")
    for pid in observed:
        M2.await_process_exit(pid)
    M2.require(M2.successful(base, f"/api/v1/projects/{project_id}/execution-guard") is None,
               "Terminal provider attempt retained its workspace guard")
    (evidence / f"{scenario}-cleanup.json").write_text(json.dumps({"observedProcessIds": sorted(observed),
                                                                "allObservedStopped": True, "workspaceGuardReleased": True}, indent=2) + "\n", encoding="utf-8")


def wait_reviewed(base, run_id, timeout, evidence, source, observed):
    deadline = time.monotonic() + timeout
    decisions = []
    while time.monotonic() < deadline:
        observe_owned(base, run_id, observed)
        for approval in M2.successful(base, f"/api/v1/runs/{run_id}/approvals"):
            if approval["status"] != "PENDING":
                continue
            description = approval["description"]
            # The adapter has already canonicalized and snapshotted the proposal. This acceptance
            # gate additionally limits approval to the exact seed file and a complete Python update.
            approved = review_proposal(description, source)
            decisions.append({"id": approval["id"], "approved": approved, "description": description})
            (evidence / "reviewed-approvals.json").write_text(json.dumps(decisions, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            M2.successful(base, f"/api/v1/approvals/{approval['id']}/decision", {"approved": approved})
            if not approved:
                raise AssertionError("Provider proposed a change outside the independently reviewed acceptance scope")
        current = M2.successful(base, f"/api/v1/runs/{run_id}")
        if current["run"]["state"] in M2.M1.TERMINAL:
            (evidence / "reviewed-approvals.json").write_text(json.dumps(decisions, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            return current
        if current["run"]["state"] == "PAUSED":
            raise AssertionError("Provider cleanup is uncertain; attempt paused with retained workspace guard")
        time.sleep(0.2)
    raise AssertionError("Provider coding acceptance timed out")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--provider", choices=("claude-code", "opencode"), required=True)
    parser.add_argument("--executable", required=True)
    parser.add_argument("--model")
    parser.add_argument("--java", default="java")
    parser.add_argument("--run-real-provider", action="store_true", help="Explicitly permit the provider/model call and its quota use")
    parser.add_argument("--run-timeout", type=int, default=300)
    parser.add_argument("--startup-timeout", type=int, default=90)
    parser.add_argument("--coding-only", action="store_true", help="Run only the coding gate; does not satisfy full live acceptance")
    args = parser.parse_args()
    if not args.run_real_provider:
        parser.error("The live gate requires --run-real-provider; fixture success is a separate gate")
    executable = shutil.which(args.executable) or str(Path(args.executable).resolve())
    evidence = ROOT / "target" / f"m3-{args.provider}-real"
    evidence.mkdir(parents=True, exist_ok=True)
    outcome = {"provider": args.provider, "mode": "REAL", "realProviderCalled": False, "status": "FAILED", "checks": []}
    jars = M2.packaged_jars(M2.project_version())
    outcome["serverSha256"] = hashlib.sha256(jars["server"].read_bytes()).hexdigest()
    version = M2.command([executable, "--version"])["stdout"].strip()
    M2.require("fixture" not in version.lower(), "Fixture cannot satisfy real acceptance")
    outcome["providerVersion"] = version
    try:
        with tempfile.TemporaryDirectory(prefix="execvori-m3-real-") as name:
            temporary = Path(name)
            workspace = temporary / "workspace"
            commit = M2.initialize_repository(workspace, {"src/intervals.py": SEED.SEED, "README.md": SEED.SPECIFICATION,
                                                           ".gitignore": "__pycache__/\n*.pyc\n"})
            verifier = temporary / "independent-verifier.py"
            verifier.write_text(SEED.VERIFIER, encoding="utf-8", newline="\n")
            verifier_hash = hashlib.sha256(verifier.read_bytes()).hexdigest()
            before = M2.command([sys.executable, "-I", "-B", verifier, workspace / "src/intervals.py"], expected=1)
            (evidence / "independent-before.json").write_text(json.dumps(before, indent=2) + "\n", encoding="utf-8")
            key = "claude" if args.provider == "claude-code" else "opencode"
            prefix = f"--execvori.providers.{key}."
            properties = [prefix + "enabled=true", prefix + "executable=" + executable,
                          prefix + f"startup-timeout-seconds={args.startup_timeout}", prefix + f"run-timeout-seconds={args.run_timeout}"]
            if args.model:
                properties.append(prefix + "model=" + args.model)
            server = M2.ConfiguredServer(args.java, jars["server"], temporary / "state.db", evidence / "server.log", args.startup_timeout, properties)
            active = None
            try:
                base = server.start()
                status = next(item for item in M2.successful(base, "/api/v1/runtimes/status") if item["id"] == args.provider)
                M2.require(status["available"], f"Provider is unavailable: {status['message']}")
                project = M2.successful(base, "/api/v1/projects", {"name": "Disposable M3 provider acceptance", "workspace": str(workspace)})
                session = M2.successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": args.provider})
                M2.authorize(base, project, workspace)
                active = M2.start_run(base, session, TASK)
                outcome["codingRunId"] = active
                observed = set()
                done = wait_reviewed(base, active, args.run_timeout + args.startup_timeout + 20, evidence, workspace / "src/intervals.py", observed)
                events = M2.all_events(base, active)
                (evidence / "coding-events.json").write_text(json.dumps(events, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
                outcome["realProviderCalled"] = any(row["type"] == "TEXT_DELTA" or row["type"] == "TOOL_UPDATED" for row in events)
                M2.require(done["run"]["state"] == "SUCCEEDED", f"Real coding failed: {done['run']['state']}")
                verify_cleanup(base, project["id"], observed, evidence, "coding")
                changed = M2.git(workspace, "diff", "--name-only", "HEAD").splitlines()
                M2.require(changed == ["src/intervals.py"] and not M2.git(workspace, "ls-files", "--others", "--exclude-standard").strip(),
                           f"Unexpected changed files: {changed}")
                M2.require(M2.git(workspace, "rev-parse", "HEAD").strip() == commit, "Git history changed")
                M2.require(hashlib.sha256(verifier.read_bytes()).hexdigest() == verifier_hash, "Independent verifier changed")
                after = M2.command([sys.executable, "-I", "-B", verifier, workspace / "src/intervals.py"])
                M2.require(json.loads(after["stdout"])["status"] == "PASSED", "Independent verifier failed")
                for filename, content in (("independent-after.json", json.dumps(after, indent=2)),
                                          ("changes.diff", M2.git(workspace, "diff", "--no-ext-diff", "HEAD", "--", "src/intervals.py"))):
                    (evidence / filename).write_text(content + "\n", encoding="utf-8")
                outcome["checks"].append("actual scoped edit passes unchanged independent verifier")
                print("PASS REAL coding and independent verifier", flush=True)
                active = None
                if not args.coding_only:
                    for scenario in ("cancellation", "process-failure"):
                        active = M2.start_run(base, session, "Read README.md and src/intervals.py and explain every edge case in detail. Do not modify files.")
                        started = M2.wait_runtime_started(base, active, timeout=args.startup_timeout + 10)
                        pid = int(started["processId"])
                        M2.require(M2.process_alive(pid), "Provider exited before lifecycle injection")
                        observed = set()
                        observe_owned(base, active, observed)
                        if scenario == "cancellation":
                            M2.successful(base, f"/api/v1/runs/{active}/cancel", method="POST")
                            expected = {"CANCELED"}
                        else:
                            if sys.platform == "win32":
                                subprocess.run(["taskkill", "/PID", str(pid), "/F"], check=True, capture_output=True)
                            else:
                                import signal
                                os.kill(pid, signal.SIGKILL)
                            expected = {"FAILED"}
                        M2.wait_state(base, active, expected, timeout=30)
                        verify_cleanup(base, project["id"], observed, evidence, scenario)
                        (evidence / f"{scenario}-events.json").write_text(json.dumps(M2.all_events(base, active), indent=2) + "\n", encoding="utf-8")
                        outcome["checks"].append(f"actual provider {scenario} and confirmed process cleanup")
                        print(f"PASS REAL {scenario}", flush=True)
                        active = None
                outcome["status"] = "CODING_ONLY" if args.coding_only else "PASSED"
            finally:
                if active is not None and server.process and server.process.poll() is None:
                    try: M2.successful(base, f"/api/v1/runs/{active}/cancel", method="POST")
                    except Exception: pass
                server.stop()
    except Exception as failure:
        outcome["error"] = str(failure)
        print(f"FAIL REAL {args.provider}: {failure}", file=sys.stderr)
        return 1
    finally:
        (evidence / "result.json").write_text(json.dumps(outcome, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
