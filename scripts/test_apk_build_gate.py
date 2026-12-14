#!/usr/bin/env python3
"""Ensure routine PR/CI runs never build or publish APKs."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
workflow = (root / ".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")

if "build_apk:" not in workflow or "default: false" not in workflow:
    raise SystemExit("APK builds must be opt-in and default to disabled")

for name in (
    "Prepare release signing",
    "Build APK",
    "Build per-ABI APKs",
    "Verify every APK signature and alignment",
    "Stage APK and source",
    "Upload APK",
):
    marker = f"- name: {name}\n"
    if marker not in workflow:
        raise SystemExit(f"Missing release step: {name}")
    block = workflow.split(marker, 1)[1].split("\n      - name:", 1)[0]
    if "workflow_dispatch" not in block or "inputs.build_apk == true" not in block:
        raise SystemExit(f"Release step is not gated by build_apk: {name}")

compile_only = workflow.split("- name: Compile Android sources without assembling APK\n", 1)[1].split("\n      - name:", 1)[0]
if ":app:compileDebugSources" not in compile_only or "assemble" in compile_only:
    raise SystemExit("Development CI must compile Android sources without assembling an APK")

normalize = workflow.split("- name: Normalize APK signing schemes for Android compatibility\n", 1)[1].split("\n      - name:", 1)[0]
if "workflow_dispatch" not in normalize or "inputs.build_apk == true" not in normalize:
    raise SystemExit("APK signing normalization must be gated by build_apk")

print("APK build gate OK: ordinary CI runs tests only; final APK requires explicit opt-in.")
