#!/usr/bin/env python3
"""Packaged M16 collaboration with actual HTTP/SQLite, owned JVMs and temporary Git worktrees.

Planner output uses a controlled Codex protocol peer; no real provider is called. Git changes
are authored explicitly by this fixture, not attributed to a model. The interrupted-intent
case seeds durable APPLYING while the JVM is stopped; it is not an OS crash timing claim.
"""
import argparse
from contextlib import closing
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import sqlite3
import sys
import tempfile
import time

from product_metadata import check_versions, cli_information, jar_information

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("m16_owned_controller", ROOT / "scripts/m12-smoke.py")
M12 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M12)
M2, M1 = M12.M2, M12.M1
require = M1.require
API = "/api/v1/workflows"


def wait_until(read, predicate, description, timeout=45):
    deadline = time.monotonic() + timeout
    latest = None
    while time.monotonic() < deadline:
        latest = read()
        if predicate(latest):
            return latest
        time.sleep(.1)
    raise AssertionError(description + ": " + json.dumps(latest, ensure_ascii=False))


def exercise(args, jars, evidence, checks, facts):
    def passed(label):
        checks.append(label)
        print("PASS M16 " + label, flush=True)

    product = jar_information(jars["server"])
    require(product == cli_information(jars["cli"]), "Packaged CLI/server identities differ")
    require(product["milestone"] == "M17" and product["version"] == "0.17.0-SNAPSHOT", "Wrong current package identity for the M16 regression gate")
    if os.environ.get("GITHUB_SHA"):
        require(product["buildRevision"] == os.environ["GITHUB_SHA"], "Package source differs from the executing CI checkout")
    facts.update(product=product, runtimeMode="BUNDLED" if args.resources else "HOST_JDK",
                 serverSha256=M12.digest(jars["server"]), cliSha256=M12.digest(jars["cli"]),
                 planner="CONTROLLED_CODEX_TEXT_DELTA_PROTOCOL", gitChanges="EXPLICIT_FIXTURE_AUTHORED",
                 interruptedIntegration="SEEDED_DURABLE_APPLYING_WITH_STOPPED_JVM")
    controllers = []
    with tempfile.TemporaryDirectory(prefix="ex-pilot-m16-") as directory:
        task = Path(directory).resolve()
        source, database = task / "source", task / "collaboration.sqlite"
        baseline = M2.initialize_repository(source, {"alpha.txt": "baseline alpha\n", "shared.txt": "common\n",
                                                     "obsolete.txt": "remove after review\n"})
        properties = ["--execvori.execution.max-concurrency=3", "--execvori.codex.enabled=true",
                      f"--execvori.codex.executable={sys.executable}",
                      f"--execvori.codex.arguments[0]={ROOT / 'scripts/fixtures/m16_planner.py'}"]

        def start(label):
            owner = M12.Server(args, jars["server"], database, evidence / (label + ".log"), properties)
            controllers.append(owner)
            return owner, owner.start()

        def call(path, body=None, *, status=200, key=None):
            observed, value = M1.request(base, path, body, headers={} if key is None else {"Idempotency-Key": key}, timeout=150)
            require(observed == status, f"{path}: HTTP {observed}, expected {status}: {value}")
            return value

        def lane(label, runtime="stub"):
            value = call(f"/api/v1/projects/{parent['id']}/managed-worktrees", {
                "name": label, "workspace": str(task / label), "branch": "m16/" + label, "runtimeId": runtime})
            M2.authorize(base, {"id": value["projectId"]}, Path(value["workspace"]))
            return value

        def node(key, worktree, dependencies=(), scenario="normal", prompt=None):
            return {"key": key, "sessionId": worktree["sessionId"], "prompt": prompt or "M16 controlled " + key,
                    "scenario": scenario, "dependsOn": list(dependencies)}

        def graph(identifier):
            return call(API + "/" + identifier)

        def nodes(value):
            return {entry["key"]: entry for entry in value["nodes"]}

        def completed(identifier):
            return wait_until(lambda: graph(identifier), lambda value: value["state"] == "REVIEW_REQUIRED",
                              "The current graph attempts did not complete")

        def quiet(project_id):
            return wait_until(lambda: call(f"/api/v1/projects/{project_id}/execution-guard"),
                              lambda value: value is None, "Stopped run retained its guard")

        def planner(text):
            run = call("/api/v1/runs", {"sessionId": planning["id"], "prompt": "[m16:planner-json]\n" + text,
                                        "scenario": "normal"})["run"]
            M1.wait_state(base, run["id"], {"SUCCEEDED"}, timeout=40)
            quiet(parent["id"])
            return run["id"]

        def reviewed(source_id, pool, concurrency=1):
            return call(API + "/plans/preview", {"projectId": parent["id"], "sourceRunId": source_id,
                        "candidateSessionIds": [item["sessionId"] for item in pool], "maxConcurrency": concurrency})

        def submission(plan):
            return {key: value for key, value in plan.items() if key != "assignments"}

        def index_sha(worktree):
            path = M2.git(worktree, "rev-parse", "--path-format=absolute", "--git-path", "index").strip()
            return hashlib.sha256(Path(path).read_bytes()).hexdigest()

        def integration_path(identifier, suffix=""):
            return API + f"/{workflow['id']}/integrations" + ("/" + identifier if identifier else "") + suffix

        try:
            controller, base = start("initial")
            info = call("/api/v1/system/info")
            require(info["database"]["schemaVersion"] == 12 and info["milestone"] == "M17", "Wrong schema/product metadata")
            parent = call("/api/v1/projects", {"name": "M16 packaged collaboration", "workspace": str(source)})
            M2.authorize(base, parent, source)
            planning = call("/api/v1/sessions", {"projectId": parent["id"], "runtimeId": "codex"})
            pool = [lane("plan-alpha"), lane("plan-beta")]
            draft = {"name": "Reviewed fixture collaboration", "nodes": [
                {"key": "alpha", "prompt": "Complete controlled alpha task", "dependsOn": []},
                {"key": "beta", "prompt": "Complete controlled beta task", "dependsOn": ["alpha"]}]}
            output = json.dumps(draft, ensure_ascii=False)
            source_id = planner(output)
            plan, alternate = reviewed(source_id, pool), reviewed(source_id, pool, concurrency=2)
            require(plan["sourceSha256"] == hashlib.sha256(output.encode()).hexdigest(), "Plan source is not exact retained TextDelta output")
            require(len(plan["assignments"]) == 2 and len({n["sessionId"] for n in plan["nodes"]}) == 2,
                    "Allocation did not use distinct selected sessions")
            require({n["sessionId"] for n in plan["nodes"]} == {item["sessionId"] for item in pool}, "Allocator escaped the selected pool")
            call(API + "/plans/preview", {"projectId": parent["id"], "sourceRunId": source_id,
                 "candidateSessionIds": [pool[0]["sessionId"]], "maxConcurrency": 1}, status=409)
            malformed = planner('{"name":"Bad","nodes":[{"key":"a","prompt":"task","dependsOn":[],"sessionId":"invented"}]}')
            call(API + "/plans/preview", {"projectId": parent["id"], "sourceRunId": malformed,
                 "candidateSessionIds": [item["sessionId"] for item in pool], "maxConcurrency": 1}, status=400)
            require(call(API + f"?projectId={parent['id']}") == [], "Rejected planning created a graph")
            passed("Schema 12, actual planner TextDelta provenance, strict graph fields and operator-bounded automatic allocation")

            body = submission(plan)
            workflow = call(API + "/plans/submit", body, key="m16-plan-once")
            require(call(API + "/plans/submit", body, key="m16-plan-once")["id"] == workflow["id"], "Plan replay created another workflow")
            call(API + "/plans/submit", submission(alternate), key="m16-plan-once", status=409)
            completed(workflow["id"])
            origin = call(API + f"/{workflow['id']}/plan")
            require(origin["sourceRunId"] == source_id and origin["sourceSha256"] == plan["sourceSha256"]
                    and origin["planSha256"] == plan["sha256"], "Atomic source receipt lost its review identity")
            initial_attempts = call(API + f"/{workflow['id']}/attempts")
            require(len(initial_attempts) == 2 and all(item["current"] for item in initial_attempts), "Initial attempt history differs from graph")
            passed("Atomic graph/source/attempt receipts, exact idempotent replay and changed-reviewed-body conflict")

            first, old_child, new_child = lane("queued-root"), lane("queued-old"), lane("queued-new")
            queued = call(API, {"projectId": parent["id"], "name": "Queued reassignment", "maxConcurrency": 1,
                "nodes": [node("root", first, scenario="approval"), node("child", old_child, ["root"])]}, key="m16-queued-graph")
            current = nodes(queued)
            M1.wait_state(base, current["root"]["runId"], {"WAITING_APPROVAL"})
            replace_path = API + f"/{queued['id']}/nodes/child/replace"
            replacement = {"expectedRunId": current["child"]["runId"], "targetSessionId": new_child["sessionId"],
                           "reason": "Review an explicit queued reassignment"}
            assigned = call(replace_path, replacement, key="m16-queued-replace")
            require(nodes(assigned)["child"]["sessionId"] == new_child["sessionId"]
                    and nodes(assigned)["child"]["runState"] == "QUEUED", "Replacement released an unfinished dependency")
            require(call(replace_path, replacement, key="m16-queued-replace")["id"] == queued["id"], "Replacement replay failed")
            call(replace_path, {**replacement, "reason": "Changed request"}, key="m16-queued-replace", status=409)
            old_id = current["child"]["runId"]
            require(call(f"/api/v1/runs/{old_id}")["run"]["state"] == "CANCELED", "Old queued attempt was not atomically canceled")
            call(f"/api/v1/runs/{old_id}/retry", {}, status=409)
            call(f"/api/v1/runs/{old_id}/resume", {"confirmWorkspaceReviewed": True}, status=409)
            call("/api/v1/runs", {"sessionId": old_child["sessionId"], "prompt": "Detached escape", "scenario": "normal"}, status=409)
            for approval in call(f"/api/v1/runs/{current['root']['runId']}/approvals"):
                if approval["status"] == "PENDING":
                    call(f"/api/v1/approvals/{approval['id']}/decision", {"approved": True})
            completed(queued["id"])
            attempts = call(API + f"/{queued['id']}/attempts")
            require(len(attempts) == 3 and len([a for a in attempts if not a["current"]]) == 1, "Replacement rewrote historical attempts")
            pages = [call(API + f"/{queued['id']}/attempts?limit=1&offset={i}")[0] for i in range(3)]
            require(len({entry["runId"] for entry in pages}) == 3, "Attempt pagination duplicated a row")
            passed("Queued replacement CAS, dependency freeze, append-only paginated history and historical retry/session ownership")

            failed_lane, successor, takeover = lane("failed-source", "codex"), lane("failed-dependent"), lane("failed-takeover")
            failed = call(API, {"projectId": parent["id"], "name": "Stopped failure takeover", "maxConcurrency": 1,
                "nodes": [node("work", failed_lane, prompt="[fixture:fail] Controlled provider failure"),
                          node("after", successor, ["work"])]}, key="m16-failed-graph")
            failed_run = nodes(failed)["work"]["runId"]
            M1.wait_state(base, failed_run, {"FAILED"}, timeout=40)
            quiet(failed_lane["projectId"])
            require(nodes(graph(failed["id"]))["after"]["runState"] == "QUEUED", "Failed task released its dependent")
            failed_path = API + f"/{failed['id']}/nodes/work/replace"
            takeover_body = {"expectedRunId": failed_run, "targetSessionId": takeover["sessionId"], "reason": "Reviewed fully stopped failure"}
            recovered = call(failed_path, takeover_body, key="m16-takeover")
            require(nodes(recovered)["work"]["runId"] != failed_run, "Takeover reused the failed run")
            completed(failed["id"])
            require(call(f"/api/v1/runs/{failed_run}")["run"]["state"] == "FAILED", "Takeover altered old terminal evidence")
            require(len(call(API + f"/{failed['id']}/attempts")) == 3, "Takeover lost its linked attempt")
            passed("Actual stopped protocol failure, blocked dependent and explicit fresh-worktree takeover without old-effect replay")

            by_session = {item["sessionId"]: Path(item["workspace"]) for item in pool}
            actual_nodes = nodes(graph(workflow["id"]))
            alpha, beta = (by_session[actual_nodes[key]["sessionId"]] for key in ["alpha", "beta"])
            (alpha / "alpha.txt").write_text("staged older alpha\n", encoding="utf-8")
            M2.git(alpha, "add", "alpha.txt")
            (alpha / "alpha.txt").write_text("reviewed final alpha\n", encoding="utf-8")
            (alpha / "obsolete.txt").unlink()
            (beta / "beta.txt").write_text("reviewed beta\n", encoding="utf-8")
            before = {str(path): {"head": M2.git(path, "rev-parse", "HEAD").strip(), "index": index_sha(path),
                                  "status": M2.git(path, "status", "--porcelain=v1")} for path in [alpha, beta]}
            target = lane("integration-target")
            preview = call(integration_path("preview"), {"targetProjectId": target["projectId"]})
            require(preview["state"] == "PREVIEWED" and preview["resultHead"] and not preview["conflicts"], "Real nonoverlapping Git merge was not prepared")
            require({"alpha.txt", "beta.txt", "obsolete.txt"} <= set(preview["changedPaths"]), "Private-index snapshot omitted current file changes")
            for path in [alpha, beta]:
                require(index_sha(path) == before[str(path)]["index"] and M2.git(path, "rev-parse", "HEAD").strip() == before[str(path)]["head"],
                        "Preview mutated a worker real index or HEAD")
            passed("Actual private-index snapshots include staged/unstaged edits, deletion and untracked output while preserving worker indexes and HEADs")

            (beta / "beta.txt").write_text("changed after review\n", encoding="utf-8")
            call(integration_path(preview["id"], "/apply"), {"sha256": preview["sha256"]}, status=409)
            require(M2.git(target["workspace"], "rev-parse", "HEAD").strip() == baseline, "Stale source review changed target")
            fresh = call(integration_path("preview"), {"targetProjectId": target["projectId"]})
            call(integration_path(fresh["id"], "/apply"), {"sha256": "0" * 64}, status=409)
            applied = call(integration_path(fresh["id"], "/apply"), {"sha256": fresh["sha256"]})
            require(applied["state"] == "APPLIED", "Reviewed local integration did not complete: " + json.dumps(applied))
            require(call(integration_path(fresh["id"], "/apply"), {"sha256": fresh["sha256"]}) == applied, "Applied receipt did not deduplicate")
            target_path = Path(target["workspace"])
            require(M2.git(target_path, "rev-parse", "HEAD").strip() == fresh["resultHead"] and not M2.git(target_path, "status", "--porcelain=v1"),
                    "Target is not the exact clean reviewed result")
            require((target_path / "alpha.txt").read_text() == "reviewed final alpha\n"
                    and (target_path / "beta.txt").read_text() == "changed after review\n" and not (target_path / "obsolete.txt").exists(),
                    "Integrated checkout differs from actual reviewed source files")
            for path in [alpha, beta]:
                require(index_sha(path) == before[str(path)]["index"] and M2.git(path, "rev-parse", "HEAD").strip() == baseline,
                        "Apply changed a worker's index or branch")
            facts.update(workflowId=workflow["id"], sourceRunId=source_id, sourceSha256=plan["sourceSha256"],
                         planSha256=plan["sha256"], appliedIntegrationId=applied["id"], resultHead=applied["resultHead"])
            passed("Stale-source and wrong-hash refusal, exact reviewed Git application, actual target files and idempotent APPLIED receipt")

            conflict_target = lane("conflict-target")
            (alpha / "shared.txt").write_text("alpha conflict\n", encoding="utf-8")
            (beta / "shared.txt").write_text("beta conflict\n", encoding="utf-8")
            conflict = call(integration_path("preview"), {"targetProjectId": conflict_target["projectId"]})
            require(conflict["state"] == "CONFLICTED" and "shared.txt" in conflict["conflicts"] and conflict["resultHead"] is None,
                    "Actual Git conflict was not surfaced")
            call(integration_path(conflict["id"], "/apply"), {"sha256": conflict["sha256"]}, status=409)
            require(M2.git(conflict_target["workspace"], "rev-parse", "HEAD").strip() == baseline, "Conflict changed target HEAD")
            for path in [alpha, beta]:
                (path / "shared.txt").write_text("common\n", encoding="utf-8")
            passed("Actual overlapping-content Git conflicts retain path evidence and prevent application without changing the target")

            recovery_target = lane("recovery-target")
            recovery = call(integration_path("preview"), {"targetProjectId": recovery_target["projectId"]})
            controller.stop()
            # Deliberately seed the exact persistent boundary under exclusive offline ownership.
            # This verifies recovery behavior, not an observed mid-process Git crash.
            # sqlite3's transaction context does not close its owned file handle on exit.
            with closing(sqlite3.connect(database)) as connection:
                with connection:
                    changed = connection.execute("UPDATE workflow_integrations SET state='APPLYING' WHERE id=? AND state='PREVIEWED'", (recovery["id"],)).rowcount
                    require(changed == 1, "Could not establish the stopped-JVM durable intent fixture")
            controller, base = start("restarted")
            require(call(API + "/plans/submit", body, key="m16-plan-once")["id"] == workflow["id"], "Restart lost original plan receipt")
            require(call(API + f"/{workflow['id']}/plan") == origin, "Restart retargeted planner provenance")
            require(call(failed_path, takeover_body, key="m16-takeover")["id"] == failed["id"], "Restart lost replacement identity")
            pending = call(integration_path(recovery["id"]))
            require(pending["state"] == "RECOVERY_REQUIRED", "Startup replayed or released an unresolved integration")
            call(integration_path(recovery["id"], "/apply"), {"sha256": recovery["sha256"]}, status=409)
            call("/api/v1/runs", {"sessionId": recovery_target["sessionId"], "prompt": "Must remain reserved", "scenario": "normal"}, status=409)
            alias = call("/api/v1/projects", {"name": "Recovery path alias", "workspace": recovery_target["workspace"]})
            alias_session = call("/api/v1/sessions", {"projectId": alias["id"], "runtimeId": "stub"})
            call("/api/v1/runs", {"sessionId": alias_session["id"], "prompt": "Alias must remain reserved", "scenario": "normal"}, status=409)
            require(M2.git(recovery_target["workspace"], "rev-parse", "HEAD").strip() == baseline, "Restart applied an intent automatically")
            passed("Current-version restart preserves plan/replacement receipts and converts durable APPLYING into reserved nonreplayed recovery, including project aliases")

            reconcile = {"confirmedStopped": True, "confirmedTargetReviewed": True,
                         "notes": "Fixture operator inspected the unchanged target after the controller stopped; no Git process was started for this seeded intent."}
            call(integration_path(recovery["id"], "/reconcile"), {**reconcile, "confirmedStopped": False}, status=400)
            retired = call(integration_path(recovery["id"], "/reconcile"), reconcile)
            require(retired["state"] == "RETIRED" and "Observed target HEAD" in retired["problem"], "Reconciliation omitted actual target observation")
            require(call(integration_path(recovery["id"], "/reconcile"), reconcile) == retired, "Reconciliation did not return retained receipt")
            after = call("/api/v1/runs", {"sessionId": recovery_target["sessionId"], "prompt": "Explicit fresh work after reviewed retirement", "scenario": "normal"})
            M1.wait_state(base, after["run"]["id"], {"SUCCEEDED"})
            require(M2.git(recovery_target["workspace"], "rev-parse", "HEAD").strip() == baseline, "Reconciliation reset or applied the target")
            facts.update(initialAttempts=len(initial_attempts), queuedHistory=len(attempts), integrationState=retired["state"],
                         integrationHistory=len(call(integration_path(""))))
            passed("Explicit stopped/target review, actual observation-only retirement, retained receipt and fresh admission without Git replay or reset")
        finally:
            for owner in reversed(controllers):
                owner.stop()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--resources", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--startup-timeout", type=float, default=60)
    args = parser.parse_args()
    version = check_versions()["version"]
    args.java = str(Path(shutil.which(args.java) or args.java).resolve())
    jars = {name: ROOT / f"execvori-{name}/target/execvori-{name}-{version}.jar" for name in ["server", "cli"]}
    if args.resources:
        args.resources = args.resources.resolve()
        args.java = str(args.resources / ("runtime/bin/java.exe" if os.name == "nt" else "runtime/bin/java"))
        jars = {name: args.resources / f"{name}/execvori-{name}.jar" for name in ["server", "cli"]}
    evidence = (args.output or ROOT / "target" / ("m16-desktop-smoke" if args.resources else "m16-smoke")).resolve()
    require(not evidence.exists() or not any(evidence.iterdir()), "Use a fresh M16 evidence directory")
    evidence.mkdir(parents=True, exist_ok=True)
    result = {"status": "FAILED", "kind": "packaged-agent-collaboration", "version": version, "platform": sys.platform,
              "realProviderCalled": False, "userMachineAcceptance": False, "pushedRemoteBranch": False,
              "bundledRuntime": bool(args.resources), "checks": [], "facts": {}}
    try:
        exercise(args, jars, evidence, result["checks"], result["facts"])
        result["status"] = "PASSED"
    except Exception as error:
        result["error"] = str(error)
        print("FAIL M16 packaged gate: " + str(error), file=sys.stderr, flush=True)
    (evidence / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if result["status"] == "PASSED":
        print(f"M16 smoke passed ({len(result['checks'])} groups); fixtures do not establish live-provider or user-machine acceptance.", flush=True)
    return 0 if result["status"] == "PASSED" else 1


if __name__ == "__main__":
    sys.exit(main())
