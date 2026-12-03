#!/usr/bin/env python3
"""Exercise draft-only publication boundaries without GitHub credentials or network calls."""

import copy
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import publish_preview as publication


SOURCE = "a" * 40
TAG = "v0.16.0-preview.1"


class FakeGitHub:
    def __init__(self):
        self.calls = []
        self.assets = []
        self.content = {}
        self.release = None
        self.existing_tag = False
        self.existing_release = False
        self.existing_draft = False
        self.preflight_error = None
        self.create_error = False
        self.fail_upload = None
        self.bad_digest = False
        self.missing_digest = False
        self.bad_download = False
        self.become_public = False
        self.concurrent_tag_source = None

    def get(self, endpoint):
        self.calls.append(("GET", endpoint))
        prefix = f"repos/{publication.REPOSITORY}"
        if endpoint == prefix:
            return {"full_name": publication.REPOSITORY, "id": publication.REPOSITORY_ID,
                    "default_branch": "master"}
        if "/compare/" in endpoint:
            return {"status": "ahead", "merge_base_commit": {"sha": SOURCE}}
        if "/git/ref/tags/" in endpoint:
            if self.release is not None and self.concurrent_tag_source is not None:
                return {"ref": "refs/tags/" + TAG,
                        "object": {"type": "commit", "sha": self.concurrent_tag_source}}
            if self.preflight_error is not None:
                raise publication.ApiError("GET", endpoint, self.preflight_error)
            if self.existing_tag:
                return {"ref": "refs/tags/" + TAG}
            raise publication.ApiError("GET", endpoint, 404)
        if "/releases/tags/" in endpoint:
            if self.existing_release:
                return {"tag_name": TAG}
            raise publication.ApiError("GET", endpoint, 404)
        if "/releases?" in endpoint:
            return [{"tag_name": TAG, "draft": True}] if self.existing_draft else []
        if endpoint == f"{prefix}/releases/123/assets?per_page=100":
            result = copy.deepcopy(self.assets)
            if self.bad_digest:
                result[0]["digest"] = "sha256:" + "0" * 64
            if self.missing_digest:
                result[0]["digest"] = None
            return result
        if endpoint == f"{prefix}/releases/123":
            result = copy.deepcopy(self.release)
            if self.become_public:
                result["draft"] = False
            return result
        raise AssertionError(f"Unexpected API call: {endpoint}")

    def create(self, payload):
        self.calls.append(("CREATE", copy.deepcopy(payload)))
        if self.create_error:
            raise publication.ApiError("POST", "releases")
        self.release = {**payload, "id": 123, "published_at": None,
                        "url": f"{publication.API}/releases/123",
                        "assets_url": f"{publication.API}/releases/123/assets",
                        "upload_url": f"https://uploads.github.com/repos/{publication.REPOSITORY}/releases/123/assets{{?name,label}}",
                        "html_url": f"{publication.WEB}/releases/tag/untagged-draft-123", "assets": []}
        return copy.deepcopy(self.release)

    def upload(self, release_id, name, path):
        self.calls.append(("UPLOAD", release_id, name))
        if self.fail_upload == len(self.assets) + 1:
            raise publication.ApiError("POST", f"upload {name}")
        raw = path.read_bytes()
        identifier = 1000 + len(self.assets)
        entry = {"id": identifier, "name": name, "state": "uploaded", "size": len(raw),
                 "digest": "sha256:" + hashlib.sha256(raw).hexdigest(),
                 "url": f"{publication.API}/releases/assets/{identifier}"}
        self.assets.append(entry)
        self.content[identifier] = raw
        return copy.deepcopy(entry)

    def download(self, asset_id, destination):
        self.calls.append(("DOWNLOAD", asset_id))
        raw = self.content[asset_id]
        destination.write_bytes(raw + b"corrupt" if self.bad_download else raw)


class DraftPublicationTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.candidate = self.root / "candidate"
        self.candidate.mkdir()
        packages = []
        for index, target in enumerate(publication.PLATFORMS):
            name = f"EX-Pilot-0.16.0-{target['suffix']}"
            raw = f"verified native package {index}".encode("ascii")
            (self.candidate / name).write_bytes(raw)
            packages.append({"file": name, "os": target["os"], "arch": target["arch"],
                             "bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest(),
                             "buildRevision": SOURCE})
        self.manifest = {"formatVersion": 1, "product": "EX Pilot", "repository": publication.REPOSITORY,
                         "applicationVersion": "0.16.0-SNAPSHOT", "releaseVersion": "0.16.0", "milestone": "M16",
                         "channel": "DEVELOPMENT", "prerelease": True, "signed": False, "notarized": False,
                         "automaticUpdates": False, "sourceRevision": SOURCE, "sourceBranch": "master",
                         "packages": packages, "runs": {}}
        for identifier, kind, filename in ((1, "core", "ci.yml"), (2, "native", "desktop.yml")):
            self.manifest["runs"][kind] = {"id": identifier, "sourceRevision": SOURCE,
                                          "workflow": f".github/workflows/{filename}",
                                          "url": f"{publication.WEB}/actions/runs/{identifier}"}
        self.save_manifest()
        self.notes = self.root / "notes.md"
        self.notes.write_text("# EX Pilot 0.16.0\n\nDEVELOPMENT: unsigned development preview.\n", encoding="utf-8")
        self.api = FakeGitHub()

    def save_manifest(self):
        (self.candidate / "release-manifest.json").write_text(json.dumps(self.manifest) + "\n", encoding="utf-8")
        names = {package["file"] for package in self.manifest["packages"]} | {"release-manifest.json"}
        (self.candidate / "SHA256SUMS").write_text("".join(
            f"{hashlib.sha256((self.candidate / name).read_bytes()).hexdigest()}  {name}\n" for name in sorted(names)),
            encoding="ascii")

    def publish(self, **overrides):
        return publication.publish(**{"candidate": self.candidate, "source": SOURCE, "tag": TAG,
                                       "notes": self.notes, "api": self.api, **overrides})

    def assert_no_mutations(self):
        self.assertFalse(any(call[0] in ("CREATE", "UPLOAD") for call in self.api.calls))

    def test_success_creates_only_draft_with_exact_assets_and_source(self):
        result = self.publish()
        creates = [call[1] for call in self.api.calls if call[0] == "CREATE"]
        self.assertEqual(len(creates), 1)
        self.assertIs(creates[0]["draft"], True)
        self.assertIs(creates[0]["prerelease"], True)
        self.assertEqual(creates[0]["target_commitish"], SOURCE)
        self.assertEqual(creates[0]["make_latest"], "false")
        expected = {package["file"] for package in self.manifest["packages"]} | {
            "SHA256SUMS", "release-manifest.json", "RELEASE-NOTES.md", "LICENSE", "NOTICE"}
        self.assertEqual({item["file"] for item in result["assets"]}, expected)
        self.assertEqual(len(result["assets"]), len(publication.PLATFORMS) + 5)
        self.assertEqual({item["verification"] for item in result["assets"]}, {"server-sha256"})
        self.assertIs(result["draft"], True)
        self.assertEqual(set(path.name for path in self.candidate.iterdir()), expected - {"RELEASE-NOTES.md", "LICENSE", "NOTICE"})

    def test_invalid_source_version_tag_and_manifest_are_preflight_failures(self):
        for overrides in ({"source": "main"}, {"source": "b" * 40}, {"tag": "v0.16.0"},
                          {"tag": "v0.13.0-preview.1"}, {"tag": "v0.16.0-preview.0"},
                          {"tag": "v0.16.0-preview.1\n--publish"}):
            with self.subTest(overrides=overrides), self.assertRaises(ValueError):
                self.publish(**overrides)
        self.assertEqual(self.api.calls, [])
        self.manifest["channel"] = "STABLE"
        self.save_manifest()
        with self.assertRaises(ValueError):
            self.publish()
        self.assert_no_mutations()

    def test_package_tamper_and_checksum_tamper_fail_before_network(self):
        package = self.candidate / self.manifest["packages"][0]["file"]
        original = package.read_bytes()
        package.write_bytes(b"tampered")
        with self.assertRaises(ValueError):
            self.publish()
        package.write_bytes(original)
        with (self.candidate / "SHA256SUMS").open("ab") as output:
            output.write(b"unexpected checksum entry\n")
        with self.assertRaises(ValueError):
            self.publish()
        self.assertEqual(self.api.calls, [])

    def test_extra_file_and_symlink_candidate_are_refused(self):
        extra = self.candidate / "run-me.exe"
        extra.write_bytes(b"not a release asset")
        with self.assertRaises(ValueError):
            self.publish()
        extra.unlink()
        link = self.root / "candidate-link"
        try:
            link.symlink_to(self.candidate, target_is_directory=True)
        except OSError:
            self.skipTest("Host does not allow symlink fixtures")
        with self.assertRaises(ValueError):
            self.publish(candidate=link)
        self.assertEqual(self.api.calls, [])

    def test_malformed_notes_are_refused(self):
        for raw in (b"EX Pilot 0.16.0 stable\n", b"EX Pilot 0.16.0 DEVELOPMENT\x00", b"\xff"):
            self.notes.write_bytes(raw)
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                self.publish()
        self.assertEqual(self.api.calls, [])

    def test_symlinked_package_and_notes_are_refused(self):
        package = self.candidate / self.manifest["packages"][0]["file"]
        real = self.root / "real-package"
        package.rename(real)
        try:
            package.symlink_to(real)
        except OSError:
            self.skipTest("Host does not allow symlink fixtures")
        with self.assertRaises(ValueError):
            self.publish()
        package.unlink()
        real.rename(package)
        notes_link = self.root / "notes-link.md"
        notes_link.symlink_to(self.notes)
        with self.assertRaises(ValueError):
            self.publish(notes=notes_link)
        self.assertEqual(self.api.calls, [])

    def test_existing_tag_public_release_or_draft_is_not_overwritten(self):
        for field in ("existing_tag", "existing_release", "existing_draft"):
            self.api = FakeGitHub()
            setattr(self.api, field, True)
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.publish()
            self.assert_no_mutations()

    def test_network_and_permission_errors_are_not_not_found(self):
        for status in (403, 429, 500):
            self.api = FakeGitHub()
            self.api.preflight_error = status
            with self.subTest(status=status), self.assertRaises(publication.ApiError):
                self.publish()
            self.assert_no_mutations()

    def test_uncertain_create_has_no_retry_or_deletion(self):
        self.api.create_error = True
        with self.assertRaisesRegex(publication.PublicationIncomplete, "possible newly created draft"):
            self.publish()
        self.assertEqual(len([call for call in self.api.calls if call[0] == "CREATE"]), 1)
        self.assertFalse(any(call[0] == "UPLOAD" for call in self.api.calls))

    def test_partial_upload_preserves_draft_and_does_not_retry(self):
        self.api.fail_upload = 2
        with self.assertRaisesRegex(publication.PublicationIncomplete, "draft 123"):
            self.publish()
        self.assertIs(self.api.release["draft"], True)
        self.assertEqual(len(self.api.assets), 1)
        self.assertEqual(len([call for call in self.api.calls if call[0] == "UPLOAD"]), 2)
        self.assertFalse(any(call[0] in ("PATCH", "DELETE") for call in self.api.calls))

    def test_wrong_uploaded_digest_and_public_state_refuse_success(self):
        for field in ("bad_digest", "become_public"):
            self.api = FakeGitHub()
            setattr(self.api, field, True)
            with self.subTest(field=field), self.assertRaises(publication.PublicationIncomplete):
                self.publish()

    def test_missing_server_digest_is_verified_by_actual_download(self):
        self.api.missing_digest = True
        result = self.publish()
        self.assertEqual(len([call for call in self.api.calls if call[0] == "DOWNLOAD"]), 1)
        self.assertIn("download-sha256", {asset["verification"] for asset in result["assets"]})
        self.api = FakeGitHub()
        self.api.missing_digest = self.api.bad_download = True
        with self.assertRaises(publication.PublicationIncomplete):
            self.publish()

    def test_concurrent_tag_must_point_to_the_selected_build(self):
        self.api.concurrent_tag_source = "b" * 40
        with self.assertRaisesRegex(publication.PublicationIncomplete, "different source"):
            self.publish()
        self.api = FakeGitHub()
        self.api.concurrent_tag_source = SOURCE
        self.assertIs(self.publish()["draft"], True)


