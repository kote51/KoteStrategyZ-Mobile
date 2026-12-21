#!/usr/bin/env python3
"""Guard the agreed navigation: Telegram starts the local MTProto relay on demand."""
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

# Telegram card starts the standalone relay and only then opens its deep link.
if 'telegramCard' not in awg_screen or 'telegramState' not in awg_screen:
    raise SystemExit("AmneziaWG must retain the Telegram/MTProto status card")
if 'setOnClickListener { startLocalMtProtoAndOpenTelegram() }' not in awg_screen:
    raise SystemExit("Local MTProto card must start the relay before opening Telegram")
start_flow = awg_screen.split("private fun startLocalMtProtoAndOpenTelegram()", 1)[1].split(
    "private fun openLocalMtProtoInTelegram()", 1
)[0]
for required in (
    "AmneziaMtProtoRelayService.start(applicationContext)",
    "withTimeoutOrNull(15_000L)",
    'prefs.getBoolean("ksz_mtproto_proxy_running", false)',
    "openLocalMtProtoInTelegram()",
):
    if required not in start_flow:
        raise SystemExit(f"Telegram card startup flow is missing: {required}")
telegram_link = awg_screen.split("private fun openLocalMtProtoInTelegram()", 1)[1].split(
    "private fun showMtProxyDialog()", 1
)[0]
if 'MtProtoSecretStore(prefs).loadOrCreate()' not in telegram_link or 'settings.telegramDeepLink()' not in telegram_link:
    raise SystemExit("Telegram proxy link must reuse the encrypted local relay secret")
if 'check(state == "READY" || state == "DEGRADED" || state == "RECOVERING" || state == "STARTING" || state == "WAITING_FOR_NETWORK")' not in telegram_link:
    raise SystemExit("Telegram link must remain available while the listener is preserved in WAITING_FOR_NETWORK")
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

# Config management is a single entry point; existing workflows remain the actions behind it.
for required in (
    'private lateinit var managerAction: Button',
    'setOnClickListener { showConfigManagerDialog() }',
    '.setTitle("KSZ · Менеджер конфигураций")',
    'importAction.performClick()',
    'profilesAction.performClick()',
    'whitelistAction.performClick()',
    'generatorAction.performClick()',
    'importAction.visibility = View.GONE',
    'profilesAction.visibility = View.GONE',
    'whitelistAction.visibility = View.GONE',
    'generatorAction.visibility = View.GONE',
):
    if required not in awg_screen:
        raise SystemExit(f"Config manager navigation is missing: {required}")

relay_service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
if "MtProtoProxyServer(" not in relay_service or "server.start()" not in relay_service:
    raise SystemExit("MTProto relay must remain wired to its foreground service lifecycle")
if "startForegroundService" not in relay_service:
    raise SystemExit("MTProto relay must be independently startable as a foreground service")
if "startJob?.isActive == true" not in relay_service:
    raise SystemExit("Amnezia MTProto service must ignore duplicate START intents")

print("UI navigation contract OK: Telegram card starts the local MTProto relay on demand.")
