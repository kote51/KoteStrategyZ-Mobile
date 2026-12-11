#!/usr/bin/env python3
"""Source-level privacy regression checks for the persistent KSZ event journal."""

from pathlib import Path

source = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(
    encoding="utf-8"
)

required = {
    "credential assignment redaction": "proxy-authorization|api.?key|access.?key",
    "bearer token redaction": r"Bearer\\s+",
    "URL query credential redaction": "access_token|refresh_token|token|api_key",
    "local IPv4 redaction": r"192\\.168\\.",
    "bounded event journal": "MAX_BYTES = 128 * 1024",
    "bounded retained tail": "KEEP_BYTES = 96 * 1024",
    "allow-listed event metadata": "filter { it.key in allowedKeys }",
    "atomic latest report": "AtomicFile",
}

missing = [label for label, marker in required.items() if marker not in source]
if missing:
    raise SystemExit("KSZ event-log privacy regression: missing " + ", ".join(missing))

# Guard against accidentally adding obvious secret-bearing fields to the allow-list.
allowlist = source.split("private val allowedKeys = setOf(", 1)[1].split(")", 1)[0]
for forbidden in ('"private_key"', '"preshared_key"', '"password"', '"token"', '"secret"', '"authorization"'):
    if forbidden in allowlist:
        raise SystemExit(f"Sensitive event-log field must not be allow-listed: {forbidden}")

print("KSZ event-log privacy regression checks passed")
