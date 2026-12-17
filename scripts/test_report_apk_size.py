#!/usr/bin/env python3
"""Regression tests for the APK footprint report's categories and ABI accounting."""
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts/report-apk-size.py"

with tempfile.TemporaryDirectory() as temp:
    apk = Path(temp) / "fixture.apk"
    report = Path(temp) / "report.txt"
    entries = {
        "AndroidManifest.xml": b"manifest",
        "classes.dex": b"dex" * 100,
        "resources.arsc": b"resources" * 20,
        "res/drawable/icon.webp": b"image" * 50,
        "assets/catalog.json": b"catalog" * 30,
        "lib/arm64-v8a/libwg.so": b"native64" * 100,
        "lib/armeabi-v7a/libwg.so": b"native32" * 80,
        "META-INF/CERT.SF": b"signature",
    }
    with zipfile.ZipFile(apk, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, payload in entries.items():
            archive.writestr(name, payload)

    subprocess.run([sys.executable, str(SCRIPT), str(apk), str(report)], check=True)
    text = report.read_text(encoding="utf-8")
    required = (
        "ZIP integrity: PASS",
        "DEX bytecode:",
        "resources:",
        "assets:",
        "native libraries:",
        "Android manifest:",
        "arm64-v8a:",
        "armeabi-v7a:",
        "lib/arm64-v8a/libwg.so:",
        "lib/armeabi-v7a/libwg.so:",
        "SHA-256:",
    )
    missing = [item for item in required if item not in text]
    if missing:
        raise SystemExit("APK footprint report missing expected fields: " + ", ".join(missing))

print("APK footprint report category and ABI accounting tests passed.")
