#!/usr/bin/env python3
"""Ensure trusted development pushes build debug APKs while PR checks stay compile-only."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
workflow = (root / ".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")

if "build_apk:" not in workflow or "default: true" not in workflow:
    raise SystemExit("Manual APK builds must default to enabled")

main_push = "github.event_name == 'push' && github.ref == 'refs/heads/main'"
manual = "github.event_name == 'workflow_dispatch' && inputs.build_apk == true"
development_push = "github.event_name == 'push' && github.ref == 'refs/heads/work/ksz-45-mtproto-route-modes'"

def step_block(name):
    marker = f"- name: {name}\n"
    if marker not in workflow:
        raise SystemExit(f"Missing step: {name}")
    return workflow.split(marker, 1)[1].split("\n      - name:", 1)[0]

for name in ("Prepare release signing", "Normalize APK signing schemes for Android compatibility"):
    block = step_block(name)
    if main_push not in block or manual not in block or development_push in block:
        raise SystemExit(f"Release signing must remain limited to main/manual runs: {name}")

for name in ("Build APK", "Build per-ABI APKs", "Verify every APK signature and alignment", "Stage APK and source", "Upload APK"):
    block = step_block(name)
    if main_push not in block or manual not in block or development_push not in block:
        raise SystemExit(f"APK artifact step must include main, manual, and trusted development pushes: {name}")

compile_only = step_block("Compile Android sources without assembling APK")
if ":app:compileDebugSources" not in compile_only or "assemble" in compile_only:
    raise SystemExit("PR/development compile step must not assemble APKs")

print("APK build policy OK: main/manual release builds; trusted work-branch debug APKs; PR checks compile-only.")
