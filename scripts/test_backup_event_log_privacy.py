#!/usr/bin/env python3
"""Source-contract regression checks for settings backup and event-log privacy."""
from pathlib import Path

backup = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszSettingsBackup.kt").read_text(encoding="utf-8")
event_log = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")

for token in ("api.?key", "access.?key", "client.?secret", "cookie", "authorization", "mtproto", "config"):
    if token not in backup:
        raise SystemExit(f"Settings backup sensitive-key filter missing: {token}")
for token in ("MAX_CHARS", "BACKUP_TOO_LARGE", "BACKUP_FORMAT_UNSUPPORTED", "BACKUP_VERSION_UNSUPPORTED", "BACKUP_SETTINGS_MISSING", "BACKUP_COMMIT_FAILED"):
    if token not in backup:
        raise SystemExit(f"Settings backup validation missing: {token}")
if "require(restored > 0)" not in backup:
    raise SystemExit("Empty/incompatible backups must not overwrite preferences")

for token in ("api.?key", "access.?key", "client.?secret", "cookie", "credential", "[REDACTED]", "Bearer", "access_token", "refresh_token", "[LOCAL_IP]", "192\\\\.168\\\\."):
    if token not in event_log:
        raise SystemExit(f"Event log secret redaction missing: {token}")
for token in ('"probe_detail"', '"latency_ms"', '"max_attempts"', '"failure_stage"', '"action"', '"route_mode"', '"service_owner"', '"startup_complete"', '"start_id"', '"client_port"', '"secret_configured"', '"tcp_attempts"'):
    if token not in event_log:
        raise SystemExit(f"Event log is dropping diagnostic metadata: {token}")
for token in ("MAX_BYTES = 128 * 1024", "KEEP_BYTES = 96 * 1024", "AtomicFile", "channel.lock()", "fileLock.release()", "fun clear(context: Context): Boolean", "raf.setLength(0L)", "fun clearLatestReport(context: Context): Boolean", "AtomicFile(File(context.applicationContext.filesDir, LATEST_REPORT_FILE)).delete()"):
    if token not in event_log:
        raise SystemExit(f"Event log durability/bounds missing: {token}")
if "report.take(256 * 1024)" not in event_log:
    raise SystemExit("Latest diagnostic snapshot must remain bounded")

activity = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
for token in (
    'text = "Экспорт настроек"',
    'text = "Импорт настроек"',
    "private fun exportSettingsBackup()",
    "private fun importSettingsBackup()",
    "private fun readBackupPayload(uri: android.net.Uri)",
    "result.length + count <= 1_048_576",
    "private fun confirmBackupImport(payload: String)",
    '.setPositiveButton("Восстановить")',
    "KszSettingsBackup.restore(this, selected)",
    '.setNeutralButton("Очистить")',
    "KszEventLog.clear(this)",
    "KszEventLog.clearLatestReport(this)",
    "latestReport = \"\"",
    "Журнал событий и последний отчёт диагностики очищены.",
    "exportBackupRequestCode",
    "importBackupRequestCode",
):
    if token not in activity:
        raise SystemExit(f"Settings backup UI safety contract missing: {token}")
if activity.index("private fun confirmBackupImport(payload: String)") > activity.index("KszSettingsBackup.restore(this, selected)"):
    raise SystemExit("Backup restore must be gated by the explicit confirmation dialog")

print("KSZ backup filtering, event-log privacy/bounds, and confirmed import/export UI: OK")
