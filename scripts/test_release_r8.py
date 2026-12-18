#!/usr/bin/env python3
"""Verify the generated KSZ release R8 configuration and guarded keep rules."""
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
gradle = (root / "engine/ByeDPIAndroid/app/build.gradle.kts").read_text(encoding="utf-8")
rules = (root / "engine/ByeDPIAndroid/app/proguard-rules.pro").read_text(encoding="utf-8")
workflow = (root / ".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")
release = re.search(r"buildTypes\s*\{(?:(?!^\s*\}).)*?release\s*\{(.*?)^\s*\}", gradle, re.S | re.M)
if not release:
    raise SystemExit("Generated Android release build type was not found")
block = release.group(1)
minify_values = re.findall(r"^\\s*isMinifyEnabled\\s*=\\s*(true|false)\\s*$", block, re.M)
if minify_values != ["true"]:
    raise SystemExit(f"KSZ release must contain exactly one isMinifyEnabled = true assignment; found {minify_values}")
shrink_values = re.findall(r"^\\s*isShrinkResources\\s*=\\s*(true|false)\\s*$", block, re.M)
if shrink_values != ["false"]:
    raise SystemExit(f"Resource shrinking must contain exactly one isShrinkResources = false assignment; found {shrink_values}")
for token in (
    "-keepclasseswithmembernames,includedescriptorclasses class *",
    "com.kotestrategyz.android.KSZByeByeDpiNative",
    "org.amnezia.awg.GoBackend",
    "bindSocketFd(int, int, long)",
    "verifySocketSourceFd(int, int, long)",
    "-keepclassmembers class com.kotestrategyz.**",
    "Signature,InnerClasses,EnclosingMethod,*Annotation,AnnotationDefault",
):
    if token not in rules:
        raise SystemExit("Required KSZ R8 keep rule missing: " + token)
if "python3 scripts/patch-r8-config.py engine/ByeDPIAndroid" not in workflow:
    raise SystemExit("CI does not apply the guarded R8 configuration")
r8_invocation = re.search(
    r"(?m)^\s*\./gradlew\b[^\n]*\s:app:minifyReleaseWithR8\b[^\n]*$",
    workflow,
)
if not r8_invocation:
    raise SystemExit("CI does not execute the release R8 minification task")
if "Build APK" in workflow and "minifyReleaseWithR8" not in workflow:
    raise SystemExit("Release minification task is missing")
print("KSZ R8 configuration and JNI/Gson keep-rule contract passed.")
