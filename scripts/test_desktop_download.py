"""Artifact handling checks using temporary fixtures, not native application acceptance."""
import importlib.util
from contextlib import nullcontext
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location("desktop_download", Path(__file__).with_name("stage-desktop-download.py"))
DOWNLOAD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(DOWNLOAD)


class DesktopDownloadTest(unittest.TestCase):
    def test_inventory_cannot_mislabel_another_version_target_or_checkout(self):
        manifest = {"formatVersion": 1, "product": "Execvori EX", "version": "0.12.0",
                    "os": "linux", "arch": "x86_64", "buildRevision": "a" * 40}
        self.assertEqual(DOWNLOAD.validate_identity(manifest, "0.12.0", ("linux", "x86_64"), "a" * 40),
                         "EX-Pilot-0.12.0-linux-x64")
        for field, value in (("formatVersion", 2), ("product", "Other application"), ("version", "0.11.0"),
                             ("os", "windows"), ("arch", "aarch64"), ("buildRevision", "b" * 40)):
            with self.subTest(field=field), self.assertRaises(ValueError):
                DOWNLOAD.validate_identity({**manifest, field: value}, "0.12.0", ("linux", "x86_64"), "a" * 40)

    def test_copy_preserves_bytes_and_refuses_stale_candidates_or_overwrite(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            source = root / "original.exe"
            source.write_bytes(bytes(range(256)) * 8)
            output = root / "downloads/EX-Pilot-0.12.0-windows-x64.exe"
            self.assertEqual(DOWNLOAD.single_candidate(root, "*.exe", source.name), source)
            receipt = DOWNLOAD.publish(source, output)
            self.assertEqual(source.read_bytes(), output.read_bytes())
            self.assertEqual(receipt["sha256"], DOWNLOAD.sha256(source))
            with self.assertRaises(ValueError):
                DOWNLOAD.publish(source, output)
            (root / "stale.exe").write_bytes(b"old package")
            with self.assertRaises(ValueError):
                DOWNLOAD.single_candidate(root, "*.exe", source.name)

    def test_macos_mach_o_architecture_rejects_wrong_or_universal_binary(self):
        for arch, mach_o in (("aarch64", "arm64"), ("x86_64", "x86_64")):
            with self.subTest(arch=arch), patch.object(DOWNLOAD.subprocess, "run") as run:
                run.return_value.stdout = mach_o + "\n"
                DOWNLOAD.verify_macos_architecture(Path("Fixture.app"), {"arch": arch})
                self.assertEqual(run.call_count, 2)
                run.return_value.stdout = "arm64 x86_64\n"
                with self.assertRaises(ValueError):
                    DOWNLOAD.verify_macos_architecture(Path("Fixture.app"), {"arch": arch})

    def test_macos_old_bundle_name_is_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            application = Path(temporary) / "Execvori EX.app"
            application.mkdir()
            with self.assertRaisesRegex(ValueError, "EX Pilot.app"):
                DOWNLOAD.verify_macos(application, {})

    def test_macos_signing_is_inside_out_without_deep_resigning(self):
        app = Path("EX Pilot.app")
        with patch.object(DOWNLOAD, "verify_macos"), \
             patch.object(DOWNLOAD, "verify_macos_architecture"), \
             patch.object(DOWNLOAD, "verify_runtime_signatures") as runtime, \
             patch.object(DOWNLOAD, "verify_macos_signature") as verify, \
             patch.object(DOWNLOAD.subprocess, "run") as run:
            DOWNLOAD.seal_macos_application(app, {})
            runtime.assert_called_once_with(app / "Contents/Resources/resources/runtime")
            run.assert_called_once_with(["codesign", "--force", "--sign", "-", "--timestamp=none", str(app)], check=True, timeout=180)
            verify.assert_called_once_with(app)

    @unittest.skipIf(DOWNLOAD.os.name == "nt", "POSIX symlink fixture requires Linux or macOS")
    def test_dmg_installation_uses_real_path_for_mount_copy_and_launch(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve(strict=True)
            real = root / "real"
            real.mkdir()
            alias = root / "alias"
            alias.symlink_to(real, target_is_directory=True)
            image = root / "fixture.dmg"
            image.write_bytes(b"fixture image")
            commands = []

            def execute(argv, **kwargs):
                commands.append(argv)
                if argv[:2] == ["hdiutil", "attach"]:
                    mount = Path(argv[argv.index("-mountpoint") + 1])
                    (mount / "Applications").symlink_to("/Applications", target_is_directory=True)
                return None

            with patch.object(DOWNLOAD.tempfile, "TemporaryDirectory", return_value=nullcontext(str(alias))), \
                 patch.object(DOWNLOAD.subprocess, "run", side_effect=execute), \
                 patch.object(DOWNLOAD, "verify_macos"), \
                 patch.object(DOWNLOAD, "verify_macos_architecture"), \
                 patch.object(DOWNLOAD, "verify_macos_signature"), \
                 patch.object(DOWNLOAD, "report_gatekeeper"):
                DOWNLOAD.verify_dmg_installation(image, {"arch": "aarch64"})
            mount = str(real / "mounted")
            application = real / "Installed apps" / "EX Pilot.app"
            self.assertIn(mount, commands[1])
            self.assertEqual(commands[2][2], str(application))
            self.assertEqual(commands[3], [str(application / "Contents/MacOS/execvori-desktop"), "--smoke-test"])
            self.assertEqual(commands[4], ["hdiutil", "detach", mount])

    @unittest.skipIf(DOWNLOAD.os.name == "nt", "POSIX executable bits and symlinks require Linux or macOS")
    def test_mac_archive_preserves_application_name_bytes_modes_and_links(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            application = root / "Execvori EX.app"
            launchers = ("Contents/MacOS/execvori-desktop", "Contents/Resources/resources/runtime/bin/java")
            for name in launchers:
                path = application / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b"fixture launcher\n")
                path.chmod(0o751)
            link = application / "Contents/MacOS/launcher-link"
            link.symlink_to("execvori-desktop")
            output = root / "downloads/EX-Pilot-0.12.0-macos-arm64.tar.gz"
            DOWNLOAD.publish(application, output, archive=True)
            with DOWNLOAD.tarfile.open(output, "r:gz") as archive:
                for name in launchers:
                    member = archive.getmember(f"{application.name}/{name}")
                    self.assertEqual(member.mode & 0o777, 0o751)
                    self.assertEqual(archive.extractfile(member).read(), (application / name).read_bytes())
                self.assertEqual(archive.getmember(f"{application.name}/Contents/MacOS/launcher-link").linkname,
                                 "execvori-desktop")
            self.assertTrue(link.is_symlink())


if __name__ == "__main__":
    unittest.main()
