#!/usr/bin/env python3
"""Write a reproducible APK size, content-category, and native-ABI inventory."""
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
categories: dict[str, list[zipfile.ZipInfo]] = defaultdict(list)
with zipfile.ZipFile(apk) as archive:
    bad = archive.testzip()
    if bad:
        raise SystemExit(f"APK ZIP integrity check failed at: {bad}")
    entries = archive.infolist()
    for item in entries:
        name = item.filename
        if name.startswith("lib/") and name.endswith(".so"):
            parts = name.split("/")
            if len(parts) >= 3:
                by_abi[parts[1]].append(item)
            category = "native libraries"
        elif name == "AndroidManifest.xml":
            category = "Android manifest"
        elif name == "resources.arsc" or name.startswith("res/"):
            category = "resources"
        elif name.startswith("assets/"):
            category = "assets"
        elif name.endswith(".dex") and (name == "classes.dex" or name.rsplit("/", 1)[-1].startswith("classes")):
            category = "DEX bytecode"
        elif name.startswith("META-INF/"):
            category = "signing and metadata"
        else:
            category = "other"
        categories[category].append(item)

total_raw = sum(x.file_size for x in entries)
total_packed = sum(x.compress_size for x in entries)
lines = [
    "KoteStrategyZ APK size report",
    f"File: {apk.name}",
    f"APK bytes: {apk.stat().st_size}",
    f"APK MiB: {apk.stat().st_size / (1024 * 1024):.2f}",
    f"SHA-256: {digest}",
    "ZIP integrity: PASS",
    f"Entry count: {len(entries)}",
    f"Uncompressed payload bytes: {total_raw}",
    f"Compressed entry bytes: {total_packed}",
    "",
    "Content categories (uncompressed / compressed bytes; entry count):",
]
for category in (
    "DEX bytecode", "resources", "assets", "native libraries",
    "Android manifest", "signing and metadata", "other",
):
    items = categories.get(category, [])
    raw = sum(x.file_size for x in items)
    packed = sum(x.compress_size for x in items)
    lines.append(f"- {category}: {raw} / {packed} bytes; {len(items)} entries")

lines.extend(["", "Native libraries by ABI (uncompressed / compressed bytes):"])
for abi in sorted(by_abi):
    entries_for_abi = by_abi[abi]
    raw = sum(x.file_size for x in entries_for_abi)
    packed = sum(x.compress_size for x in entries_for_abi)
    lines.append(f"- {abi}: {raw} / {packed} bytes; {len(entries_for_abi)} .so files")
    for item in sorted(entries_for_abi, key=lambda x: x.file_size, reverse=True):
        lines.append(f"  - {item.filename}: {item.file_size} / {item.compress_size} bytes")

lines.extend(["", "Largest APK entries (uncompressed bytes):"])
lines.extend(
    f"- {item.filename}: {item.file_size} bytes"
    for item in sorted(entries, key=lambda x: x.file_size, reverse=True)[:20]
)
out.write_text("\n".join(lines) + "\n", encoding="utf-8")
print(out.read_text(encoding="utf-8"), end="")
