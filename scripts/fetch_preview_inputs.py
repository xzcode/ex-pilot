#!/usr/bin/env python3
"""Fetch exact successful master build evidence for a draft preview; never publish anything."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

from release_candidate import (API, MAX_JSON_BYTES, REPOSITORY, decode_json, product_identity,
                               read_json, require, validate_artifacts, validate_jobs, validate_run)


REQUEST_KEYS = {"formatVersion", "mode", "sourceSha", "coreRunId", "nativeRunId", "tag"}
SHA_PATTERN = r"[0-9a-f]{40}"


def validate_request(request, release_version):
    require(isinstance(request, dict) and set(request) == REQUEST_KEYS,
            "A preview request must contain exactly the documented fields")
    require(type(request["formatVersion"]) is int and request["formatVersion"] == 1
            and request["mode"] == "draft-preview", "Only a version-1 draft-preview request is supported")
    source = request["sourceSha"]
    require(isinstance(source, str) and re.fullmatch(SHA_PATTERN, source), "Source must be a full lowercase Git SHA")
    for field in ("coreRunId", "nativeRunId"):
        require(type(request[field]) is int and request[field] > 0, "Run IDs must be positive integers")
    require(request["coreRunId"] != request["nativeRunId"], "Core and native run IDs must differ")
    require(isinstance(request["tag"], str)
            and re.fullmatch(r"v" + re.escape(release_version) + r"-preview\.[1-9][0-9]{0,5}", request["tag"]),
            "Tag must identify this product version and an explicit preview number")
    return dict(request)


def check_ancestry(source, trusted_revision, command=subprocess.run):
    require(isinstance(trusted_revision, str) and re.fullmatch(SHA_PATTERN, trusted_revision),
            "Trusted checkout revision must be a full Git SHA")
    result = command(["git", "merge-base", "--is-ancestor", source, trusted_revision],
                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False, timeout=30)
    require(result.returncode == 0, "The selected build source is not an ancestor of this trusted checkout")


class GitHubReader:
    """Use the existing gh authentication without reading or printing its credential."""

    def json(self, path):
        result = subprocess.run(["gh", "api", "--hostname", "github.com", f"{API}/{path}"], check=False,
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=60)
        require(result.returncode == 0, f"GitHub metadata request failed: {path}")
        require(0 < len(result.stdout) <= MAX_JSON_BYTES, "GitHub metadata exceeds its size limit")
        return decode_json(result.stdout, path), result.stdout

    def archive(self, identifier, destination, expected_size):
        # A fresh private destination is retained if a download is interrupted, never silently reused.
        with destination.open("xb") as output:
            result = subprocess.run(["gh", "api", "--hostname", "github.com", f"{API}/actions/artifacts/{identifier}/zip"],
                                    check=False, stdout=output, stderr=subprocess.DEVNULL, timeout=300)
        require(result.returncode == 0, f"Artifact download failed: {identifier}")
        require(destination.stat().st_size == expected_size, f"Downloaded artifact size differs: {identifier}")


def fetch(request, *, trusted_revision, output, api=None, ancestry=check_ancestry):
    product = product_identity()
    request = validate_request(request, product["releaseVersion"])
    ancestry(request["sourceSha"], trusted_revision)
    require(not output.exists() and not output.is_symlink(), "Use a new preview-input directory")
    api = api or GitHubReader()
    metadata = {}
    for kind, field in (("core", "coreRunId"), ("native", "nativeRunId")):
        run_id = request[field]
        run, raw_run = api.json(f"actions/runs/{run_id}")
        validated = validate_run(run, request["sourceSha"], kind)
        require(validated["id"] == run_id, "GitHub returned a different workflow run")
        jobs, raw_jobs = api.json(f"actions/runs/{run_id}/jobs?filter=latest&per_page=100")
        validate_jobs(jobs, validated, kind)
        metadata[f"{kind}-run.json"] = raw_run
        metadata[f"{kind}-jobs.json"] = raw_jobs
        if kind == "native":
            artifacts, raw_artifacts = api.json(f"actions/runs/{run_id}/artifacts?per_page=100")
            selected = validate_artifacts(artifacts, validated, product)
            metadata["native-artifacts.json"] = raw_artifacts
    output.mkdir(mode=0o700, parents=True)
    downloads = output / "artifacts"
    downloads.mkdir(mode=0o700)
    for name, raw in metadata.items():
        with (output / name).open("xb") as target:
            target.write(raw)
    for artifact, _platform in selected:
        # validate_artifacts returns normalized metadata; support no caller-supplied URLs or filenames.
        identifier = artifact["id"]
        destination = downloads / f"{identifier}.zip"
        api.archive(identifier, destination, artifact["bytes"])
        checksum = hashlib.sha256()
        with destination.open("rb") as archive:
            for block in iter(lambda: archive.read(1024 * 1024), b""):
                checksum.update(block)
        require(checksum.hexdigest() == artifact["sha256"], f"Downloaded artifact SHA-256 differs: {identifier}")
    receipt = {**request, "repository": REPOSITORY, "publisherRevision": trusted_revision}
    (output / "request.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    return receipt


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--request", type=Path)
    parser.add_argument("--source")
    parser.add_argument("--core-run", type=int)
    parser.add_argument("--native-run", type=int)
    parser.add_argument("--tag")
    parser.add_argument("--trusted-revision", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    explicit = (args.source, args.core_run, args.native_run, args.tag)
    if args.request:
        require(not any(value is not None for value in explicit), "Do not mix a request file and explicit inputs")
        request, _ = read_json(args.request)
    else:
        require(all(value is not None for value in explicit), "All four explicit request inputs are required")
        request = {"formatVersion": 1, "mode": "draft-preview", "sourceSha": args.source,
                   "coreRunId": args.core_run, "nativeRunId": args.native_run, "tag": args.tag}
    receipt = fetch(request, trusted_revision=args.trusted_revision, output=args.output)
    if os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as destination:
            destination.write(f"source={receipt['sourceSha']}\ntag={receipt['tag']}\n")
    print(json.dumps(receipt, indent=2))


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f"Preview input preparation failed: {error}", file=sys.stderr)
        sys.exit(1)
