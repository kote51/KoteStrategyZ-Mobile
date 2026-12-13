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

for token in ("api.?key", "access.?key", "client.?secret", "cookie", "credential", "[REDACTED]"):
    if token not in event_log:
        raise SystemExit(f"Event log secret redaction missing: {token}")
for token in ('"probe_detail"', '"latency_ms"', '"max_attempts"', '"failure_stage"'):
    if token not in event_log:
        raise SystemExit(f"Event log is dropping diagnostic metadata: {token}")
for token in ("MAX_BYTES = 128 * 1024", "KEEP_BYTES = 96 * 1024", "AtomicFile", "channel.lock()", "fileLock.release()"):
    if token not in event_log:
        raise SystemExit(f"Event log durability/bounds missing: {token}")
if "report.take(256 * 1024)" not in event_log:
    raise SystemExit("Latest diagnostic snapshot must remain bounded")

print("KSZ backup filtering and event-log privacy/bounds: OK")
