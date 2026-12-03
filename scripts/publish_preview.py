#!/usr/bin/env python3
"""Verify a candidate and create an EX Pilot draft prerelease, never a public release.

Authentication belongs to the GitHub CLI (GH_TOKEN in Actions). This script never reads tokens,
overwrites releases/assets, deletes a partial draft, or retries an uncertain mutation.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import tempfile
from urllib.parse import quote, urlsplit

from release_candidate import (API, CHUNK_BYTES, MAX_JSON_BYTES, MAX_MEMBER_BYTES, PLATFORMS,
                               REPOSITORY, REPOSITORY_ID, ROOT, WEB, decode_json,
                               product_identity, require)


MAX_NOTES_BYTES = 256 * 1024
API_VERSION = "2022-11-28"


class ApiError(RuntimeError):
    def __init__(self, method, endpoint, status=None):
        self.status = status
        description = f"HTTP {status}" if status is not None else "no confirmed HTTP response"
        super().__init__(f"GitHub {method} {endpoint}: {description}")


class PublicationIncomplete(RuntimeError):
    """A mutation may have succeeded; preserve the remote draft for explicit inspection."""


def sha256_file(path, limit=MAX_MEMBER_BYTES):
    before = path.lstat()
    require(stat.S_ISREG(before.st_mode) and 0 < before.st_size <= limit,
            f"Expected a bounded regular file: {path.name}")
    digest, size = hashlib.sha256(), 0
    with path.open("rb") as source:
        opened = os.fstat(source.fileno())
        require((before.st_dev, before.st_ino, before.st_size) ==
                (opened.st_dev, opened.st_ino, opened.st_size), f"File changed while opening: {path.name}")
        for block in iter(lambda: source.read(CHUNK_BYTES), b""):
            size += len(block)
            require(size <= limit, f"File exceeds its limit: {path.name}")
            digest.update(block)
        final = os.fstat(source.fileno())
    require(size == before.st_size and (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) ==
            (final.st_dev, final.st_ino, final.st_size, final.st_mtime_ns), f"File changed while reading: {path.name}")
    return {"bytes": size, "sha256": digest.hexdigest()}


def bounded_bytes(path, limit):
    receipt = sha256_file(path, limit)
    raw = path.read_bytes()
    require(len(raw) == receipt["bytes"] and hashlib.sha256(raw).hexdigest() == receipt["sha256"],
            f"File changed while reading: {path.name}")
    return raw


def validate_notes(path, version):
    require(path.suffix.lower() == ".md", "Release notes must be a Markdown file")
    raw = bounded_bytes(path, MAX_NOTES_BYTES)
    try:
        notes = raw.decode("utf-8")
    except UnicodeDecodeError as error:
        raise ValueError("Release notes must be UTF-8") from error
    require(all(character in "\t\r\n" or (ord(character) >= 32 and ord(character) != 127)
                for character in notes), "Release notes contain control characters")
    require(all(label in notes for label in ("EX Pilot", version, "DEVELOPMENT")),
            "Release notes must identify EX Pilot, the package version and DEVELOPMENT channel")
    return raw, notes


def validate_candidate(candidate, source, tag, notes_path):
    require(isinstance(source, str) and re.fullmatch(r"[0-9a-f]{40}", source),
            "Source must be a full lowercase commit SHA")
    product = product_identity()
    version = product["releaseVersion"]
    require(isinstance(tag, str) and re.fullmatch(r"v" + re.escape(version) + r"-preview\.[1-9][0-9]{0,5}", tag),
            "Tag must match the current version and an explicit preview number")
    require(candidate.is_dir() and not candidate.is_symlink(), "Candidate must be a regular directory")
    names = {f"EX-Pilot-{version}-{target['suffix']}" for target in PLATFORMS}
    required = names | {"release-manifest.json", "SHA256SUMS"}
    entries = {path.name: path for path in candidate.iterdir()}
    require(set(entries) == required, "Candidate must contain exactly four packages, manifest and SHA256SUMS")
    receipts = {name: sha256_file(path, MAX_JSON_BYTES if name in
                ("release-manifest.json", "SHA256SUMS") else MAX_MEMBER_BYTES)
                for name, path in entries.items()}
    manifest = decode_json(bounded_bytes(entries["release-manifest.json"], MAX_JSON_BYTES), "release manifest")
    expected = {"formatVersion": 1, "product": "EX Pilot", "repository": REPOSITORY,
                "applicationVersion": product["version"], "releaseVersion": version,
                "milestone": product["milestone"], "channel": "DEVELOPMENT", "prerelease": True,
                "signed": False, "notarized": False, "automaticUpdates": False,
                "sourceRevision": source, "sourceBranch": "master"}
    for key, value in expected.items():
        require(type(manifest.get(key)) is type(value) and manifest[key] == value,
                f"Release manifest has the wrong {key}")
    packages = manifest.get("packages")
    require(isinstance(packages, list) and len(packages) == len(PLATFORMS), "Release manifest needs all four packages")
    seen = set()
    targets = {f"EX-Pilot-{version}-{target['suffix']}": target for target in PLATFORMS}
    for package in packages:
        require(isinstance(package, dict), "Invalid package entry")
        name = package.get("file")
        require(name in names and name not in seen, "Unexpected or duplicate package")
        seen.add(name)
        target = targets[name]
        require(package.get("os") == target["os"] and package.get("arch") == target["arch"]
                and package.get("buildRevision") == source, "Package target/source does not match")
        require(type(package.get("bytes")) is int and package["bytes"] == receipts[name]["bytes"]
                and package.get("sha256") == receipts[name]["sha256"], "Package size or SHA-256 does not match")
    runs = manifest.get("runs")
    require(isinstance(runs, dict) and set(runs) == {"core", "native"}, "Missing run provenance")
    for kind, filename in (("core", "ci.yml"), ("native", "desktop.yml")):
        run = runs[kind]
        require(isinstance(run, dict) and type(run.get("id")) is int and run["id"] > 0
                and run.get("sourceRevision") == source
                and run.get("workflow") == f".github/workflows/{filename}"
                and run.get("url") == f"{WEB}/actions/runs/{run['id']}", "Run provenance differs")
    require(runs["core"]["id"] != runs["native"]["id"], "Core and native run IDs must differ")
    checksum_names = names | {"release-manifest.json"}
    expected_checksums = "".join(f"{receipts[name]['sha256']}  {name}\n" for name in sorted(checksum_names)).encode("ascii")
    require(bounded_bytes(entries["SHA256SUMS"], MAX_JSON_BYTES) == expected_checksums,
            "SHA256SUMS must exactly describe the four packages and manifest")
    notes_raw, notes = validate_notes(notes_path, version)
    assets = {name: {"path": path, **receipts[name]} for name, path in entries.items()}
    assets["RELEASE-NOTES.md"] = {"bytes": len(notes_raw), "sha256": hashlib.sha256(notes_raw).hexdigest(), "raw": notes_raw}
    for name in ("LICENSE", "NOTICE"):
        raw = bounded_bytes(ROOT / name, MAX_NOTES_BYTES)
        assets[name] = {"bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest(), "raw": raw}
    return manifest, assets, notes


def parse_http(raw):
    """Parse gh api --include without treating a transport failure as a 404."""
    status = None
    while raw.startswith(b"HTTP/"):
        match = re.match(rb"HTTP/\S+ ([0-9]{3})[^\r\n]*(?:\r\n|\n)", raw)
        if not match:
            raise ValueError("Invalid HTTP status line")
        status = int(match.group(1))
        separator = b"\r\n\r\n" if b"\r\n\r\n" in raw else b"\n\n"
        header, found, raw = raw.partition(separator)
        require(bool(found) and len(header) < 128 * 1024, "Invalid HTTP headers")
    require(status is not None, "Missing HTTP response status")
    return status, raw


class GitHubCli:
    """Small injectable transport; command arguments never contain authentication values."""

    def request(self, method, endpoint, *, payload=None, upload=None):
        if endpoint.startswith(f"repos/{REPOSITORY}/") or endpoint == f"repos/{REPOSITORY}":
            endpoint = "https://api.github.com/" + endpoint
        parsed = urlsplit(endpoint)
        require(parsed.scheme == "https" and parsed.netloc in ("api.github.com", "uploads.github.com")
                and (parsed.path == f"/repos/{REPOSITORY}" or parsed.path.startswith(f"/repos/{REPOSITORY}/"))
                and not parsed.fragment, "GitHub endpoint is outside the fixed repository")
        command = ["gh", "api", "--hostname", "github.com", "--method", method, "--include",
                   "-H", "Accept: application/vnd.github+json", "-H", f"X-GitHub-Api-Version: {API_VERSION}"]
        request_bytes = None
        if payload is not None:
            request_bytes = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            command += ["-H", "Content-Type: application/json", "--input", "-"]
        elif upload is not None:
            command += ["-H", "Content-Type: application/octet-stream", "--input", str(upload)]
        command.append(endpoint)
        try:
            result = subprocess.run(command, input=request_bytes, stdout=subprocess.PIPE,
                                    stderr=subprocess.DEVNULL, timeout=600, check=False)
            status, body = parse_http(result.stdout)
        except (OSError, subprocess.TimeoutExpired, ValueError) as error:
            raise ApiError(method, endpoint) from error
        if result.returncode != 0 or not 200 <= status < 300:
            raise ApiError(method, endpoint, status)
        require(len(body) <= MAX_JSON_BYTES, "GitHub API response exceeds its limit")
        try:
            return json.loads(body.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as error:
            raise ApiError(method, endpoint, status) from error

    def get(self, endpoint):
        return self.request("GET", endpoint)

    def create(self, payload):
        return self.request("POST", f"repos/{REPOSITORY}/releases", payload=payload)

    def upload(self, release_id, name, path):
        endpoint = f"https://uploads.github.com/repos/{REPOSITORY}/releases/{release_id}/assets?name={quote(name, safe='')}"
        return self.request("POST", endpoint, upload=path)

    def download(self, asset_id, destination):
        command = ["gh", "api", "--hostname", "github.com", "--method", "GET",
                   "-H", "Accept: application/octet-stream", "-H", f"X-GitHub-Api-Version: {API_VERSION}",
                   f"{API}/releases/assets/{asset_id}"]
        try:
            with destination.open("xb") as output:
                result = subprocess.run(command, stdout=output, stderr=subprocess.DEVNULL, timeout=600, check=False)
            if result.returncode != 0:
                raise ApiError("GET", f"release asset {asset_id}")
        except (OSError, subprocess.TimeoutExpired) as error:
            raise ApiError("GET", f"release asset {asset_id}") from error


def absent(api, endpoint):
    try:
        api.get(endpoint)
    except ApiError as error:
        if error.status == 404:
            return
        raise
    raise ValueError("The requested tag/release already exists; it will not be overwritten")


def check_remote(api, source, tag):
    repository = api.get(f"repos/{REPOSITORY}")
    require(isinstance(repository, dict) and repository.get("full_name") == REPOSITORY
            and repository.get("id") == REPOSITORY_ID and repository.get("default_branch") == "master",
            "The GitHub repository identity differs")
    comparison = api.get(f"repos/{REPOSITORY}/compare/{source}...master")
    require(isinstance(comparison, dict) and comparison.get("status") in ("identical", "ahead")
            and comparison.get("merge_base_commit", {}).get("sha") == source,
            "The selected source is not an ancestor of current master")
    absent(api, f"repos/{REPOSITORY}/git/ref/tags/{tag}")
    absent(api, f"repos/{REPOSITORY}/releases/tags/{tag}")
    # The by-tag endpoint documents published releases. Search authenticated listings for drafts.
    for page in range(1, 101):
        releases = api.get(f"repos/{REPOSITORY}/releases?per_page=100&page={page}")
        require(isinstance(releases, list), "Invalid release listing")
        require(all(isinstance(release, dict) for release in releases), "Invalid release entry")
        require(not any(release.get("tag_name") == tag for release in releases),
                "A release or draft already uses this tag; it will not be overwritten")
        if len(releases) < 100:
            return
    raise ValueError("Could not completely inspect existing releases")


def validate_release(release, source, tag, release_id=None):
    require(isinstance(release, dict) and type(release.get("id")) is int and release["id"] > 0,
            "GitHub did not return a release identity")
    identifier = release["id"]
    require(release_id is None or identifier == release_id, "GitHub returned a different release")
    for key, value in {"tag_name": tag, "target_commitish": source, "draft": True,
                       "prerelease": True, "published_at": None,
                       "url": f"{API}/releases/{identifier}",
                       "assets_url": f"{API}/releases/{identifier}/assets",
                       "upload_url": f"https://uploads.github.com/repos/{REPOSITORY}/releases/{identifier}/assets{{?name,label}}"}.items():
        require(type(release.get(key)) is type(value) and release.get(key) == value,
                f"Release has the wrong {key}")
    url = urlsplit(release.get("html_url", ""))
    require(url.scheme == "https" and url.netloc == "github.com" and
            url.path.startswith(f"/{REPOSITORY}/releases/") and not url.query and not url.fragment,
            "Release HTML URL is not in the expected repository")
    return identifier, release["html_url"]


def verify_tag_target(api, source, tag):
    """A draft may not have created its tag yet; reject a concurrently created wrong target."""
    endpoint = f"repos/{REPOSITORY}/git/ref/tags/{tag}"
    try:
        reference = api.get(endpoint)
    except ApiError as error:
        if error.status == 404:
            return
        raise
    require(isinstance(reference, dict) and reference.get("ref") == f"refs/tags/{tag}",
            "Release tag reference differs")
    target = reference.get("object")
    for _ in range(8):
        require(isinstance(target, dict) and isinstance(target.get("sha"), str)
                and re.fullmatch(r"[0-9a-f]{40}", target["sha"]), "Invalid release tag object")
        if target.get("type") == "commit":
            require(target["sha"] == source, "Release tag points to a different source")
            return
        require(target.get("type") == "tag", "Release tag does not identify a commit")
        annotated = api.get(f"repos/{REPOSITORY}/git/tags/{target['sha']}")
        require(isinstance(annotated, dict) and annotated.get("sha") == target["sha"],
                "Annotated tag identity differs")
        target = annotated.get("object")
    raise ValueError("Release tag nesting exceeds the verification limit")


def snapshot_assets(assets, directory):
    result = {}
    for name, asset in assets.items():
        destination = directory / name
        with destination.open("xb") as output:
            if "raw" in asset:
                output.write(asset["raw"])
            else:
                # Source links and concurrent changes are rejected before the immutable upload copy.
                require(not asset["path"].is_symlink(), f"Upload source became a symlink: {name}")
                with asset["path"].open("rb") as source:
                    written = 0
                    for block in iter(lambda: source.read(CHUNK_BYTES), b""):
                        written += len(block)
                        require(written <= asset["bytes"], f"Upload source grew: {name}")
                        output.write(block)
        receipt = sha256_file(destination)
        require(receipt == {key: asset[key] for key in ("bytes", "sha256")},
                f"Asset changed before publication: {name}")
        result[name] = {"path": destination, **receipt}
    return result


def verify_assets(api, release_id, assets, directory):
    remote = api.get(f"repos/{REPOSITORY}/releases/{release_id}/assets?per_page=100")
    require(isinstance(remote, list) and len(remote) == len(assets), "Release asset count differs")
    seen, identifiers, receipts = set(), set(), []
    for entry in remote:
        require(isinstance(entry, dict), "Invalid release asset")
        name, identifier = entry.get("name"), entry.get("id")
        require(name in assets and name not in seen and type(identifier) is int and identifier > 0
                and identifier not in identifiers, "Unexpected or duplicate release asset")
        seen.add(name)
        identifiers.add(identifier)
        expected = assets[name]
        require(entry.get("state") == "uploaded" and type(entry.get("size")) is int
                and entry["size"] == expected["bytes"] and entry.get("url") == f"{API}/releases/assets/{identifier}",
                "Release asset identity/state/size differs")
        digest = entry.get("digest")
        if digest is not None:
            require(digest == f"sha256:{expected['sha256']}", "Uploaded asset SHA-256 differs")
            method = "server-sha256"
        else:
            destination = directory / f"verify-{identifier}"
            api.download(identifier, destination)
            require(sha256_file(destination) == {key: expected[key] for key in ("bytes", "sha256")},
                    "Downloaded asset SHA-256 differs")
            method = "download-sha256"
        receipts.append({"id": identifier, "file": name, "bytes": expected["bytes"],
                         "sha256": expected["sha256"], "verification": method})
    return sorted(receipts, key=lambda item: item["file"])


def publish(*, candidate, source, tag, notes, api=None):
    manifest, assets, body = validate_candidate(candidate, source, tag, notes)
    api = api or GitHubCli()
    with tempfile.TemporaryDirectory(prefix="ex-pilot-preview-upload-") as temporary:
        directory = Path(temporary)
        assets = snapshot_assets(assets, directory)
        check_remote(api, source, tag)
        payload = {"tag_name": tag, "target_commitish": source,
                   "name": f"EX Pilot {tag} — development preview",
                   "body": f"Development preview · DEVELOPMENT · unsigned / not notarized\n\nSource: `{source}`\n\n{body}",
                   "draft": True, "prerelease": True, "generate_release_notes": False, "make_latest": "false"}
        release_id, release_url = None, f"{WEB}/releases"
        try:
            release = api.create(payload)
            release_id, release_url = validate_release(release, source, tag)
            require(release.get("assets") == [], "New draft unexpectedly already contains assets")
            for name, asset in sorted(assets.items()):
                uploaded = api.upload(release_id, name, asset["path"])
                require(isinstance(uploaded, dict) and uploaded.get("name") == name
                        and uploaded.get("state") == "uploaded" and uploaded.get("size") == asset["bytes"],
                        "Upload did not confirm the expected asset")
            final = api.get(f"repos/{REPOSITORY}/releases/{release_id}")
            validate_release(final, source, tag, release_id)
            receipts = verify_assets(api, release_id, assets, directory)
            verify_tag_target(api, source, tag)
        except (OSError, ValueError, RuntimeError) as error:
            identity = f"draft {release_id}" if release_id is not None else "a possible newly created draft"
            raise PublicationIncomplete(f"Publication is incomplete or uncertain; preserve and inspect {identity} at "
                                        f"{release_url}. No retry, overwrite or deletion was attempted. {error}") from error
    return {"id": release_id, "url": release_url, "tag": tag, "draft": True, "prerelease": True,
            "sourceRevision": manifest["sourceRevision"], "assets": receipts}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--source", required=True)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--notes", type=Path, required=True)
    args = parser.parse_args()
    try:
        result = publish(**vars(args))
    except (OSError, ValueError, RuntimeError) as error:
        parser.exit(1, f"Draft preview creation stopped: {error}\n")
    print(json.dumps(result, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
