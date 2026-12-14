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
if 'setOnClickListener { openLocalMtProtoInTelegram() }' not in awg_screen:
    raise SystemExit("Local MTProto card must open Telegram with a prefilled tg://proxy link")
if 'MtProtoSecretStore(prefs).loadOrCreate()' not in awg_screen or 'settings.telegramDeepLink()' not in awg_screen:
    raise SystemExit("Telegram proxy link must reuse the encrypted local relay secret")
if 'private fun showTelegramInfo()' not in awg_screen or '.setPositiveButton("ОК", null)' not in awg_screen:
    raise SystemExit("AmneziaWG information dialog must remain available with a single OK action")
for obsolete in ('telegramAction = Button(this)', 'tlsMatrixAction', 'openTlsDiagnostics()'):
    if obsolete in awg_screen:
        raise SystemExit(f"Obsolete duplicate AmneziaWG action must stay removed: {obsolete}")

typography = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszTypography.kt").read_text(encoding="utf-8")
diagnostics_screen = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
for item in ['Typeface.create(family, style)', '"sans-serif-medium"', '"sans-serif"', "includeFontPadding = false", "root.isAllCaps = false"]:
    if item not in typography:
        raise SystemExit(f"Shared Android typography is missing: {item}")
if "KszTypography.applyRecursively(scroll)" not in awg_screen or "KszTypography.applyRecursively(scroll)" not in diagnostics_screen:
    raise SystemExit("Shared typography must be applied to both Amnezia and diagnostics screens")

relay_service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
if "MtProtoProxyServer(" not in relay_service or "server.start()" not in relay_service:
    raise SystemExit("MTProto relay must remain wired to the active AmneziaWG service")
if "startJob?.isActive == true" not in relay_service:
    raise SystemExit("Amnezia MTProto service must ignore duplicate START intents")

print("UI navigation contract OK: MTProto is only inside AmneziaWG.")
