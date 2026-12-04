"""Targeted promotion-boundary tests with synthetic ZIPs, never application acceptance."""

from contextlib import contextmanager
import copy
import hashlib
import json
import os
from pathlib import Path
import stat
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import warnings
import zipfile

import release_candidate as candidate


class Fixture:
    """Reusable raw REST documents and byte-exact native ZIPs for offline tool tests."""

    def __init__(self, root, source="a" * 40):
        self.root, self.source = Path(root), source
        self.product = candidate.product_identity()
        self.directory = self.root / "artifacts"
        self.directory.mkdir()
        self.output = self.root / "candidate"
        self.documents = {}
        for kind, identifier in (("core", 1001), ("native", 1002)):
            run = {"id": identifier, "run_attempt": 1, "head_sha": source, "head_branch": "master",
                   "event": "push", "status": "completed", "conclusion": "success",
                   "path": f".github/workflows/{'ci' if kind == 'core' else 'desktop'}.yml",
                   "html_url": f"{candidate.WEB}/actions/runs/{identifier}",
                   "repository": {"id": candidate.REPOSITORY_ID, "full_name": candidate.REPOSITORY},
                   "head_repository": {"id": candidate.REPOSITORY_ID, "full_name": candidate.REPOSITORY}}
            jobs = []
            for index, platform in enumerate(candidate.PLATFORMS):
                job_id = identifier * 10 + index
                if kind == "core":
                    name = f"Java 21 / {platform['coreRunner']}"
                    family = "Windows" if platform["os"] == "windows" else "Linux/macOS"
                    steps = [*candidate.CORE_STEPS, f"Clean build and tests ({family})",
                             f"Packaged application smoke ({family})"]
                    if platform["os"] == "linux":
                        steps.append("Browser acceptance")
                else:
                    name = f"Desktop / {platform['runner']}"
                    steps = [*candidate.NATIVE_STEPS, platform["nativeGate"]]
                    if platform["os"] == "macos":
                        steps.extend(("Seal macOS application", "Exercise macOS DMG installation"))
                jobs.append({"id": job_id, "run_id": identifier, "run_attempt": 1, "head_sha": source,
                             "head_branch": "master", "status": "completed", "conclusion": "success",
                             "run_url": f"{candidate.API}/actions/runs/{identifier}", "name": name,
                             "html_url": f"{candidate.WEB}/actions/runs/{identifier}/job/{job_id}",
                             "runner_name": f"Fixture runner {index}",
                             "steps": [{"name": name, "status": "completed", "conclusion": "success"}
                                       for name in steps]})
            self.documents[f"{kind}Run"] = run
            self.documents[f"{kind}Jobs"] = {"total_count": len(candidate.PLATFORMS), "jobs": jobs}
        self.documents["nativeArtifacts"] = {"total_count": len(candidate.PLATFORMS), "artifacts": []}
        self.entries, self.zips, self.package_bytes = [], {}, {}
        for index, platform in enumerate(candidate.PLATFORMS):
            identifier = 2001 + index
            filename = f"EX-Pilot-{self.product['releaseVersion']}-{platform['suffix']}"
            package = (platform["os"].encode("ascii") + b"\x00\xff fixture package\n") * 31
            self.package_bytes[filename] = package
            suffix = ".exe" if platform["os"] == "windows" else ""
            resources = ["LICENSE", "NOTICE", "DATA-AND-UPGRADES.md", "TEAMS-AND-USAGE.md", "AGENT-WORKBENCH.md", "HARNESS-GUIDE.md", "COLLABORATION-GUIDE.md",
                         "notices/java/index.json", "third-party/index.json", "server/execvori-server.jar",
                         "cli/execvori-cli.jar", f"runtime/bin/java{suffix}", "runtime/legal/java.base/LICENSE"]
            inventory = {"formatVersion": 1, "product": self.product["product"],
                         "version": self.product["releaseVersion"], "os": platform["os"],
                         "arch": platform["arch"], "buildRevision": source,
                         "files": [{"path": name, "size": 7, "sha256": hashlib.sha256(b"fixture").hexdigest()}
                                   for name in resources]}
            self.entries.append([(f"{candidate.DOWNLOAD_DIRECTORY}/{filename}", package),
                                 (candidate.MANIFEST_PATH, json.dumps(inventory).encode("utf-8")),
                                 ("target/m12-desktop-smoke/result.json", b'{"fixtureOnly": true}')])
            artifact = {"id": identifier,
                        "name": f"ex-pilot-desktop-{self.product['milestone'].lower()}-{platform['runner']}",
                        "size_in_bytes": 1, "digest": "sha256:" + "0" * 64, "expired": False,
                        "url": f"{candidate.API}/actions/artifacts/{identifier}",
                        "archive_download_url": f"{candidate.API}/actions/artifacts/{identifier}/zip",
                        "workflow_run": {"id": 1002, "repository_id": candidate.REPOSITORY_ID,
                                         "head_repository_id": candidate.REPOSITORY_ID,
                                         "head_branch": "master", "head_sha": source}}
            self.documents["nativeArtifacts"]["artifacts"].append(artifact)
            self.zips[identifier] = self.directory / f"{identifier}.zip"
            self.rebuild_zip(index)
        self.paths = {name: self.root / f"{name}.json" for name in self.documents}
        self.arguments = {"source": source, "core_run": self.paths["coreRun"], "core_jobs": self.paths["coreJobs"],
                          "native_run": self.paths["nativeRun"], "native_jobs": self.paths["nativeJobs"],
                          "artifacts": self.paths["nativeArtifacts"], "artifact_directory": self.directory,
                          "output": self.output}
        self.flush()

    def refresh_digest(self, index):
        artifact = self.documents["nativeArtifacts"]["artifacts"][index]
        raw = self.zips[artifact["id"]].read_bytes()
        artifact["size_in_bytes"] = len(raw)
        artifact["digest"] = "sha256:" + hashlib.sha256(raw).hexdigest()

    def rebuild_zip(self, index, compression=zipfile.ZIP_DEFLATED):
        identifier = self.documents["nativeArtifacts"]["artifacts"][index]["id"]
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(self.zips[identifier], "w", compression=compression) as archive:
                for name, contents in self.entries[index]:
                    archive.writestr(name, contents)
        self.refresh_digest(index)

    def change_inventory(self, index, mutation):
        entries = self.entries[index]
        position = next(i for i, (name, _) in enumerate(entries) if name == candidate.MANIFEST_PATH)
        inventory = json.loads(entries[position][1])
        mutation(inventory)
        entries[position] = (candidate.MANIFEST_PATH, json.dumps(inventory).encode("utf-8"))
        self.rebuild_zip(index)

    def flush(self):
        for name, path in self.paths.items():
            path.write_text(json.dumps(self.documents[name]), encoding="utf-8")

    def assemble(self):
        self.flush()
        return candidate.assemble(**self.arguments)

    def cli(self, output=None):
        self.flush()
        arguments = {**self.arguments, "output": output or self.output}
        command = [sys.executable, str(Path(candidate.__file__))]
        for name, value in arguments.items():
            command.extend(["--" + name.replace("_", "-"), str(value)])
        return subprocess.run(command, text=True, encoding="utf-8", capture_output=True, timeout=30)