class CliTransportTests(unittest.TestCase):
    def test_explicit_http_status_preserves_404_and_403(self):
        for status in (404, 403):
            result = subprocess.CompletedProcess([], 1, f"HTTP/2.0 {status} Failure\r\nContent-Type: application/json\r\n\r\n{{\"message\":\"error\"}}".encode())
            with self.subTest(status=status), patch("publish_preview.subprocess.run", return_value=result):
                with self.assertRaises(publication.ApiError) as caught:
                    publication.GitHubCli().get("repos/xzcode/ex-pilot/git/ref/tags/test")
                self.assertEqual(caught.exception.status, status)

    def test_transport_failure_without_http_status_stays_unknown(self):
        result = subprocess.CompletedProcess([], 1, b"")
        with patch("publish_preview.subprocess.run", return_value=result):
            with self.assertRaises(publication.ApiError) as caught:
                publication.GitHubCli().get("repos/xzcode/ex-pilot")
        self.assertIsNone(caught.exception.status)

    def test_creation_uses_json_stdin_and_never_a_shell_or_token_argument(self):
        result = subprocess.CompletedProcess([], 0, b"HTTP/2.0 201 Created\r\n\r\n{\"id\":123}")
        with patch("publish_preview.subprocess.run", return_value=result) as run:
            self.assertEqual(publication.GitHubCli().create({"draft": True, "prerelease": True}), {"id": 123})
        args, kwargs = run.call_args
        self.assertIsInstance(args[0], list)
        self.assertNotIn("shell", kwargs)
        self.assertIn("--input", args[0])
        self.assertEqual(json.loads(kwargs["input"]), {"draft": True, "prerelease": True})
        self.assertFalse(any("token" in value.lower() for value in args[0]))


if __name__ == "__main__":
    unittest.main()
