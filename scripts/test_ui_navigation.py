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

if 'android:id="@+id/dpi_indicator"' not in generator or 'android:id="@+id/awg_indicator"' not in generator:
    raise SystemExit("Main dashboard must show separate DPI and AmneziaWG status lamps")
if "ObjectAnimator.ofFloat(indicator, \"alpha\", 0.35f, 1f)" not in generator:
    raise SystemExit("Active engine indicators must animate")
if 'app:showAsAction="always"' not in generator or 'action_save_logs' in generator:
    raise SystemExit("Main toolbar must expose only the settings gear; log export belongs in Diagnostics")
if 'setPositiveButton("ОК", null)' not in awg_screen or '.setNeutralButton(' in awg_screen[awg_screen.find("private fun showTelegramInfo"):awg_screen.find("private fun connectSaved")]:
    raise SystemExit("Amnezia info dialog must be short and have only one OK button")
if "Настройки DPI" not in generator:
    raise SystemExit("Settings gear must open the unified DPI settings screen")
diagnostics_text = diagnostics
for required in (
    "checkForUpdates()",
    "https://api.github.com/repos/kote51/KoteStrategyZ-Mobile/releases/latest",
    "createSettingsBackup()",
    "restoreSettingsBackup()",
    "confirmFactoryReset()",
    "isSensitivePreference",
    "measureAppResources()",
    "openAwgGenerator()",
    "https://warp-generation-config.github.io/",
):
    if required not in diagnostics_text:
        raise SystemExit(f"Diagnostics is missing requested tool: {required}")
if "secret" not in diagnostics_text or "private" not in diagnostics_text or "password" not in diagnostics_text:
    raise SystemExit("Settings backup must exclude secrets and credentials")
if "KszEventLog.writeLatestReport(this, updatedReport)" not in diagnostics_text:
    raise SystemExit("TLS diagnostics must still be persisted in the shared report")
print("UI navigation contract OK: Amnezia is compact; TLS is in Diagnostics; DPI action is wired.")
