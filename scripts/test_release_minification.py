#!/usr/bin/env python3
"""Guard that every generated KSZ Release build remains unminified."""
from pathlib import Path
import re
import subprocess
import sys
import tempfile

root = Path(__file__).resolve().parents[1]

# Exercise the production normalizer with realistic source offsets, a duplicated
# upstream minify flag, and the resource-shrinking property absent (as upstream).
# Run it twice to prove normalization is idempotent and inserts exactly one
# explicit false assignment for each Release property.
with tempfile.TemporaryDirectory(prefix="ksz-release-flags-") as temp:
    fixture = Path(temp)
    app = fixture / "app"
    app.mkdir()
    (app / "build.gradle.kts").write_text(
        """plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.example"
    compileSdk = 34

    buildTypes {
        release {
            isMinifyEnabled = true
            isMinifyEnabled = false // upstream declaration
        }
        debug {
            isDebuggable = true
        }
    }
}
""",
        encoding="utf-8",
    )
    script = root / "scripts/disable-release-minification.py"
    for _ in range(2):
        subprocess.run(
            [sys.executable, str(script), str(fixture)],
            check=True,
            capture_output=True,
            text=True,
        )
    fixture_gradle = (app / "build.gradle.kts").read_text(encoding="utf-8")
    fixture_release = find_release_block(fixture_gradle) if "find_release_block" in globals() else None
    if fixture_release is None:
        fixture_release = re.search(
            r"(?ms)^[ \t]{8}release[ \t]*\{(.*?)^[ \t]{8}\}",
            fixture_gradle,
        )
    if not fixture_release:
        raise SystemExit("Release flag normalization fixture lost its Release block")
    for flag in ("isMinifyEnabled", "isShrinkResources"):
        values = re.findall(
            rf"^[ \t]*{flag}[ \t]*=[ \t]*(true|false)[ \t]*$",
            fixture_release.group(1),
            re.M,
        )
        if values != ["false"]:
            raise SystemExit(f"Release flag normalizer is not idempotent for {flag}: {values}")

gradle = (root / "engine/ByeDPIAndroid/app/build.gradle.kts").read_text(encoding="utf-8")
rules_path = root / "engine/ByeDPIAndroid/app/proguard-rules.pro"
rules = rules_path.read_text(encoding="utf-8") if rules_path.exists() else ""
workflow = (root / ".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")

def find_release_block(source: str):
    """Find the generated Kotlin DSL Release block without a dot-all brace regex."""
    build_types = re.search(
        r"(?ms)^[ \t]*buildTypes[ \t]*\{(.*?)^[ \t]{4}\}",
        source,
    )
    if not build_types:
        return None
    return re.search(
        r"(?ms)^[ \t]{8}release[ \t]*\{(.*?)^[ \t]{8}\}",
        build_types.group(1),
    )

release = find_release_block(gradle)
if not release:
    raise SystemExit("Generated Android release build type was not found")
block = release.group(1)
for name in ("isMinifyEnabled", "isShrinkResources"):
    values = re.findall(rf"^\s*{name}\s*=\s*(true|false)\s*$", block, re.M)
    if values != ["false"]:
        raise SystemExit(f"{name} must be exactly false; found {values}")

# The upstream engine is generated at CI time. The repository's preparation
# script therefore cannot contain the generated Gradle flags; the workflow
# must explicitly patch the generated project before validating/compiling it.
prepare_step = workflow.find("./scripts/prepare-engine.sh")
enforce_step = workflow.find("disable-release-minification.py")
verify_step = workflow.find("test_release_minification.py")
if min(prepare_step, enforce_step, verify_step) < 0 or not prepare_step < enforce_step < verify_step:
    raise SystemExit("Workflow must prepare engine, disable Release shrinking, then verify the generated build")

if "KSZ R8 safety:" in rules:
    raise SystemExit("Obsolete KSZ R8 keep rules remain in generated ProGuard file")
for forbidden in ("minifyReleaseWithR8", "patch-r8-config.py", "test_release_r8.py"):
    if forbidden in workflow:
        raise SystemExit("Android workflow still references removed R8 pipeline: " + forbidden)
if ":app:compileReleaseSources" not in workflow:
    raise SystemExit("Android workflow does not compile Release sources")

print("KSZ Release minification policy passed: generated R8 and resource shrinking are disabled.")
