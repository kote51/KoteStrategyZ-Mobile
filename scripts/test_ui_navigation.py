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

if 'telegramAction = Button(this)' not in awg_screen or 'setOnClickListener { openTelegramProxy() }' not in awg_screen:
    raise SystemExit("Telegram MTProto action must remain inside AmneziaWgActivity")
if 'private fun openTelegramProxy()' not in awg_screen:
    raise SystemExit("AmneziaWG Telegram action has no MTProto handler")

print("UI navigation contract OK: MTProto is only inside AmneziaWG.")
