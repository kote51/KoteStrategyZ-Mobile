#!/usr/bin/env python3
"""Guard the agreed navigation: Telegram MTProto lives only inside AmneziaWG."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
generator = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")
awg_screen = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")

for forbidden in ('@+id/mtproto_button', 'binding.mtprotoButton'):
    if forbidden in generator:
        raise SystemExit(f"Main-screen MTProto navigation regressed: {forbidden}")

if '@+id/awg_button' not in generator:
    raise SystemExit("Main screen must retain the AmneziaWG entry")
if '@+id/diagnostics_button' not in generator:
    raise SystemExit("Main screen must retain Network Lab entry")

# The AmneziaWG screen keeps MTProto status/configuration but removes the
# duplicate "open Telegram" and TLS-diagnostics buttons; diagnostics live in Network Lab.
if 'telegramCard' not in awg_screen or 'telegramState' not in awg_screen:
    raise SystemExit("AmneziaWG must retain the Telegram/MTProto status card")
if 'telegramCard.setOnClickListener { showMtProxyDialog() }' not in awg_screen:
    raise SystemExit("MTProxy configuration must remain accessible from the status card")
if 'private fun showTelegramInfo()' not in awg_screen or '.setPositiveButton("ОК", null)' not in awg_screen:
    raise SystemExit("AmneziaWG information dialog must remain available with a single OK action")
for obsolete in ('telegramAction = Button(this)', 'tlsMatrixAction', 'openTlsDiagnostics()'):
    if obsolete in awg_screen:
        raise SystemExit(f"Obsolete duplicate AmneziaWG action must stay removed: {obsolete}")

relay_service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
if "MtProtoProxyServer(" not in relay_service or "server.start()" not in relay_service:
    raise SystemExit("MTProto relay must remain wired to the active AmneziaWG service")

print("UI navigation contract OK: MTProto is only inside AmneziaWG.")
