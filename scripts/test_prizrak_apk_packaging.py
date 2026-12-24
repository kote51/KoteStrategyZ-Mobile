#!/usr/bin/env python3
"""Fail the APK pipeline if the Prizrak JNI library is not packaged for arm64."""
from pathlib import Path
import struct
import sys
import zipfile

apk_path = Path(sys.argv[1])
target = sys.argv[2]
entry = "lib/arm64-v8a/libksz_prizrak.so"

with zipfile.ZipFile(apk_path) as apk:
    names = set(apk.namelist())
    if target == "universal":
        if entry not in names:
            raise SystemExit(f"{apk_path}: missing {entry} in universal APK")
        payload = apk.read(entry)
    elif target == "arm64-v8a":
        if entry not in names:
            raise SystemExit(f"{apk_path}: missing {entry} in arm64 APK")
        payload = apk.read(entry)
    else:
        if entry in names:
            raise SystemExit(f"{apk_path}: unexpected arm64 Prizrak library in {target} APK")
        print(f"Verified {apk_path}: Prizrak Core is not advertised for unsupported {target}")
        raise SystemExit(0)

if len(payload) < 20 or payload[:4] != bytes((0x7F, 0x45, 0x4C, 0x46)):
    raise SystemExit(f"{apk_path}: Prizrak library is not a valid ELF image")
machine = struct.unpack_from("<H", payload, 18)[0]
if payload[4] != 2 or machine != 183:
    raise SystemExit(f"{apk_path}: expected ELF64 AArch64 Prizrak library, class={payload[4]}, machine={machine}")
print(f"Verified {apk_path}: {entry}, ELF64 AArch64, {len(payload)} bytes")
