#!/usr/bin/env python3
"""Guard KSZ navigation: MTProto status in AmneziaWG, TLS in Diagnostics."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
generator = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")
awg_screen = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")
diagnostics = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")

for forbidden in ('@+id/mtproto_button', 'binding.mtprotoButton'):
    if forbidden in generator:
        raise SystemExit(f"Main-screen MTProto navigation regressed: {forbidden}")

if '@+id/awg_button' not in generator:
    raise SystemExit("Main screen must retain the AmneziaWG entry")
if '@+id/diagnostics_button' not in generator:
    raise SystemExit("Main screen must retain Network Lab entry")

if 'telegramState = TextView(this)' not in awg_screen:
    raise SystemExit("AmneziaWG must retain the live MTProto status card")
for forbidden in ("telegramAction", "tlsMatrixAction", "openTelegramProxy", "runTlsMatrix"):
    if forbidden in awg_screen:
        raise SystemExit(f"AmneziaWG screen must not contain {forbidden}")
if 'text = "TLS Telegram через AmneziaWG"' not in diagnostics:
    raise SystemExit("TLS diagnostics must live in Network Diagnostics")
if "setOnClickListener { runTelegramTlsMatrix() }" not in diagnostics:
    raise SystemExit("TLS diagnostics button is not wired to its handler")
if "dpi_action_clicked" not in generator or "AppStatus.Halted -> {" not in generator or "AppStatus.Running -> {" not in generator:
    raise SystemExit("DPI main action must start/stop the engine and log each click")
if "                        start()" not in generator or "                        stop()" not in generator:
    raise SystemExit("DPI action must invoke the upstream engine start/stop methods")
if "dpi_action_blocked" not in generator or "awg_owns_android_vpn_slot" not in generator:
    raise SystemExit("DPI must explain and log the Android VPN-slot conflict with AmneziaWG")

print("UI navigation contract OK: Amnezia is compact; TLS is in Diagnostics; DPI action is wired.")
