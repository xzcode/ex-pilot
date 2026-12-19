#!/usr/bin/env python3
"""Build native asset catalogs from the checked-in, approved EX brand exports."""
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import subprocess
from pathlib import Path


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--ios", action="store_true", help="Export the iOS app-icon size using macOS sips")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    inventory = json.loads((root / "assets/ex-brand/source.json").read_text())
    source = root / "assets/ex-brand/icon.png"
    expected = inventory["files"]["assets/ex-brand/icon.png"]["sha256"]
    if hashlib.sha256(source.read_bytes()).hexdigest() != expected:
        raise SystemExit("Approved brand source checksum mismatch")
    for relative in ["apps/mobile/android/app/src/main/res/drawable/brand_icon.png",
                     "apps/mobile/ios/EXPilotMobile/Assets.xcassets/BrandIcon.imageset/brand.png"]:
        destination = root / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, destination)
    if args.ios:
        opaque = root / "assets/ex-brand/macos-icon.png"
        expected = inventory["files"]["assets/ex-brand/macos-icon.png"]["sha256"]
        if hashlib.sha256(opaque.read_bytes()).hexdigest() != expected:
            raise SystemExit("Approved opaque brand source checksum mismatch")
        destination = root / "apps/mobile/ios/EXPilotMobile/Assets.xcassets/AppIcon.appiconset/icon-1024.png"
        subprocess.run(["sips", "--resampleHeightWidth", "1024", "1024", str(opaque), "--out", str(destination)], check=True)
    print("Prepared approved native brand assets; no artwork redesign")


if __name__ == "__main__":
    main()
