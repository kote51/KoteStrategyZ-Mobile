#!/usr/bin/env python3
"""Guard the release shrinker and single-pass ABI split configuration."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
prepare = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")
workflow = (root / ".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")

required_prepare = (
    "isMinifyEnabled = true",
    "isShrinkResources = true",
    'include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")',
    "isUniversalApk = true",
    "-keepclasseswithmembernames,includedescriptorclasses class *",
    "-keep class com.kotestrategyz.android.** { *; }",
    "@com.google.gson.annotations.SerializedName <fields>;",
)
for marker in required_prepare:
    if marker not in prepare:
        raise SystemExit(f"Release optimization configuration missing: {marker}")

required_workflow = (
    "Build universal and per-ABI APKs",
    'UNIVERSAL="$APK_DIR/app-universal-$APK_VARIANT.apk"',
    'APK="$APK_DIR/app-$abi-$APK_VARIANT.apk"',
    'test -s "$UNIVERSAL"',
    'test -s "$APK"',
)
for marker in required_workflow:
    if marker not in workflow:
        raise SystemExit(f"Single-pass ABI build wiring missing: {marker}")

if "KSZ_ABI_FILTERS" in prepare or "KSZ_ABI_FILTERS" in workflow:
    raise SystemExit("Obsolete repeated per-ABI build override remains")

print("Release R8/resource shrinking and single-pass ABI split guards: PASS")
