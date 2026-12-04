#!/usr/bin/env python3
"""Exercise request authority, metadata refusal and exact artifact downloads without credentials."""

import copy
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import Mock

import fetch_preview_inputs as preview
import release_candidate
from test_release_candidate import Fixture


class FakeGitHub:
    def __init__(self, fixture, corrupt=False):
        self.fixture = fixture
        self.requests = []
        self.downloads = []
        self.corrupt = corrupt

    def json(self, path):
        self.requests.append(path)
        values = self.fixture.documents
        core = values["coreRun"]["id"]
        native = values["nativeRun"]["id"]
        routes = {f"actions/runs/{core}": "coreRun",
                  f"actions/runs/{core}/jobs?filter=latest&per_page=100": "coreJobs",
                  f"actions/runs/{native}": "nativeRun",
                  f"actions/runs/{native}/jobs?filter=latest&per_page=100": "nativeJobs",
                  f"actions/runs/{native}/artifacts?per_page=100": "nativeArtifacts"}
        data = values[routes[path]]
        return data, json.dumps(data).encode("utf-8")

    def archive(self, identifier, destination, expected_size):
        self.downloads.append(identifier)
        shutil.copyfile(self.fixture.zips[identifier], destination)
        if self.corrupt:
            raw = bytearray(destination.read_bytes())
            raw[len(raw) // 2] ^= 1
            destination.write_bytes(raw)
        if destination.stat().st_size != expected_size:
            raise AssertionError("The fetcher did not retain the official ZIP size")


class PreviewInputsTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        (self.root / "fixture").mkdir()
        self.fixture = Fixture(self.root / "fixture")
        self.request = {"formatVersion": 1, "mode": "draft-preview", "sourceSha": "a" * 40,
                        "coreRunId": self.fixture.documents["coreRun"]["id"],
                        "nativeRunId": self.fixture.documents["nativeRun"]["id"],
                        "tag": "v0.17.0-preview.1"}

    def tearDown(self):
        self.temporary.cleanup()

    def fetch(self, api=None):
        return preview.fetch(self.request, trusted_revision="b" * 40,
                             output=self.root / "inputs", api=api or FakeGitHub(self.fixture),
                             ancestry=lambda source, trusted: None)

    def test_refuses_public_mode_ambiguous_ids_and_injected_parameters(self):
        invalid = [("mode", "publish"), ("formatVersion", True), ("coreRunId", True),
                   ("nativeRunId", -1), ("sourceSha", "a" * 40 + "\necho unsafe"),
                   ("tag", "v0.17.0"), ("tag", "v0.13.0-preview.1"),
                   ("tag", "v0.17.0-preview.1; echo unsafe")]
        for key, value in invalid:
            request = {**self.request, key: value}
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                preview.validate_request(request, "0.17.0")
        with self.assertRaises(ValueError):
            preview.validate_request({**self.request, "allowUnverified": True}, "0.17.0")
        with self.assertRaises(ValueError):
            preview.validate_request({**self.request, "nativeRunId": self.request["coreRunId"]}, "0.17.0")

    def test_ancestry_and_git_errors_refuse_untrusted_source(self):
        command = Mock(return_value=subprocess.CompletedProcess([], 1))
        with self.assertRaisesRegex(ValueError, "not an ancestor"):
            preview.check_ancestry("a" * 40, "b" * 40, command=command)
        self.assertEqual(command.call_args.args[0],
                         ["git", "merge-base", "--is-ancestor", "a" * 40, "b" * 40])
        command.return_value.returncode = 128
        with self.assertRaises(ValueError):
            preview.check_ancestry("a" * 40, "b" * 40, command=command)

    def test_retains_official_json_and_exact_zip_bytes(self):
        api = FakeGitHub(self.fixture)
        result = self.fetch(api)
        self.assertEqual(result["publisherRevision"], "b" * 40)
        self.assertEqual(len(api.downloads), len(self.fixture.zips))
        for identifier, original in self.fixture.zips.items():
            self.assertEqual((self.root / "inputs/artifacts" / f"{identifier}.zip").read_bytes(),
                             original.read_bytes())
        saved = json.loads((self.root / "inputs/native-run.json").read_text())
        self.assertEqual(saved, self.fixture.documents["nativeRun"])
        directory = self.root / "inputs"
        assembled = release_candidate.assemble(
            source=self.request["sourceSha"], core_run=directory / "core-run.json",
            core_jobs=directory / "core-jobs.json", native_run=directory / "native-run.json",
            native_jobs=directory / "native-jobs.json", artifacts=directory / "native-artifacts.json",
            artifact_directory=directory / "artifacts", output=self.root / "candidate")
        self.assertEqual(assembled["sourceRevision"], self.request["sourceSha"])
        for name, original in self.fixture.package_bytes.items():
            self.assertEqual((self.root / "candidate" / name).read_bytes(), original)

    def test_unsuccessful_or_foreign_evidence_never_downloads_archives(self):
        original = copy.deepcopy(self.fixture.documents["coreRun"])
        for field, value in [("conclusion", "failure"), ("event", "pull_request"),
                             ("head_sha", "c" * 40)]:
            self.fixture.documents["coreRun"] = {**original, field: value}
            api = FakeGitHub(self.fixture)
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.fetch(api)
            self.assertEqual(api.downloads, [])
            self.assertFalse((self.root / "inputs").exists())

    def test_digest_mismatch_retains_failed_input_without_a_success_receipt(self):
        with self.assertRaisesRegex(ValueError, "SHA-256 differs"):
            self.fetch(FakeGitHub(self.fixture, corrupt=True))
        self.assertFalse((self.root / "inputs/request.json").exists())
        self.assertTrue(any((self.root / "inputs/artifacts").iterdir()))

    def test_existing_destination_is_never_reused(self):
        destination = self.root / "inputs"
        destination.mkdir()
        (destination / "operator-note").write_text("retained")
        api = FakeGitHub(self.fixture)
        with self.assertRaises(ValueError):
            self.fetch(api)
        self.assertEqual(api.requests, [])
        self.assertEqual((destination / "operator-note").read_text(), "retained")


if __name__ == "__main__":
    unittest.main()
