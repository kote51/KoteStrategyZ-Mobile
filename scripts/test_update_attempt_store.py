#!/usr/bin/env python3
"""Static privacy and durability contract for the encrypted APK update journal."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
store = (ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszUpdateAttemptStore.kt").read_text()
model = (ROOT / "core/src/main/kotlin/com/kotestrategyz/core/KszUpdateHistory.kt").read_text()
workflow = (ROOT / ".github/workflows/android-engine-apk.yml").read_text()

for token in (
    "UpdateAttemptJournal",
    "DEFAULT_CAPACITY",
    "AtomicFile",
    "startWrite()",
    "finishWrite(output)",
    "failWrite(output)",
    "noBackupFilesDir",
    '"AndroidKeyStore"',
    "AES/GCM/NoPadding",
    ".setKeySize(256)",
    "GCMParameterSpec(TAG_BITS",
    "cipher.updateAAD(AAD)",
    "MAX_RECORDS = UpdateAttemptJournal.DEFAULT_CAPACITY",
    "fun list(context: Context)",
    "fun get(context: Context",
    "fun upsert(context: Context",
    "fun delete(context: Context",
    "fun clear(context: Context)",
    "fun exportRedacted(context: Context)",
    '"ksz-update-attempt-history"',
    "UPDATE_STORE_DUPLICATE_ID",
    "UPDATE_STORE_SIZE_INVALID",
):
    if token not in store:
        raise SystemExit(f"Encrypted update journal contract missing: {token}")

for token in (
    "expectedSha256",
    "observedSha256",
    "signingCertificateSha256",
    "reasonCode",
    "Regex(\"[A-Z0-9_]{1,64}\")",
):
    if token not in model:
        raise SystemExit(f"Portable update journal privacy model missing: {token}")

for forbidden in ("download_url", "authorization", "password", "private_key", "raw_exception"):
    if forbidden in store.lower():
        raise SystemExit(f"Sensitive field unexpectedly persisted: {forbidden}")

if "python3 scripts/test_update_attempt_store.py" not in workflow:
    raise SystemExit("Android workflow does not execute encrypted update journal contract")

print("Encrypted APK update attempt storage contract: OK")
