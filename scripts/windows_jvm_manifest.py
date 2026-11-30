"""Set a staged Windows Java launcher's process code page without changing its other settings."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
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
        raise RuntimeError("Windows SDK mt.exe is required to prepare the bundled Java launcher")
    return max(candidates, key=lambda path: tuple(int(part) for part in path.parent.parent.name.split(".")))


def manifest_shape(element):
    """Compare every existing manifest setting while excluding the one intentional addition."""
    return (element.tag, sorted(element.attrib.items()), (element.text or "").strip(),
            [manifest_shape(child) for child in element if child.tag != f"{{{UTF8}}}activeCodePage"])


def enable_utf8_manifest(executable, evidence):
    """Modify only the caller's staged java.exe and record its source and resulting hashes."""
    if os.name != "nt":
        raise RuntimeError("Windows Java manifest preparation requires a Windows build host")
    evidence.mkdir(parents=True, exist_ok=True)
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
        raise RuntimeError("UTF-8 preparation would change an existing Java manifest setting")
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
        raise RuntimeError("The embedded Java manifest did not preserve the original application settings")
    result = {
        "file": "runtime/bin/java.exe",
        "change": "Added activeCodePage=UTF-8 to the executable manifest",
        "minimumWindowsVersion": "Windows 10 1903 (build 18362)",
        "beforeSha256": before_hash,
        "afterSha256": hashlib.sha256(executable.read_bytes()).hexdigest(),
        "originalManifestSha256": hashlib.sha256(original.read_bytes()).hexdigest(),
        "embeddedManifestSha256": hashlib.sha256(verified.read_bytes()).hexdigest(),
        "existingManifestSettingsPreserved": True,
        "signatureNotice": "Changing executable resources invalidates any existing signature. No vendor-signature validity is claimed for this modified development runtime.",
        "reference": "https://learn.microsoft.com/en-us/windows/apps/design/globalizing/use-utf8-code-page",
    }
    (evidence / "modification.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    (evidence / "NOTICE.txt").write_text(
        "Execvori EX modifies the staged runtime/bin/java.exe manifest to set its process code page to UTF-8.\n"
        "This supports Unicode executable, JAR and database paths on Windows 10 1903 or later.\n"
        "The original manifest settings, including execution level and UI access, are preserved and verified.\n"
        "Only the staged launcher resource is changed; JVM code and the build host's JDK are not modified.\n"
        "Changing executable resources invalidates any existing signature. This is a modified development runtime.\n"
        "See modification.json for source/result SHA-256 values and the preserved manifest files in this directory.\n",
        encoding="utf-8")
    return result
