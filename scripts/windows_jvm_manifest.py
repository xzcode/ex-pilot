"""Set a staged Windows Java launcher's process code page without changing its other settings."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import struct
import subprocess
import xml.etree.ElementTree as ET

ASM = "urn:schemas-microsoft-com:asm.v3"
UTF8 = "http://schemas.microsoft.com/SMI/2019/WindowsSettings"


def sdk_tool(name):
    installed = shutil.which(name)
    if installed:
        return Path(installed)
    kits = Path(os.environ["ProgramFiles(x86)"]) / "Windows Kits/10/bin"
    candidates = list(kits.glob(f"*/x64/{name}"))
    if not candidates:
        raise RuntimeError(f"Windows SDK {name} is required to prepare the bundled Java launcher")
    return max(candidates, key=lambda path: tuple(int(part) for part in path.parent.parent.name.split(".")))


def certificate_table(executable):
    """Read the PE certificate file range without changing executable bytes."""
    image = executable.read_bytes()
    if len(image) < 64 or image[:2] != b"MZ":
        raise RuntimeError("The staged Java launcher is not a PE executable")
    header = struct.unpack_from("<I", image, 0x3C)[0]
    if header < 64 or header + 24 > len(image) or image[header:header + 4] != b"PE\0\0":
        raise RuntimeError("The staged Java launcher has an invalid PE header")
    optional = header + 24
    optional_size = struct.unpack_from("<H", image, header + 20)[0]
    if optional_size < 2 or optional + optional_size > len(image):
        raise RuntimeError("The staged Java launcher has a truncated PE optional header")
    magic = struct.unpack_from("<H", image, optional)[0]
    directory = {0x10B: 96, 0x20B: 112}.get(magic)
    if directory is None or optional_size < directory + 40:
        raise RuntimeError("The staged Java launcher has no supported PE certificate directory")
    count = struct.unpack_from("<I", image, optional + directory - 4)[0]
    if count < 5:
        raise RuntimeError("The staged Java launcher has no PE certificate-directory entry")
    offset, size = struct.unpack_from("<II", image, optional + directory + 32)
    in_bounds = (offset == size == 0) or (
        offset >= optional + optional_size and size > 0
        and offset % 8 == 0 and size % 8 == 0 and offset + size <= len(image))
    return {"offset": offset, "size": size, "fileSize": len(image), "inBounds": in_bounds}


def manifest_shape(element):
    """Compare every existing manifest setting while excluding the one intentional addition."""
    return (element.tag, sorted(element.attrib.items()), (element.text or "").strip(),
            [manifest_shape(child) for child in element if child.tag != f"{{{UTF8}}}activeCodePage"])


def enable_utf8_manifest(executable, evidence):
    """Modify only the caller's staged java.exe and record its source and resulting hashes."""
    if os.name != "nt":
        raise RuntimeError("Windows Java manifest preparation requires a Windows build host")
    evidence.mkdir(parents=True, exist_ok=True)
    mt = sdk_tool("mt.exe")
    original = evidence / "java-original.manifest"
    modified = evidence / "java-utf8.manifest"
    verified = evidence / "java-embedded.manifest"

    def run(tool, *arguments):
        try:
            subprocess.run([str(tool), *map(str, arguments)], check=True,
                           capture_output=True, text=True, encoding="utf-8", errors="replace")
        except subprocess.CalledProcessError as error:
            detail = (error.stderr or error.stdout or "")[-8192:]
            raise RuntimeError(f"Windows SDK {tool.name} failed ({error.returncode}): {detail}") from error

    before_hash = hashlib.sha256(executable.read_bytes()).hexdigest()
    source_certificate = certificate_table(executable)
    if not source_certificate["inBounds"]:
        raise RuntimeError("The source Java launcher has an out-of-range PE certificate table")
    run(mt, "-nologo", f"-inputresource:{executable};#1", f"-out:{original}")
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
    removed_signature = source_certificate["size"] != 0
    if removed_signature:
        # mt.exe drops signed-image certificate bytes but can leave their directory pointer.
        # Remove the signature with the SDK first, instead of publishing a dangling PE range.
        run(sdk_tool("signtool.exe"), "remove", "/s", executable)
    unsigned_certificate = certificate_table(executable)
    if unsigned_certificate["offset"] != 0 or unsigned_certificate["size"] != 0:
        raise RuntimeError("The staged Java launcher's embedded signature was not fully removed")
    unsigned_hash = hashlib.sha256(executable.read_bytes()).hexdigest()
    run(mt, "-nologo", "-manifest", modified, f"-outputresource:{executable};#1")
    run(mt, "-nologo", f"-inputresource:{executable};#1", f"-out:{verified}")
    final_certificate = certificate_table(executable)
    if final_certificate["offset"] != 0 or final_certificate["size"] != 0:
        raise RuntimeError("The modified Java launcher has a nonempty PE certificate directory")
    actual = ET.parse(verified).getroot()
    codes = actual.findall(f".//{{{UTF8}}}activeCodePage")
    if manifest_shape(actual) != before or len(codes) != 1 or codes[0].text != "UTF-8":
        raise RuntimeError("The embedded Java manifest did not preserve the original application settings")
    result = {
        "file": "runtime/bin/java.exe",
        "change": "Removed any embedded signature and set activeCodePage=UTF-8 in the executable manifest",
        "minimumWindowsVersion": "Windows 10 1903 (build 18362)",
        "beforeSha256": before_hash,
        "unsignedSourceSha256": unsigned_hash,
        "afterSha256": hashlib.sha256(executable.read_bytes()).hexdigest(),
        "originalManifestSha256": hashlib.sha256(original.read_bytes()).hexdigest(),
        "embeddedManifestSha256": hashlib.sha256(verified.read_bytes()).hexdigest(),
        "existingManifestSettingsPreserved": True,
        "sourceCertificateTable": source_certificate,
        "removedEmbeddedSignature": removed_signature,
        "finalCertificateTable": final_certificate,
        "signatureNotice": "Any embedded source signature is removed before manifest editing. This modified development runtime is unsigned; no vendor-signature validity is claimed.",
        "reference": "https://learn.microsoft.com/en-us/windows/apps/design/globalizing/use-utf8-code-page",
        "signatureRemovalReference": "https://learn.microsoft.com/en-us/windows/win32/seccrypto/signtool",
    }
    (evidence / "modification.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    (evidence / "NOTICE.txt").write_text(
        "Execvori EX modifies the staged runtime/bin/java.exe manifest to set its process code page to UTF-8.\n"
        "This supports Unicode executable, JAR and database paths on Windows 10 1903 or later.\n"
        "The original manifest settings, including execution level and UI access, are preserved and verified.\n"
        "Only the staged launcher resource is changed; JVM code and the build host's JDK are not modified.\n"
        "Any embedded source signature is removed with the Windows SDK before manifest editing.\n"
        "The resulting PE certificate directory is verified empty. This is an unsigned modified development runtime.\n"
        "See modification.json for source/result SHA-256 values and the preserved manifest files in this directory.\n",
        encoding="utf-8")
    return result
