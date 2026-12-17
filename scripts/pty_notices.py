"""Supplement embedded notices for the exact audited pty4j artifact.

No network access at packaging time. A dependency upgrade must explicitly
update the pinned evidence and review its native components.
"""
import hashlib
from io import BytesIO
import json
from pathlib import Path
import zipfile

ROOT = Path(__file__).resolve().parents[1]
REVIEW = ROOT / "docs/third-party/pty4j-0.14.0"

def supplement_pty_notices(name, data, destination):
    if not name.startswith("pty4j-"):
        return []
    manifest = json.loads((REVIEW / "provenance.json").read_text(encoding="utf-8"))
    if name != "pty4j-0.14.0.jar" or hashlib.sha256(data).hexdigest() != manifest["jarSha256"]:
        raise ValueError("PTY dependency differs from the recorded source and native inventory")
    with zipfile.ZipFile(BytesIO(data)) as archive:
        native = [entry for entry in archive.namelist()
                  if entry.startswith("resources/com/pty4j/native/") and not entry.endswith("/")]
        expected = {item["entry"]: item["sha256"] for item in manifest["nativeEntries"]}
        if len(native) != len(expected) or set(native) != set(expected):
            raise ValueError("PTY native inventory differs from the recorded review")
        for entry in native:
            if hashlib.sha256(archive.read(entry)).hexdigest() != expected[entry]:
                raise ValueError("PTY native digest differs from the recorded review")
    entries = []
    for filename in ("LICENSE", "NOTICE", "SOURCE-AND-NATIVE-REVIEW.md", "provenance.json"):
        target = "supplement-" + filename
        (destination / target).write_bytes((REVIEW / filename).read_bytes())
        entries.append({"source": "docs/third-party/pty4j-0.14.0/" + filename, "file": target})
    return entries
