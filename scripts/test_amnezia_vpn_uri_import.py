#!/usr/bin/env python3
"""Guard the staged Premium vpn:// paste path and secret-storage boundary."""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
activity = (ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text()
store = (ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/SavedAmneziaPremiumSubscriptionStore.kt").read_text()
decoder = (ROOT / "core/src/main/kotlin/com/kotestrategyz/core/AmneziaVpnUriPayload.kt").read_text()

def fail(message: str) -> None:
    print(f"Premium vpn:// import contract: ERROR: {message}", file=sys.stderr)
    raise SystemExit(1)

for token in (
    "Вставить ключ подписки vpn://",
    "showPremiumVpnUriImportDialog()",
    "AmneziaVpnUriPayload.decodePremiumAwg(rawUri)",
    "SavedAmneziaPremiumSubscriptionStore.save(",
    "Gateway retrieval and conversion into a connectable AWG profile are deliberately not implied.",
):
    if token not in activity:
        fail(f"AWG manager is missing expected staged-import behavior: {token}")

for token in (
    "AndroidKeyStore",
    "AES/GCM/NoPadding",
    "AtomicFile",
    "noBackupFilesDir",
    "gatewayApiKey=[REDACTED]",
):
    if token not in store:
        fail(f"subscription store is missing its security boundary: {token}")

if "SharedPreferences" in store or "getSharedPreferences" in store:
    fail("subscription credential must not be stored in preferences")
if "KszEventLog.record" in store:
    fail("storage layer must not emit credential-related events")
if "apiKeyForGatewayRequest()" not in decoder or "gatewayApiKey=[REDACTED]" not in decoder:
    fail("decoder must expose the key only through explicit request accessor and redact toString")

# The staged paste path must not silently treat a Gateway credential as a tunnel config.
start = activity.find("private fun showPremiumVpnUriImportDialog()")
end = activity.find("private fun showPremiumSubscriptionDetailsDialog()", start)
if start < 0 or end < 0:
    fail("cannot locate Premium paste and details methods")
paste_method = activity[start:end]
if re.search(r"\bconnect\s*\(", paste_method):
    fail("Premium subscription paste must not start a tunnel before Gateway retrieval")

print("Premium vpn:// staged import contract: OK (paste UI, explicit limitation, encrypted storage, redacted credential)")
