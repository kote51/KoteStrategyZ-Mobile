#!/usr/bin/env python3
"""Static navigation and privacy contract for the APK version/update history UI."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
activity = (ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text()
store = (ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszUpdateAttemptStore.kt").read_text()

for token in (
    'text = "Версия приложения · История обновлений"',
    "setOnClickListener { showUpdateHistoryDialog() }",
    "private fun showUpdateHistoryDialog()",
    "packageManager.getPackageInfo(packageName, 0)",
    "packageInfo.versionName",
    "packageInfo.versionCode",
    "selectedUpdateChannel()",
    "ReleaseChannel.STABLE",
    "ReleaseChannel.PREVIEW",
    '"ksz_update_channel"',
    "setSingleChoiceItems(channels, selected)",
    "KszUpdateAttemptStore.list(applicationContext)",
    "KszUpdateAttemptStore.exportRedacted(applicationContext)",
    'Intent(Intent.ACTION_SEND)',
    '"application/json"',
    "KszUpdateAttemptStore.clear(applicationContext)",
    'setTitle("Очистить историю обновлений?")',
    "AlertDialog.Builder(this)",
):
    if token not in activity:
        raise SystemExit(f"Update history UI contract missing: {token}")

states = (
    "CHECK_STARTED", "UP_TO_DATE", "UPDATE_AVAILABLE", "RELEASE_LOOKUP_FAILED",
    "ASSET_NOT_FOUND", "DOWNLOAD_FAILED", "CHECKSUM_MISMATCH", "SIGNATURE_INVALID",
    "INCOMPATIBLE_PACKAGE", "INSTALLER_LAUNCHED", "USER_CANCELLED", "INSTALL_PENDING",
    "INSTALL_FAILED", "INSTALLED_VERIFIED", "OUTCOME_UNKNOWN",
)
for state in states:
    if f"UpdateAttemptState.{state}" not in activity:
        raise SystemExit(f"Update history UI has no label for state: {state}")

if "fun exportRedacted(context: Context)" not in store:
    raise SystemExit("Redacted export store API missing")

print("APK version/update history UI contract: OK")
