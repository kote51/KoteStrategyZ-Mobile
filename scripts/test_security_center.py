#!/usr/bin/env python3
"""Source-level guard for the honest, observable KSZ Security Center."""
from pathlib import Path

source = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
required = {
    "Security Center navigation": 'text = "Security Center"',
    "VPN authorization check": "VpnService.prepare(this)",
    "AWG state check": "AmneziaWgController.isTunnelUp()",
    "device lock posture": "keyguard?.isDeviceSecure == true",
    "debuggable build check": "ApplicationInfo.FLAG_DEBUGGABLE",
    "bounded event log posture": "logBytes <= 128L * 1024L",
    "DNS protection not overstated": "DNS leak protection: NOT VERIFIED",
    "app split policy is reflected": "AWG app split routing:",
    "domain/service routing remains unverified": "AWG domain/service split routing: NOT VERIFIED" in source,
}
missing = [label for label, marker in required.items() if marker not in source]
if "AwgAppSplitRouting.load(this)" not in source:
    missing.append("app split policy is read from saved preferences")
if missing:
    raise SystemExit("Security Center regression: " + ", ".join(missing))
print("Security Center posture checks passed")
