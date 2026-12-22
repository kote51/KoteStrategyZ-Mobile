#!/usr/bin/env python3
"""Source-level privacy and bounded-storage regression checks for KSZ event logs."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
source = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
build_script = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")
settings = (root / "settings.gradle.kts").read_text(encoding="utf-8")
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
    "private fun buildSessionHeader(context: Context): String",
    "KSZ_BUILD_HASH",
    "KSZ_BUILD_TIME",
    "sessionHeaderWritten",
    'it.startsWith("build=") || it.substringAfter("] ", "").startsWith("mtproto_")',
    'Class.forName("io.github.dovecoteescapee.byedpi.BuildConfig")',
)
missing = [token for token in required if token not in source]
if missing:
    raise SystemExit("KSZ event-log privacy/durability regression: missing " + ", ".join(missing))

allowlist = source.split("private val allowedKeys = setOf(", 1)[1].split(")", 1)[0]
for forbidden in ('"private_key"', '"preshared_key"', '"password"', '"token"', '"secret"', '"authorization"', '"cookie"'):
    if forbidden in allowlist:
        raise SystemExit(f"Sensitive event metadata key must not be allow-listed: {forbidden}")

for token in (
    'git", "rev-parse", "--short=12", "HEAD',
    'buildConfigField("String", "KSZ_BUILD_HASH"',
    'buildConfigField("String", "KSZ_BUILD_TIME"',
    'defaultConfig\\s*\\{',
):
    if token not in build_script:
        raise SystemExit(f"KSZ build metadata injection missing: {token}")

mirror = 'maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }'
if settings.count(mirror) != 2:
    raise SystemExit("CI must configure the Maven Central mirror in plugin and dependency repositories")
if settings.count("mavenCentral()") != 2:
    raise SystemExit("Maven Central must remain configured as the fallback repository")

print("KSZ event-log secret redaction, per-session build header, and bounded atomic storage: OK")
