#!/usr/bin/env python3
"""Guard that every generated KSZ Release build remains unminified."""
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
gradle = (root / "engine/ByeDPIAndroid/app/build.gradle.kts").read_text(encoding="utf-8")
rules_path = root / "engine/ByeDPIAndroid/app/proguard-rules.pro"
rules = rules_path.read_text(encoding="utf-8") if rules_path.exists() else ""
workflow = (root / ".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")
prepare = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")

release = re.search(
    r"buildTypes\s*\{(?:(?!^\s*\}).)*?release\s*\{(.*?)^\s*\}",
    gradle,
    re.S | re.M,
)
if not release:
    raise SystemExit("Generated Android release build type was not found")
block = release.group(1)
for name in ("isMinifyEnabled", "isShrinkResources"):
    values = re.findall(rf"^\s*{name}\s*=\s*(true|false)\s*$", block, re.M)
    if values != ["false"]:
        raise SystemExit(f"{name} must be exactly false; found {values}")

if "isMinifyEnabled = false" not in prepare or "isShrinkResources = false" not in prepare:
    raise SystemExit("Source preparation must generate an unminified, unshrunk Release build")
if "isMinifyEnabled = true" in prepare or "isShrinkResources = true" in prepare:
    raise SystemExit("Source preparation must not enable code or resource shrinking")
if "KSZ R8 safety:" in rules:
    raise SystemExit("Obsolete KSZ R8 keep rules remain in generated ProGuard file")
for forbidden in ("minifyReleaseWithR8", "patch-r8-config.py", "test_release_r8.py"):
    if forbidden in workflow:
        raise SystemExit("Android workflow still references removed R8 pipeline: " + forbidden)
if "disable-release-minification.py" not in workflow:
    raise SystemExit("Android workflow does not enforce disabled Release minification")
if "test_release_minification.py" not in workflow:
    raise SystemExit("Android workflow does not verify disabled Release minification")
if ":app:compileReleaseSources" not in workflow:
    raise SystemExit("Android workflow does not compile Release sources")

print("KSZ Release minification policy passed: R8 and resource shrinking are disabled.")
