#!/usr/bin/env python3
"""Ensure main pushes build APKs while PR checks stay compile-only."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
workflow = (root / ".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")

if "build_apk:" not in workflow or "default: true" not in workflow:
    raise SystemExit("Manual APK builds must default to enabled")

trigger = "github.event_name == 'push' && github.ref == 'refs/heads/main'"
manual = "github.event_name == 'workflow_dispatch' && inputs.build_apk == true"
release_steps = (
    "Prepare release signing",
    "Build APK",
    "Build per-ABI APKs",
    "Verify every APK signature and alignment",
    "Stage APK and source",
    "Upload APK",
)
for name in release_steps:
    marker = f"- name: {name}\n"
    if marker not in workflow:
        raise SystemExit(f"Missing release step: {name}")
    block = workflow.split(marker, 1)[1].split("\n      - name:", 1)[0]
    if trigger not in block or manual not in block:
        raise SystemExit(f"Release step must run on main pushes and opted-in manual runs: {name}")

compile_only = workflow.split("- name: Compile Android sources without assembling APK\n", 1)[1].split("\n      - name:", 1)[0]
if ":app:compileDebugSources" not in compile_only or "assemble" in compile_only:
    raise SystemExit("PR/development compile step must not assemble APKs")

normalize = workflow.split("- name: Normalize APK signing schemes for Android compatibility\n", 1)[1].split("\n      - name:", 1)[0]
if trigger not in normalize or manual not in normalize:
    raise SystemExit("APK signing normalization must run on main pushes and opted-in manual runs")

print("APK build policy OK: main pushes build APKs; PR checks remain compile-only.")
