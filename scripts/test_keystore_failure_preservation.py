#!/usr/bin/env python3
"""Source-level regression guards for preserving Android Keystore ciphertext.

These checks are deliberately not described as runtime cryptographic tests.
They ensure failure paths do not erase encrypted state or silently rotate secrets.
"""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SAVED_CONFIG = ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/SavedAmneziaConfigStore.kt"
MTPROTO_SECRET = ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoSecretStore.kt"


def require(condition: bool, message: str) -> None:
    if not condition:
        raise SystemExit(f"SECURITY REGRESSION: {message}")


saved = SAVED_CONFIG.read_text(encoding="utf-8")
saved_catch = saved.split("} catch (error: Exception) {", 1)
require(len(saved_catch) == 2, "saved AWG config load failure handler is missing")
saved_failure = saved_catch[1].split("\n        }", 1)[0]
require("IllegalStateException" in saved_failure, "saved AWG config failure must be surfaced")
require("prefs.edit()" not in saved_failure, "saved AWG config failure must not mutate preferences")
require("remove(CONFIG)" not in saved_failure, "saved AWG ciphertext must survive decryption failure")
require("remove(DISPLAY_NAME)" not in saved_failure, "saved AWG display metadata must survive decryption failure")

secret = MTPROTO_SECRET.read_text(encoding="utf-8")
encrypted_read = secret.split('preferences.getString(ENCRYPTED_PREF, null)?.let { encoded ->', 1)
require(len(encrypted_read) == 2, "encrypted MTProto secret load path is missing")
secret_failure = encrypted_read[1].split("\n        }", 1)[0]
require("IllegalStateException" in secret_failure, "MTProto decrypt failure must be surfaced")
require("remove(ENCRYPTED_PREF)" not in secret_failure, "MTProto ciphertext must survive decryption failure")
require("deleteKey()" not in secret_failure, "MTProto Keystore key must not be deleted on read failure")
require("MtProtoProxySettings.generate()" not in secret_failure, "MTProto secret must not rotate on decrypt failure")

print("Keystore failure-preservation source guards passed.")