class ReleaseCandidateTest(unittest.TestCase):
    @contextmanager
    def fixture(self):
        with tempfile.TemporaryDirectory() as temporary:
            yield Fixture(Path(temporary))

    def refused(self, fixture, expression=None):
        fixture.flush()
        with self.assertRaises((ValueError, zipfile.BadZipFile)) as error:
            candidate.assemble(**fixture.arguments)
        if expression:
            self.assertRegex(str(error.exception), expression)
        self.assertFalse(fixture.output.exists(), "Invalid inputs must not publish a candidate")
        self.assertEqual(list(fixture.root.glob(".ex-pilot-candidate-*")), [])

    def test_byte_exact_complete_preview_and_checksums(self):
        with self.fixture() as fixture:
            source_zip_hashes = {identifier: hashlib.sha256(path.read_bytes()).hexdigest()
                                 for identifier, path in fixture.zips.items()}
            result = fixture.assemble()
            self.assertEqual(result["channel"], "DEVELOPMENT")
            self.assertEqual(result["applicationVersion"], fixture.product["version"])
            self.assertTrue(result["applicationVersion"].endswith("-SNAPSHOT"))
            self.assertTrue(result["prerelease"])
            self.assertFalse(result["signed"])
            self.assertFalse(result["notarized"])
            self.assertEqual(result["sourceRevision"], fixture.source)
            self.assertEqual({path.name for path in fixture.output.iterdir()},
                             {*fixture.package_bytes, "release-manifest.json", "SHA256SUMS"})
            for package in result["packages"]:
                actual = (fixture.output / package["file"]).read_bytes()
                self.assertEqual(actual, fixture.package_bytes[package["file"]])
                self.assertEqual(package["bytes"], len(actual))
                self.assertEqual(package["sha256"], hashlib.sha256(actual).hexdigest())
                self.assertEqual(package["buildRevision"], fixture.source)
            for line in (fixture.output / "SHA256SUMS").read_text(encoding="utf-8").splitlines():
                digest, filename = line.split("  ")
                self.assertEqual(hashlib.sha256((fixture.output / filename).read_bytes()).hexdigest(), digest)
            self.assertEqual(len((fixture.output / "SHA256SUMS").read_text().splitlines()), len(candidate.PLATFORMS) + 1)
            self.assertEqual(json.loads((fixture.output / "release-manifest.json").read_bytes()), result)
            self.assertEqual(source_zip_hashes, {identifier: hashlib.sha256(path.read_bytes()).hexdigest()
                                                for identifier, path in fixture.zips.items()})
            self.assertEqual(result["evidenceInputs"]["coreRun"]["sha256"],
                             hashlib.sha256(fixture.paths["coreRun"].read_bytes()).hexdigest())

    def test_cli_reports_success_and_propagates_failure(self):
        with self.fixture() as fixture:
            success = fixture.cli()
            self.assertEqual(success.returncode, 0, success.stderr)
            self.assertEqual(json.loads(success.stdout)["sourceRevision"], fixture.source)
            fixture.documents["nativeRun"]["conclusion"] = "failure"
            failure = fixture.cli(fixture.root / "failed")
            self.assertEqual(failure.returncode, 1)
            self.assertIn("wrong conclusion", failure.stderr)
            self.assertFalse((fixture.root / "failed").exists())

    def test_rejects_unaccepted_run_identity_and_source(self):
        mutations = {"head_sha": "b" * 40, "head_branch": "feature", "event": "pull_request",
                     "status": "in_progress", "conclusion": "failure", "path": ".github/workflows/other.yml",
                     "run_attempt": 0, "id": True, "html_url": "https://example.invalid/run"}
        for kind in ("coreRun", "nativeRun"):
            for field, value in mutations.items():
                with self.subTest(kind=kind, field=field), self.fixture() as fixture:
                    fixture.documents[kind][field] = value
                    self.refused(fixture)
            for repository in ("repository", "head_repository"):
                with self.subTest(kind=kind, repository=repository), self.fixture() as fixture:
                    fixture.documents[kind][repository]["full_name"] = "someone/ex-pilot"
                    self.refused(fixture, "different repository")

    def test_rejects_incomplete_duplicate_or_unexecuted_jobs(self):
        for kind in ("coreJobs", "nativeJobs"):
            for mutation in ("missing", "duplicate_name", "duplicate_id", "failed", "wrong_run", "wrong_sha",
                             "future_attempt", "no_runner", "no_steps", "skipped_gate", "duplicate_step"):
                with self.subTest(kind=kind, mutation=mutation), self.fixture() as fixture:
                    document = fixture.documents[kind]
                    job = document["jobs"][0]
                    if mutation == "missing":
                        document["jobs"].pop()
                    elif mutation == "duplicate_name":
                        document["jobs"][1]["name"] = job["name"]
                    elif mutation == "duplicate_id":
                        document["jobs"][1]["id"] = job["id"]
                    elif mutation == "failed":
                        job["conclusion"] = "failure"
                    elif mutation == "wrong_run":
                        job["run_id"] = 9999
                    elif mutation == "wrong_sha":
                        job["head_sha"] = "b" * 40
                    elif mutation == "future_attempt":
                        job["run_attempt"] = 2
                    elif mutation == "no_runner":
                        job["runner_name"] = ""
                    elif mutation == "no_steps":
                        job["steps"] = []
                    elif mutation == "skipped_gate":
                        # Last fixture gate is Linux browser acceptance or the actual extracted package lifecycle.
                        job["steps"][-1]["conclusion"] = "skipped"
                    else:
                        job["steps"].append(copy.deepcopy(job["steps"][0]))
                    self.refused(fixture)

    def test_both_macos_targets_must_pass_actual_dmg_installation(self):
        for index in (2, 3):
            with self.subTest(index=index), self.fixture() as fixture:
                job = fixture.documents["nativeJobs"]["jobs"][index]
                step = next(step for step in job["steps"] if step["name"] == "Exercise macOS DMG installation")
                step["conclusion"] = "skipped"
                self.refused(fixture, "Exercise macOS DMG installation")

    def test_allows_real_successful_jobs_carried_from_earlier_attempt(self):
        with self.fixture() as fixture:
            fixture.documents["coreRun"]["run_attempt"] = 2
            fixture.documents["coreJobs"]["jobs"][0]["run_attempt"] = 2
            result = fixture.assemble()
            self.assertEqual(result["runs"]["core"]["attempt"], 2)
            self.assertEqual([job["attempt"] for job in result["runs"]["core"]["jobs"]], [2, 1, 1, 1])

    def test_rejects_incomplete_or_foreign_artifact_metadata(self):
        mutations = ("missing", "duplicate", "extra", "expired", "digest", "size", "id", "url",
                     "run", "repository", "head_repository", "branch", "source")
        for mutation in mutations:
            with self.subTest(mutation=mutation), self.fixture() as fixture:
                document = fixture.documents["nativeArtifacts"]
                artifact = document["artifacts"][0]
                if mutation == "missing":
                    document["artifacts"].pop()
                elif mutation == "duplicate":
                    document["artifacts"][1] = copy.deepcopy(artifact)
                elif mutation == "extra":
                    document["artifacts"].append(copy.deepcopy(artifact))
                    document["total_count"] = len(candidate.PLATFORMS) + 1
                elif mutation == "expired":
                    artifact["expired"] = True
                elif mutation == "digest":
                    artifact["digest"] = None
                elif mutation == "size":
                    artifact["size_in_bytes"] = candidate.MAX_ZIP_BYTES + 1
                elif mutation == "id":
                    artifact["id"] = False
                elif mutation == "url":
                    artifact["archive_download_url"] = "https://example.invalid/archive.zip"
                else:
                    field, value = {"run": ("id", 9999), "repository": ("repository_id", 3),
                                    "head_repository": ("head_repository_id", 3), "branch": ("head_branch", "other"),
                                    "source": ("head_sha", "b" * 40)}[mutation]
                    artifact["workflow_run"][field] = value
                self.refused(fixture)

    def test_digest_size_and_late_platform_failure_never_publish_partial_candidate(self):
        for mutation in ("bytes", "declared_size", "declared_digest"):
            with self.subTest(mutation=mutation), self.fixture() as fixture:
                # Linux stages first; a rejected Windows package must still publish nothing.
                artifact = fixture.documents["nativeArtifacts"]["artifacts"][1]
                if mutation == "bytes":
                    with fixture.zips[artifact["id"]].open("ab") as output:
                        output.write(b"tampered")
                elif mutation == "declared_size":
                    artifact["size_in_bytes"] += 1
                else:
                    artifact["digest"] = "sha256:" + "0" * 64
                self.refused(fixture, "size or digest")

    def test_inventory_identity_and_required_delivery_materials(self):
        fields = {"formatVersion": True, "product": "Other product", "version": "99.0.0",
                  "os": "windows", "arch": "aarch64", "buildRevision": "b" * 40}
        for field, value in fields.items():
            with self.subTest(field=field), self.fixture() as fixture:
                fixture.change_inventory(0, lambda data: data.update({field: value}))
                self.refused(fixture, "Native inventory")
        for resource in ("LICENSE", "NOTICE", "DATA-AND-UPGRADES.md", "TEAMS-AND-USAGE.md",
                         "AGENT-WORKBENCH.md", "HARNESS-GUIDE.md", "COLLABORATION-GUIDE.md",
                         "notices/java/index.json", "third-party/index.json", "runtime/legal/java.base/LICENSE"):
            with self.subTest(resource=resource), self.fixture() as fixture:
                fixture.change_inventory(0, lambda data: data.update(files=[entry for entry in data["files"]
                                                                          if entry["path"] != resource]))
                self.refused(fixture, "required application, notice or operating-guide")
        for mutation in ("duplicate", "unsafe", "checksum", "size"):
            with self.subTest(mutation=mutation), self.fixture() as fixture:
                def mutate(data):
                    if mutation == "duplicate":
                        data["files"].append(copy.deepcopy(data["files"][0]))
                    else:
                        field, value = {"unsafe": ("path", "../LICENSE"), "checksum": ("sha256", "invalid"),
                                        "size": ("size", -1)}[mutation]
                        data["files"][0][field] = value
                fixture.change_inventory(0, mutate)
                self.refused(fixture, "Native inventory")

    def test_rejects_unsafe_duplicate_and_ambiguous_zip_paths(self):
        names = ("../escaped", "/absolute", "a/../b", "a/./b", "a//b", "C:/outside", "dir\\file",
                 "a./file", "a /file", "unsafe\x01file", "target/m12-desktop-smoke",
                 candidate.MANIFEST_PATH, candidate.MANIFEST_PATH.upper())
        for name in names:
            with self.subTest(name=repr(name)), self.fixture() as fixture:
                fixture.entries[0].append((name, b"unsafe"))
                fixture.rebuild_zip(0)
                self.refused(fixture, "ZIP")

    def test_rejects_links_special_files_and_type_mismatch_inside_zip(self):
        for mode, name in ((stat.S_IFLNK, "link"), (stat.S_IFIFO, "fifo"), (stat.S_IFDIR, "not-a-directory"),
                           (stat.S_IFREG, "not-a-file/")):
            with self.subTest(mode=mode), self.fixture() as fixture:
                info = zipfile.ZipInfo(name)
                info.create_system = 3
                info.external_attr = (mode | 0o777) << 16
                fixture.entries[0].append((info, b"target"))
                fixture.rebuild_zip(0)
                self.refused(fixture, "ZIP")

    def test_rejects_stale_downloads_or_missing_exact_native_package(self):
        for mutation in ("extra", "wrong_name", "missing_inventory"):
            with self.subTest(mutation=mutation), self.fixture() as fixture:
                if mutation == "extra":
                    fixture.entries[0].append((f"{candidate.DOWNLOAD_DIRECTORY}/old.deb", b"stale"))
                elif mutation == "wrong_name":
                    _, contents = fixture.entries[0][0]
                    fixture.entries[0][0] = ("elsewhere/renamed.deb", contents)
                else:
                    fixture.entries[0].pop(1)
                fixture.rebuild_zip(0)
                self.refused(fixture, "ZIP")

    def test_rejects_encryption_and_unsupported_compression(self):
        with self.fixture() as fixture:
            path = fixture.zips[2001]
            raw = bytearray(path.read_bytes())
            central = raw.index(b"PK\x01\x02")
            struct.pack_into("<H", raw, 6, struct.unpack_from("<H", raw, 6)[0] | 1)
            struct.pack_into("<H", raw, central + 8, struct.unpack_from("<H", raw, central + 8)[0] | 1)
            path.write_bytes(raw)
            fixture.refresh_digest(0)
            self.refused(fixture, "Encrypted")
        with self.fixture() as fixture:
            fixture.rebuild_zip(0, zipfile.ZIP_BZIP2)
            self.refused(fixture, "unsupported ZIP")

    def test_rejects_corrupt_selected_member_even_with_updated_archive_digest(self):
        with self.fixture() as fixture:
            fixture.rebuild_zip(0, zipfile.ZIP_STORED)
            path = fixture.zips[2001]
            with zipfile.ZipFile(path) as archive:
                member = archive.infolist()[0]
            raw = bytearray(path.read_bytes())
            name_size, extra_size = struct.unpack_from("<HH", raw, member.header_offset + 26)
            raw[member.header_offset + 30 + name_size + extra_size] ^= 1
            path.write_bytes(raw)
            fixture.refresh_digest(0)
            self.refused(fixture, "CRC")

    def test_enforces_input_member_inventory_and_expansion_limits(self):
        for limit in ("MAX_JSON_BYTES", "MAX_ZIP_BYTES", "MAX_MEMBERS", "MAX_MEMBER_BYTES",
                      "MAX_INVENTORY_BYTES", "MAX_UNCOMPRESSED_BYTES"):
            with self.subTest(limit=limit), self.fixture() as fixture, patch.object(candidate, limit, 1):
                self.refused(fixture)

    def test_duplicate_json_keys_and_nonstandard_constants_are_not_authoritative(self):
        for raw in (b'{"id": 1, "id": 2}', b'{"id": NaN}'):
            with self.subTest(raw=raw), self.fixture() as fixture:
                fixture.paths["coreRun"].write_bytes(raw)
                with self.assertRaises(ValueError):
                    candidate.assemble(**fixture.arguments)
                self.assertFalse(fixture.output.exists())

    def test_output_is_new_only_and_existing_files_survive(self):
        with self.fixture() as fixture:
            fixture.output.mkdir()
            marker = fixture.output / "keep.txt"
            marker.write_bytes(b"already here")
            with self.assertRaisesRegex(ValueError, "already exists"):
                fixture.assemble()
            self.assertEqual(marker.read_bytes(), b"already here")
            self.assertEqual(list(fixture.output.iterdir()), [marker])

    @unittest.skipIf(os.name == "nt", "Creating filesystem symlinks requires Windows developer permissions")
    def test_refuses_linked_inputs_and_output_without_following_them(self):
        for target in ("zip", "json", "output"):
            with self.subTest(target=target), self.fixture() as fixture:
                if target == "output":
                    existing = fixture.root / "existing"
                    existing.mkdir()
                    fixture.output.symlink_to(existing, target_is_directory=True)
                    with self.assertRaisesRegex(ValueError, "already exists"):
                        fixture.assemble()
                    self.assertEqual(list(existing.iterdir()), [])
                else:
                    path = fixture.zips[2001] if target == "zip" else fixture.paths["coreRun"]
                    original = path.with_suffix(".original")
                    path.rename(original)
                    path.symlink_to(original)
                    with self.assertRaisesRegex(ValueError, "not a regular file"):
                        candidate.assemble(**fixture.arguments)
                    self.assertFalse(fixture.output.exists())


if __name__ == "__main__":
    unittest.main()
