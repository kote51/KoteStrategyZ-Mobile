#!/usr/bin/env python3
"""Ensure APK packaging stays opt-in until roadmap validation is complete."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
workflow = (root / ".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")

dispatch = workflow.split("workflow_dispatch:", 1)[1].split("\n  pull_request:", 1)[0]
if "build_apk:" not in dispatch or "default: false" not in dispatch:
    raise SystemExit("Manual APK builds must default to disabled")

manual = "github.event_name == 'workflow_dispatch' && inputs.build_apk == true"

def step_block(name):
    marker = f"- name: {name}\n"
    if marker not in workflow:
        raise SystemExit(f"Missing step: {name}")
    return workflow.split(marker, 1)[1].split("\n      - name:", 1)[0]

for name in (
    "Prepare release signing",
    "Build APK",
    "Build per-ABI APKs",
    "Verify every APK signature and alignment",
    "Stage APK and source",
    "Upload APK",
):
    block = step_block(name)
    if manual not in block:
        raise SystemExit(f"{name} must require an explicit manual build_apk=true dispatch")

compile_only = step_block("Compile Android sources without assembling APK")
if ":app:compileDebugSources" not in compile_only or "assemble" in compile_only:
    raise SystemExit("Roadmap CI must compile Android sources without assembling APKs")

print("APK build policy OK: packaging is manual opt-in; regular CI remains compile/test only.")
