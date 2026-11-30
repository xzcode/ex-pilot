#!/usr/bin/env python3
"""Investigate Windows JDK startup in disposable copies; never patch production resources."""

import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
import xml.etree.ElementTree as ET

ASM = "urn:schemas-microsoft-com:asm.v3"
UTF8 = "http://schemas.microsoft.com/SMI/2019/WindowsSettings"


def manifest_tool():
    installed = shutil.which("mt.exe")
    if installed:
        return Path(installed)
    kits = Path(os.environ["ProgramFiles(x86)"]) / "Windows Kits/10/bin"
    candidates = list(kits.glob("*/x64/mt.exe"))
    if not candidates:
        raise RuntimeError("Windows SDK mt.exe is required for the isolated manifest experiment")
    return max(candidates, key=lambda path: tuple(int(part) for part in path.parent.parent.name.split(".")))


def manifest_shape(element):
    """Compare every existing manifest setting while excluding the one intentional addition."""
    return (element.tag, sorted(element.attrib.items()), (element.text or "").strip(),
            [manifest_shape(child) for child in element if child.tag != f"{{{UTF8}}}activeCodePage"])


def add_utf8_manifest(executable, evidence):
    mt = manifest_tool()
    original = evidence / "java-original.manifest"
    modified = evidence / "java-utf8.manifest"
    verified = evidence / "java-embedded.manifest"

    def run(*arguments):
        try:
            subprocess.run([str(mt), "-nologo", *map(str, arguments)], check=True,
                           capture_output=True, text=True, encoding="utf-8", errors="replace")
        except subprocess.CalledProcessError as error:
            detail = (error.stderr or error.stdout or "")[-8192:]
            raise RuntimeError(f"Windows SDK manifest operation failed ({error.returncode}): {detail}") from error

    before_hash = hashlib.sha256(executable.read_bytes()).hexdigest()
    run(f"-inputresource:{executable};#1", f"-out:{original}")
    tree = ET.parse(original)
    root = tree.getroot()
    before = manifest_shape(root)
    application = root.find(f"{{{ASM}}}application")
    if application is None:
        application = ET.SubElement(root, f"{{{ASM}}}application")
    settings = application.find(f"{{{ASM}}}windowsSettings")
    if settings is None:
        settings = ET.SubElement(application, f"{{{ASM}}}windowsSettings")
    active = settings.find(f"{{{UTF8}}}activeCodePage")
    if active is None:
        active = ET.SubElement(settings, f"{{{UTF8}}}activeCodePage")
    active.text = "UTF-8"
    if manifest_shape(root) != before:
        raise RuntimeError("The manifest experiment would change an existing application setting")
    ET.register_namespace("", "urn:schemas-microsoft-com:asm.v1")
    ET.register_namespace("asmv3", ASM)
    ET.register_namespace("ws2019", UTF8)
    tree.write(modified, encoding="utf-8", xml_declaration=True)
    executable.chmod(executable.stat().st_mode | stat.S_IWUSR)
    run("-manifest", modified, f"-outputresource:{executable};#1")
    run(f"-inputresource:{executable};#1", f"-out:{verified}")
    actual = ET.parse(verified).getroot()
    codes = actual.findall(f".//{{{UTF8}}}activeCodePage")
    if manifest_shape(actual) != before or len(codes) != 1 or codes[0].text != "UTF-8":
        raise RuntimeError("The embedded manifest did not preserve the original application settings")
    return {"beforeSha256": before_hash, "afterSha256": hashlib.sha256(executable.read_bytes()).hexdigest(),
            "existingManifestSettingsPreserved": True,
            "notice": "Only this disposable java.exe resource was modified; its vendor signature is no longer valid."}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--resources", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if os.name != "nt":
        raise SystemExit("This diagnostic requires a real Windows host")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    spec = importlib.util.spec_from_file_location("desktop_start_diagnostic",
                                               Path(__file__).with_name("diagnose-desktop-start.py"))
    diagnostic = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(diagnostic)
    result = {"source": "owned packaged runtime and server", "productionResourcesChanged": False, "probes": []}
    try:
        with tempfile.TemporaryDirectory(prefix="execvori-jvm-variants-") as temporary:
            resources = Path(temporary) / "Execvori 中文 空格/resources"
            resources.mkdir(parents=True)
            for name in ("runtime", "server"):
                shutil.copytree(args.resources / name, resources / name)
            for name, options in [("original-absolute", {}), ("original-relative-jar", {"relative_jar": True})]:
                observation = diagnostic.probe(resources, False, **options)
                observation["case"] = name
                result["probes"].append(observation)
            result["manifest"] = add_utf8_manifest(resources / "runtime/bin/java.exe", args.output.parent)
            observation = diagnostic.probe(resources, False, unicode_data=True)
            observation["case"] = "utf8-manifest-absolute-and-unicode-database"
            result["probes"].append(observation)
    except Exception as error:
        result["experimentError"] = str(error)
        raise
    finally:
        args.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(result, indent=2), flush=True)


if __name__ == "__main__":
    main()
