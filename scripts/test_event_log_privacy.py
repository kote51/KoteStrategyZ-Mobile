#!/usr/bin/env python3
"""Source-level privacy and bounded-storage regression checks for KSZ event logs."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
source = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
required = (
    "api.?key",
    "access.?key",
    "client.?secret",
    "cookie",
    "credential",
    "Bearer",
    "access_token",
    "refresh_token",
    "[LOCAL_IP]",
    "MAX_BYTES = 128 * 1024",
    "KEEP_BYTES = 96 * 1024",
    "filter { it.key in allowedKeys }",
    "AtomicFile",
    "channel.lock()",
    "fileLock.release()",
    "session_id",
)
missing = [token for token in required if token not in source]
if missing:
    raise SystemExit("KSZ event-log privacy/durability regression: missing " + ", ".join(missing))

allowlist = source.split("private val allowedKeys = setOf(", 1)[1].split(")", 1)[0]
for forbidden in ('"private_key"', '"preshared_key"', '"password"', '"token"', '"secret"', '"authorization"', '"cookie"'):
    if forbidden in allowlist:
        raise SystemExit(f"Sensitive event metadata key must not be allow-listed: {forbidden}")

print("KSZ event-log secret redaction, allow-list, and bounded atomic storage: OK")
