#!/usr/bin/env python3
"""Fail the Android build if generated KSZ release config enables R8/shrinking."""
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
gradle = root / "engine/ByeDPIAndroid/app/build.gradle.kts"
source = gradle.read_text(encoding="utf-8")
release = re.search(r"buildTypes\\s*\\{(?:(?!^\\s*}).)*?release\\s*\\{(.*?)^\\s*}", source, re.S | re.M)
if not release:
    raise SystemExit("Generated Android release build type was not found")
block = release.group(1)
for setting in ("isMinifyEnabled", "isShrinkResources"):
    if re.search(rf"{setting}\\s*=\\s*true", block):
        raise SystemExit(f"KSZ release must keep {setting}=false (R8/shrinking forbidden)")
if "isMinifyEnabled = false" not in block or "isShrinkResources = false" not in block:
    raise SystemExit("Generated release config must explicitly disable R8 and resource shrinking")
if re.search(r"proguardFiles\\s*\\(", block):
    raise SystemExit("Unexpected ProGuard/R8 configuration found in release build")
print("Release build contract OK: R8 and resource shrinking are disabled.")
