#!/usr/bin/env python3
"""Assemble a development preview from saved GitHub REST evidence and native artifact ZIPs.

This command is offline. Its caller must obtain the JSON and ZIPs from the official GitHub API;
matching supplied metadata is not independent publisher authentication. No downloaded code runs.
ZIPs are named <artifact-id>.zip inside --artifact-directory. Output is a new directory only.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import tempfile
import zipfile

from product_metadata import check_versions


ROOT = Path(__file__).resolve().parents[1]
REPOSITORY = "xzcode/ex-pilot"
REPOSITORY_ID = 1477618665
API = f"https://api.github.com/repos/{REPOSITORY}"
WEB = f"https://github.com/{REPOSITORY}"
MANIFEST_PATH = "apps/desktop/src-tauri/resources/manifest.json"
DOWNLOAD_DIRECTORY = "target/desktop-downloads"
MAX_JSON_BYTES = 16 * 1024 * 1024
MAX_ZIP_BYTES = 512 * 1024 * 1024
MAX_MEMBER_BYTES = 384 * 1024 * 1024
MAX_INVENTORY_BYTES = 4 * 1024 * 1024
MAX_UNCOMPRESSED_BYTES = 1024 * 1024 * 1024
MAX_MEMBERS = 10000
CHUNK_BYTES = 1024 * 1024
PLATFORMS = (
    {"os": "linux", "arch": "x86_64", "suffix": "linux-x64.deb", "runner": "ubuntu-24.04",
     "coreRunner": "ubuntu-latest", "nativeGate": "Extract and exercise Linux package"},
    {"os": "windows", "arch": "x86_64", "suffix": "windows-x64.exe", "runner": "windows-latest",
     "coreRunner": "windows-latest", "nativeGate": "Exercise Windows packaged resources"},
    {"os": "macos", "arch": "aarch64", "suffix": "macos-arm64.dmg", "runner": "macos-latest",
     "coreRunner": "macos-latest", "nativeGate": "Exercise macOS application bundle"},
    {"os": "macos", "arch": "x86_64", "suffix": "macos-x64.dmg", "runner": "macos-15-intel",
     "coreRunner": "macos-15-intel", "nativeGate": "Exercise macOS application bundle"},
)
NATIVE_STEPS = (
    "Check out source", "Verify product and package versions",
    "Verify download metadata and archive handling", "Prepare self-contained runtime",
    "Test native navigation boundary", "Test bundled Java lifecycle",
    "Test bundled product upgrade and offline data protection", "Test bundled team governance and usage",
    "Test bundled Agent workbench and configuration recovery",
    "Bundled Harness enhancement acceptance", "Bundled Agent collaboration acceptance",
    "Build native package", "Verify native display names and stage EX Pilot downloads",
    "Preserve unsigned native candidates and evidence",
)
CORE_STEPS = (
    "Check out source", "Verify product and package versions", "Verify OpenCode file tool boundary",
    "Build Vue control console",
)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def positive_integer(value, label):
    require(type(value) is int and value > 0, f"{label} must be a positive integer")
    return value


def mapping(value, label):
    require(isinstance(value, dict), f"{label} must be a JSON object")
    return value


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"Duplicate JSON key: {key}")
        result[key] = value
    return result


def decode_json(raw, label):
    def invalid_constant(value):
        raise ValueError(f"Invalid JSON constant: {value}")
    try:
        return mapping(json.loads(raw.decode("utf-8"), object_pairs_hook=unique_object,
                                  parse_constant=invalid_constant), label)
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise ValueError(f"Invalid UTF-8 JSON: {label}") from error


def regular_file(path, limit):
    """Open one stable regular file, refusing links and oversized input before reading."""
    before = path.lstat()
    require(stat.S_ISREG(before.st_mode), f"Input is not a regular file: {path.name}")
    require(0 < before.st_size <= limit, f"Input size is outside the limit: {path.name}")
    source = path.open("rb")
    actual = os.fstat(source.fileno())
    if (before.st_dev, before.st_ino, before.st_size) != (actual.st_dev, actual.st_ino, actual.st_size):
        source.close()
        raise ValueError(f"Input changed while opening: {path.name}")
    return source


def read_json(path):
    with regular_file(path, MAX_JSON_BYTES) as source:
        raw = source.read(MAX_JSON_BYTES + 1)
    require(len(raw) <= MAX_JSON_BYTES, f"JSON input exceeds its size limit: {path.name}")
    return decode_json(raw, path.name), {"bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest()}


def product_identity():
    expected = check_versions()
    properties = ROOT / "execvori-control/src/main/resources/io/execvori/control/product.properties"
    values = dict(line.split("=", 1) for line in properties.read_text(encoding="utf-8").splitlines()
                  if line and not line.startswith("#"))
    require(values.get("channel") == "DEVELOPMENT", "Only the development preview channel is supported")
    require(re.fullmatch(r"M[0-9]+", values.get("milestone", "")), "Invalid product milestone")
    return {**expected, "milestone": values["milestone"], "channel": values["channel"]}


def validate_run(run, source, kind):
    run = mapping(run, f"{kind} run")
    for field in ("repository", "head_repository"):
        repository = mapping(run.get(field), f"{kind} {field}")
        require(repository.get("full_name") == REPOSITORY and repository.get("id") == REPOSITORY_ID,
                f"{kind} run belongs to a different repository")
    expected_path = f".github/workflows/{'ci' if kind == 'core' else 'desktop'}.yml"
    for field, expected in {"head_sha": source, "head_branch": "master", "event": "push",
                            "status": "completed", "conclusion": "success", "path": expected_path}.items():
        require(run.get(field) == expected, f"{kind} run has the wrong {field}")
    identifier = positive_integer(run.get("id"), f"{kind} run ID")
    attempt = positive_integer(run.get("run_attempt"), f"{kind} run attempt")
    require(run.get("html_url") == f"{WEB}/actions/runs/{identifier}", f"{kind} run URL differs")
    return {"id": identifier, "attempt": attempt, "url": run["html_url"], "workflow": expected_path,
            "sourceRevision": source}


def validate_jobs(payload, run, kind):
    payload = mapping(payload, f"{kind} jobs")
    jobs = payload.get("jobs")
    require(isinstance(jobs, list) and type(payload.get("total_count")) is int
            and payload["total_count"] == len(jobs) == len(PLATFORMS),
            f"{kind} jobs must contain the complete four-target result")
    expected_names = {f"{'Java 21' if kind == 'core' else 'Desktop'} / "
                      f"{platform['coreRunner'] if kind == 'core' else platform['runner']}": platform
                      for platform in PLATFORMS}
    results, identifiers = {}, set()
    for raw in jobs:
        job = mapping(raw, f"{kind} job")
        name = job.get("name")
        require(isinstance(name, str) and name in expected_names and name not in results,
                f"{kind} jobs contain an unexpected or duplicate name")
        platform = expected_names[name]
        identifier = positive_integer(job.get("id"), f"{kind} job ID")
        require(identifier not in identifiers, f"{kind} jobs contain a duplicate ID")
        identifiers.add(identifier)
        for field, expected in {"run_id": run["id"], "head_sha": run["sourceRevision"],
                                "head_branch": "master", "status": "completed", "conclusion": "success",
                                "run_url": f"{API}/actions/runs/{run['id']}"}.items():
            require(job.get(field) == expected, f"{name} has the wrong {field}")
        attempt = positive_integer(job.get("run_attempt"), f"{name} attempt")
        # A latest-attempt API response can retain successful jobs from an earlier attempt.
        require(attempt <= run["attempt"], f"{name} belongs to a future run attempt")
        require(isinstance(job.get("runner_name"), str) and job["runner_name"].strip(),
                f"{name} has no assigned runner")
        url = f"{WEB}/actions/runs/{run['id']}/job/{identifier}"
        require(job.get("html_url") == url, f"{name} has an unexpected URL")
        steps = job.get("steps")
        require(isinstance(steps, list) and steps, f"{name} has no executed steps")
        seen = {}
        for raw_step in steps:
            step = mapping(raw_step, f"{name} step")
            step_name = step.get("name")
            require(isinstance(step_name, str) and step_name and step_name not in seen,
                    f"{name} has an invalid or duplicate step")
            require(step.get("status") == "completed" and step.get("conclusion") in ("success", "skipped"),
                    f"{name} contains an unsuccessful step")
            seen[step_name] = step["conclusion"]
        if kind == "core":
            family = "Windows" if platform["os"] == "windows" else "Linux/macOS"
            required = [*CORE_STEPS, f"Clean build and tests ({family})", f"Packaged application smoke ({family})"]
            if platform["os"] == "linux":
                required.append("Browser acceptance")
        else:
            required = [*NATIVE_STEPS, platform["nativeGate"]]
            if platform["os"] == "macos":
                required.extend(("Seal macOS application", "Exercise macOS DMG installation"))
        for required_step in required:
            require(seen.get(required_step) == "success", f"{name} did not pass: {required_step}")
        results[name] = {"id": identifier, "name": name, "attempt": attempt, "url": url,
                         "runner": job["runner_name"], "conclusion": "success"}
    return [results[name] for name in expected_names]


def validate_artifacts(payload, run, product):
    payload = mapping(payload, "native artifacts")
    entries = payload.get("artifacts")
    require(isinstance(entries, list) and type(payload.get("total_count")) is int
            and payload["total_count"] == len(entries) == len(PLATFORMS),
            "Artifacts must contain exactly the complete four-target set")
    expected = {f"ex-pilot-desktop-{product['milestone'].lower()}-{target['runner']}": target for target in PLATFORMS}
    artifacts, identifiers = {}, set()
    for raw in entries:
        entry = mapping(raw, "native artifact")
        name = entry.get("name")
        require(isinstance(name, str) and name in expected and name not in artifacts,
                "Unexpected or duplicate native artifact name")
        identifier = positive_integer(entry.get("id"), "Artifact ID")
        require(identifier not in identifiers, "Duplicate native artifact ID")
        identifiers.add(identifier)
        size = positive_integer(entry.get("size_in_bytes"), "Artifact size")
        require(size <= MAX_ZIP_BYTES, "Artifact exceeds the ZIP size limit")
        require(entry.get("expired") is False, "Expired artifact cannot be promoted")
        digest = entry.get("digest")
        require(isinstance(digest, str) and re.fullmatch(r"sha256:[0-9a-f]{64}", digest),
                "Artifact has no official SHA-256 digest")
        workflow = mapping(entry.get("workflow_run"), "Artifact workflow run")
        for field, value in {"id": run["id"], "repository_id": REPOSITORY_ID,
                             "head_repository_id": REPOSITORY_ID, "head_branch": "master",
                             "head_sha": run["sourceRevision"]}.items():
            require(workflow.get(field) == value, f"Artifact has the wrong {field}")
        require(entry.get("url") == f"{API}/actions/artifacts/{identifier}"
                and entry.get("archive_download_url") == f"{API}/actions/artifacts/{identifier}/zip",
                "Artifact URL does not match its official identity")
        artifacts[name] = ({"id": identifier, "name": name, "bytes": size, "sha256": digest[7:],
                            "runId": run["id"], "url": f"{WEB}/actions/runs/{run['id']}/artifacts/{identifier}"},
                           expected[name])
    return [artifacts[name] for name in expected]


def file_hash(source):
    source.seek(0)
    digest = hashlib.sha256()
    size = 0
    for block in iter(lambda: source.read(CHUNK_BYTES), b""):
        size += len(block)
        require(size <= MAX_ZIP_BYTES, "ZIP grew beyond the input size limit")
        digest.update(block)
    return size, digest.hexdigest()


def safe_members(archive, expected_package):
    members = archive.infolist()
    require(0 < len(members) <= MAX_MEMBERS, "ZIP member count is outside the limit")
    found, folded, total = {}, {}, 0
    for member in members:
        name = member.filename
        require(name == member.orig_filename and 0 < len(name) <= 2048 and "\\" not in name
                and not name.startswith("/") and not any(ord(char) < 32 or ord(char) == 127 for char in name),
                "ZIP contains an unsafe member name")
        path = name[:-1] if member.is_dir() else name
        parts = path.split("/")
        require(all(part not in ("", ".", "..") and ":" not in part and part.rstrip(" .") == part for part in parts),
                "ZIP contains an unsafe path component")
        normalized = path.casefold()
        require(normalized not in folded, "ZIP contains duplicate or case-ambiguous paths")
        mode = stat.S_IFMT(member.external_attr >> 16)
        require(mode in (0, stat.S_IFREG, stat.S_IFDIR), "ZIP contains a link or special file")
        require((mode != stat.S_IFDIR or member.is_dir()) and (mode != stat.S_IFREG or not member.is_dir()),
                "ZIP member type disagrees with its name")
        require(not member.flag_bits & 1 and member.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED),
                "Encrypted or unsupported ZIP member")
        require(0 <= member.file_size <= MAX_MEMBER_BYTES and member.compress_size >= 0,
                "ZIP member exceeds its size limit")
        require(not member.is_dir() or member.file_size == 0, "ZIP directory contains data")
        total += member.file_size
        require(total <= MAX_UNCOMPRESSED_BYTES, "ZIP exceeds its expanded size limit")
        if path.startswith(DOWNLOAD_DIRECTORY + "/") and not member.is_dir():
            require(path == expected_package, "ZIP contains a stale or unexpected download")
        folded[normalized] = member.is_dir()
        found[name] = member
    for normalized in folded:
        parts = normalized.split("/")
        require(all(folded.get("/".join(parts[:index]), True) for index in range(1, len(parts))),
                "ZIP contains a file used as a directory")
    for required in (expected_package, MANIFEST_PATH):
        require(required in found and not found[required].is_dir(), f"ZIP lacks the expected file: {required}")
    return found


def read_member(archive, member, limit, output=None):
    require(0 < member.file_size <= limit, "Selected ZIP member has an invalid size")
    digest, total, chunks = hashlib.sha256(), 0, []
    with archive.open(member) as source:
        for block in iter(lambda: source.read(CHUNK_BYTES), b""):
            total += len(block)
            require(total <= limit and total <= member.file_size, "ZIP member expands beyond its declared size")
            digest.update(block)
            if output is not None:
                output.write(block)
            else:
                chunks.append(block)
    require(total == member.file_size, "ZIP member ended before its declared size")
    return total, digest.hexdigest(), b"".join(chunks)


def validate_inventory_files(inventory, platform):
    entries = inventory.get("files")
    require(isinstance(entries, list) and 0 < len(entries) <= MAX_MEMBERS,
            "Native inventory has an invalid resource count")
    names = set()
    for raw in entries:
        entry = mapping(raw, "Native resource entry")
        name = entry.get("path")
        require(isinstance(name, str) and name and len(name) <= 2048 and "\\" not in name
                and not name.startswith("/") and not any(ord(char) < 32 or ord(char) == 127 for char in name)
                and all(part not in ("", ".", "..") and ":" not in part and part.rstrip(" .") == part
                        for part in name.split("/")), "Native inventory contains an unsafe resource path")
        require(name not in names, "Native inventory contains duplicate resource paths")
        names.add(name)
        require(type(entry.get("size")) is int and 0 <= entry["size"] <= MAX_MEMBER_BYTES,
                "Native inventory contains an invalid resource size")
        require(isinstance(entry.get("sha256"), str) and re.fullmatch(r"[0-9a-f]{64}", entry["sha256"]),
                "Native inventory contains an invalid resource checksum")
    suffix = ".exe" if platform["os"] == "windows" else ""
    required = {"LICENSE", "NOTICE", "DATA-AND-UPGRADES.md", "TEAMS-AND-USAGE.md", "AGENT-WORKBENCH.md", "HARNESS-GUIDE.md", "COLLABORATION-GUIDE.md",
                "notices/java/index.json", "third-party/index.json", "server/execvori-server.jar",
                "cli/execvori-cli.jar", f"runtime/bin/java{suffix}"}
    require(required <= names and any(name.startswith("runtime/legal/") for name in names),
            "Native inventory lacks required application, notice or operating-guide resources")


def stage_package(directory, artifact, platform, product, source_revision, destination):
    filename = f"EX-Pilot-{product['releaseVersion']}-{platform['suffix']}"
    package_path = f"{DOWNLOAD_DIRECTORY}/{filename}"
    with regular_file(directory / f"{artifact['id']}.zip", MAX_ZIP_BYTES) as source:
        require(file_hash(source) == (artifact["bytes"], artifact["sha256"]), "Artifact ZIP size or digest differs from official metadata")
        source.seek(0)
        with zipfile.ZipFile(source) as archive:
            members = safe_members(archive, package_path)
            _, inventory_digest, raw = read_member(archive, members[MANIFEST_PATH], MAX_INVENTORY_BYTES)
            inventory = decode_json(raw, "native inventory")
            for field, expected in {"formatVersion": 1, "product": product["product"],
                                    "version": product["releaseVersion"], "os": platform["os"],
                                    "arch": platform["arch"], "buildRevision": source_revision}.items():
                require(inventory.get(field) == expected and (field != "formatVersion" or type(inventory[field]) is int),
                        f"Native inventory has the wrong {field}")
            validate_inventory_files(inventory, platform)
            with (destination / filename).open("xb") as output:
                size, digest, _ = read_member(archive, members[package_path], MAX_MEMBER_BYTES, output)
        require(file_hash(source) == (artifact["bytes"], artifact["sha256"]), "Artifact ZIP changed during assembly")
    return {"file": filename, "os": platform["os"], "arch": platform["arch"], "bytes": size,
            "sha256": digest, "buildRevision": source_revision, "inventorySha256": inventory_digest,
            "artifact": artifact}


def assemble(*, source, core_run, core_jobs, native_run, native_jobs, artifacts, artifact_directory, output):
    require(isinstance(source, str) and re.fullmatch(r"[0-9a-f]{40}", source), "Source must be a full lowercase Git commit SHA")
    require(not output.exists() and not output.is_symlink(), "Output already exists; choose a new candidate directory")
    require(output.parent.is_dir() and not output.parent.is_symlink(), "Output parent must be an existing regular directory")
    require(artifact_directory.is_dir() and not artifact_directory.is_symlink(), "Artifact directory must be a regular directory")
    product = product_identity()
    values, input_hashes = {}, {}
    paths = {"coreRun": core_run, "coreJobs": core_jobs, "nativeRun": native_run,
             "nativeJobs": native_jobs, "nativeArtifacts": artifacts}
    for name, path in paths.items():
        values[name], input_hashes[name] = read_json(path)
    core = validate_run(values["coreRun"], source, "core")
    native = validate_run(values["nativeRun"], source, "native")
    require(core["id"] != native["id"], "Core and native runs must have distinct identities")
    core["jobs"] = validate_jobs(values["coreJobs"], core, "core")
    native["jobs"] = validate_jobs(values["nativeJobs"], native, "native")
    selected = validate_artifacts(values["nativeArtifacts"], native, product)
    with tempfile.TemporaryDirectory(prefix=".ex-pilot-candidate-", dir=output.parent) as temporary:
        stage = Path(temporary)
        packages = [stage_package(artifact_directory, artifact, platform, product, source, stage)
                    for artifact, platform in selected]
        manifest = {"formatVersion": 1, "product": "EX Pilot", "applicationVersion": product["version"],
                    "releaseVersion": product["releaseVersion"], "milestone": product["milestone"],
                    "channel": "DEVELOPMENT", "prerelease": True, "signed": False, "notarized": False,
                    "automaticUpdates": False, "repository": REPOSITORY, "sourceRevision": source,
                    "sourceBranch": "master", "runs": {"core": core, "native": native},
                    "evidenceInputs": input_hashes, "packages": packages}
        raw = (json.dumps(manifest, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode("utf-8")
        (stage / "release-manifest.json").write_bytes(raw)
        checksums = {package["file"]: package["sha256"] for package in packages}
        checksums["release-manifest.json"] = hashlib.sha256(raw).hexdigest()
        (stage / "SHA256SUMS").write_text("".join(f"{digest}  {name}\n" for name, digest in sorted(checksums.items())), encoding="utf-8", newline="\n")
        # Reserve the final directory exclusively. Hard links publish complete files without
        # overwriting an existing path. A filesystem error remains a failure, never a partial success.
        output.mkdir(mode=0o755)
        for path in sorted(stage.iterdir()):
            os.link(path, output / path.name)
    return manifest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", required=True, help="Exact successful push-to-master commit SHA")
    for name in ("core-run", "core-jobs", "native-run", "native-jobs", "artifacts", "artifact-directory", "output"):
        parser.add_argument(f"--{name}", required=True, type=Path)
    arguments = vars(parser.parse_args())
    try:
        manifest = assemble(**arguments)
    except (OSError, ValueError, zipfile.BadZipFile, RuntimeError) as error:
        parser.exit(1, f"Preview assembly refused: {error}\n")
    print(json.dumps({"output": str(arguments["output"]), "sourceRevision": manifest["sourceRevision"],
                      "applicationVersion": manifest["applicationVersion"], "channel": manifest["channel"],
                      "packages": [{key: package[key] for key in ("file", "bytes", "sha256")} for package in manifest["packages"]]}, indent=2))


if __name__ == "__main__":
    main()
