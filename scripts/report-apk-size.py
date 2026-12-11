#!/usr/bin/env python3
"""Write a reproducible APK size and native-ABI inventory report."""
from __future__ import annotations

import hashlib
import sys
import zipfile
from collections import defaultdict
from pathlib import Path

apk = Path(sys.argv[1])
out = Path(sys.argv[2])
if not apk.is_file():
    raise SystemExit(f"APK not found: {apk}")

digest = hashlib.sha256(apk.read_bytes()).hexdigest()
by_abi: dict[str, list[zipfile.ZipInfo]] = defaultdict(list)
native: list[zipfile.ZipInfo] = []
with zipfile.ZipFile(apk) as archive:
    bad = archive.testzip()
    if bad:
        raise SystemExit(f"APK ZIP integrity check failed at: {bad}")
    for item in archive.infolist():
        if item.filename.startswith("lib/") and item.filename.endswith(".so"):
            native.append(item)
            parts = item.filename.split("/")
            if len(parts) >= 3:
                by_abi[parts[1]].append(item)

lines = [
    "KoteStrategyZ APK size report",
    f"File: {apk.name}",
    f"APK bytes: {apk.stat().st_size}",
    f"APK MiB: {apk.stat().st_size / (1024 * 1024):.2f}",
    f"SHA-256: {digest}",
    f"ZIP integrity: PASS",
    f"Native ABI count: {len(by_abi)}",
    "",
    "Native libraries by ABI (uncompressed / APK-compressed):",
]
for abi in sorted(by_abi):
    entries = by_abi[abi]
    raw = sum(x.file_size for x in entries)
    packed = sum(x.compress_size for x in entries)
    lines.append(f"- {abi}: {raw} / {packed} bytes; {len(entries)} .so files")
lines.extend(["", "Largest APK entries (uncompressed bytes):"])
with zipfile.ZipFile(apk) as archive:
    largest = sorted(archive.infolist(), key=lambda x: x.file_size, reverse=True)[:15]
    lines.extend(f"- {x.filename}: {x.file_size} bytes" for x in largest)
out.write_text("\n".join(lines) + "\n", encoding="utf-8")
print(out.read_text(encoding="utf-8"), end="")
