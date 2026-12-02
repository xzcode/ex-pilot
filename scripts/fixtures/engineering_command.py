#!/usr/bin/env python3
"""Actual bounded subprocess fixture for engineering acceptance; no provider or shell."""
import json
from pathlib import Path
import sys
import time

stage, marker = sys.argv[1:3]
with Path(marker).open("a", encoding="utf-8") as output:
    output.write(json.dumps({"stage": stage, "cwd": str(Path.cwd().resolve())}, ensure_ascii=False) + "\n")
print("Executed engineering fixture stage " + stage + "; 中文输出", flush=True)
if stage == "FAIL":
    sys.exit(7)
if stage == "WAIT":
    time.sleep(120)
if stage == "FLOOD":
    print("overflow" * 20_000, flush=True)
