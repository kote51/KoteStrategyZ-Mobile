#!/usr/bin/env python3
"""Force KSZ generated Release builds to remain unminified and unshrunk."""
from pathlib import Path
import re
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: disable-release-minification.py <generated-ByeDPIAndroid>")

root = Path(sys.argv[1])
gradle = root / "app/build.gradle.kts"
rules = root / "app/proguard-rules.pro"
source = gradle.read_text(encoding="utf-8")
def find_release_block(source: str):
    """Find the generated Kotlin DSL Release block without a dot-all brace regex."""
    build_types = re.search(
        r"(?ms)^[ \t]*buildTypes[ \t]*\{(.*?)^[ \t]{4}\}",
        source,
    )
    if not build_types:
        return None
    # Search in the original source so Match offsets remain absolute.
    # Applying offsets from build_types.group(1) to the full file silently
    # edits the wrong region and drops flags that are absent upstream.
    pattern = re.compile(
        r"(?ms)^[ \t]{8}release[ \t]*\{(.*?)^[ \t]{8}\}"
    )
    return pattern.search(source, build_types.start(1), build_types.end(1))

release = find_release_block(source)
if not release:
    raise SystemExit("Generated Android release build type was not found")

def set_false(block: str, name: str) -> str:
    """Replace direct Release assignments with one explicit false value."""
    lines = block.splitlines()
    pattern = re.compile(
        rf"^([ \t]*){re.escape(name)}[ \t]*=[ \t]*(?:true|false)[ \t]*(?://.*)?$"
    )
    output = []
    inserted = False
    for line in lines:
        match = pattern.fullmatch(line)
        if not match:
            output.append(line)
            continue
        if not inserted:
            output.append(f"{match.group(1)}{name} = false")
            inserted = True
    if not inserted:
        output.append(f"            {name} = false")
    return "\n".join(output) + "\n"

block = set_false(release.group(1), "isMinifyEnabled")
block = set_false(block, "isShrinkResources")
source = source[:release.start(1)] + block + source[release.end(1):]
gradle.write_text(source, encoding="utf-8")

# Remove only the KSZ-specific keep-rule block previously appended by the
# experimental R8 patch. Preserve any upstream/default ProGuard content.
marker = "# KSZ R8 safety: preserve JNI entry points and names resolved from native code."
if rules.exists():
    existing = rules.read_text(encoding="utf-8")
    if marker in existing:
        prefix = existing.split(marker, 1)[0].rstrip()
        rules.write_text(prefix + ("\n" if prefix else ""), encoding="utf-8")

final_source = gradle.read_text(encoding="utf-8")
final_release = find_release_block(final_source)
if not final_release:
    raise SystemExit("Generated Android release build type disappeared")
for name in ("isMinifyEnabled", "isShrinkResources"):
    values = re.findall(rf"^\s*{name}\s*=\s*(true|false)\s*$", final_release.group(1), re.M)
    if values != ["false"]:
        raise SystemExit(f"{name} must be exactly false in KSZ Release; found {values}")
if rules.exists() and marker in rules.read_text(encoding="utf-8"):
    raise SystemExit("Experimental KSZ R8 keep-rule block was not removed")
print("KSZ Release minification and resource shrinking are disabled.")
