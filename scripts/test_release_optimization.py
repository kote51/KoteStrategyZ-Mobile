#!/usr/bin/env python3
"""Guard release shrinking and single-pass ABI split configuration."""
from pathlib import Path
import os

root = Path(__file__).resolve().parents[1]
prepare = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")
workflow = (root / ".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")
r8_enabled = os.environ.get("KSZ_ENABLE_R8", "false").lower() in ("1", "true", "yes")

required_prepare = (
    'r8_enabled = __import__("os").environ.get("KSZ_ENABLE_R8", "false").lower() in ("1", "true", "yes")',
    '"armeabi-v7a", "arm64-v8a", "x86", "x86_64"',
    "isUniversalApk = true",
    "-keepclasseswithmembernames,includedescriptorclasses class *",
    "-keep class com.kotestrategyz.android.** { *; }",
    "@com.google.gson.annotations.SerializedName <fields>;",
)
for marker in required_prepare:
    if marker not in prepare:
        raise SystemExit(f"Release optimization configuration missing: {marker}")

expected_minify = "isMinifyEnabled = true" if r8_enabled else "isMinifyEnabled = false"
expected_shrink = "isShrinkResources = true" if r8_enabled else "isShrinkResources = false"
if expected_minify not in prepare or expected_shrink not in prepare:
    raise SystemExit(f"R8 mode mismatch: expected {expected_minify} and {expected_shrink}")

if 'KSZ_ENABLE_R8: "false"' not in workflow:
    raise SystemExit("Unified integration workflow must keep R8 explicitly disabled")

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

mode = "enabled" if r8_enabled else "disabled (control build)"
print(f"Release R8/resource shrinking ({mode}) and single-pass ABI split guards: PASS")
