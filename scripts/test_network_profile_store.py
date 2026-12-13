#!/usr/bin/env python3
"""Source-contract checks for versioned, privacy-preserving network profile persistence."""
from pathlib import Path

source = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkProfileStore.kt"
).read_text(encoding="utf-8")

required = [
    "enum class NetworkProfileSlot { HOME_WIFI, MOBILE, PUBLIC_WIFI, CUSTOM }",
    'private const val KEY = "ksz_network_profiles_v1"',
    "private const val SCHEMA_VERSION = 1",
    'root.getInt("version") == SCHEMA_VERSION',
    '"strategy_profile_id"',
    '"ip_family_mode"',
    '"network_kind"',
    '"network_identity_hash"',
    '"auto_switch_enabled"',
    '"pinned_slot"',
    "fun load(): NetworkProfileSettings?",
    "fun save(settings: NetworkProfileSettings): Boolean",
    "fun clear(): Boolean",
    "}.getOrNull()",
    "}.getOrDefault(false)",
    "NetworkProfileSlot.HOME_WIFI",
    "NetworkProfileSlot.PUBLIC_WIFI",
    "NetworkKind.CELLULAR",
    "NetworkKind.WIFI",
    'Regex("(?i)[0-9a-f]{64}")',
]
missing = [token for token in required if token not in source]
if missing:
    raise SystemExit("Network profile persistence contract missing: " + ", ".join(missing))

for forbidden in ['.put("ssid"', '.put("bssid"', '.put("network_name"']:
    if forbidden in source.lower():
        raise SystemExit(f"Raw network identifier persistence is forbidden: {forbidden}")

print("KSZ versioned network-profile persistence/privacy contract: OK")
