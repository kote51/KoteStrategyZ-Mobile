#!/usr/bin/env python3
"""Enable a guarded R8 release pass and install KSZ JNI/serialization keep rules."""
from pathlib import Path
import re
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: patch-r8-config.py <generated-ByeDPIAndroid>")

root = Path(sys.argv[1])
gradle = root / "app/build.gradle.kts"
rules = root / "app/proguard-rules.pro"
source = gradle.read_text(encoding="utf-8")
match = re.search(r"buildTypes\s*\{(?:(?!^\s*\}).)*?release\s*\{(.*?)^\s*\}", source, re.S | re.M)
if not match:
    raise SystemExit("Generated Android release build type was not found")
block = match.group(1)

def set_boolean(block: str, name: str, value: bool) -> str:
    # Generated upstream Gradle files may already contain the property. Replace
    # every occurrence and collapse duplicates: a later assignment otherwise
    # overrides the guarded value (e.g. true followed by false).
    pattern = re.compile(rf"^([ \t]*){re.escape(name)}\s*=\s*(?:true|false)\s*$")
    lines = block.splitlines()
    updated = []
    found = False
    for line in lines:
        match = pattern.fullmatch(line)
        if not match:
            updated.append(line)
            continue
        if not found:
            updated.append(f"{match.group(1)}{name} = {str(value).lower()}")
            found = True
    if not found:
        updated.append(f"            {name} = {str(value).lower()}")
    return "\n".join(updated) + ("\n" if block.endswith("\n") else "")

block = set_boolean(block, "isMinifyEnabled", True)
# Resource shrinking is deliberately separate: enable code shrinking first,
# then measure resource shrink safety independently after runtime validation.
block = set_boolean(block, "isShrinkResources", False)
source = source[:match.start(1)] + block + source[match.end(1):]
gradle.write_text(source, encoding="utf-8")

keep_rules = """
# KSZ R8 safety: preserve JNI entry points and names resolved from native code.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation,AnnotationDefault
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.kotestrategyz.android.KSZByeByeDpiNative { *; }
-keep class org.amnezia.awg.GoBackend {
    native <methods>;
}
-keep class com.kotestrategyz.android.KszPhysicalNetworkSocketBinder {
    public static int bindSocketFd(int, int, long);
    public static int verifySocketSourceFd(int, int, long);
}

# Gson reads persisted KSZ model fields reflectively; preserve their serialized names.
-keepclassmembers class com.kotestrategyz.** {
    <fields>;
}
-keepclassmembers enum com.kotestrategyz.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
""".lstrip()

existing = rules.read_text(encoding="utf-8") if rules.exists() else ""
marker = "# KSZ R8 safety: preserve JNI entry points and names resolved from native code."
if marker not in existing:
    rules.write_text(existing.rstrip() + ("\n\n" if existing.strip() else "") + keep_rules, encoding="utf-8")

# Fail closed if a future upstream Gradle template or rerun removes a required guard.
final_gradle = gradle.read_text(encoding="utf-8")
final_rules = rules.read_text(encoding="utf-8")
final_match = re.search(r"buildTypes\s*\{(?:(?!^\s*\}).)*?release\s*\{(.*?)^\s*\}", final_gradle, re.S | re.M)
if not final_match or "isMinifyEnabled = true" not in final_match.group(1):
    raise SystemExit("R8 is not enabled in the generated release build")
if "isShrinkResources = false" not in final_match.group(1):
    raise SystemExit("Resource shrinking must remain disabled during the R8 rollout")
for token in (
    "-keepclasseswithmembernames,includedescriptorclasses class *",
    "com.kotestrategyz.android.KSZByeByeDpiNative",
    "org.amnezia.awg.GoBackend",
    "bindSocketFd(int, int, long)",
    "verifySocketSourceFd(int, int, long)",
    "-keepclassmembers class com.kotestrategyz.**",
):
    if token not in final_rules:
        raise SystemExit("Required KSZ R8 keep rule missing: " + token)
print("KSZ R8 enabled; JNI names and Gson model field names protected; resource shrinking remains off.")
