#!/usr/bin/env python3
"""Static contract for the lifecycle-owned AmneziaWG physical-underlay observer."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_awg_underlay_monitor.py <patched GoBackend.java>")

backend = Path(sys.argv[1]).read_text(encoding="utf-8")
controller = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")
event_log = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")

required_backend = [
    "interface UnderlayChangeListener",
    "volatile UnderlayChangeListener underlayChangeListener",
    "volatile Tunnel currentTunnel",
    "volatile GoBackend owner",
    "setUnderlayChangeListener",
    "registerUnderlayCallback();",
    "connectivityManager.registerDefaultNetworkCallback(",
    "connectivityManager.registerNetworkCallback(",
    "NetworkCapabilities.NET_CAPABILITY_NOT_VPN",
    "@Override public void onAvailable",
    "@Override public void onLost",
    "@Override public void onCapabilitiesChanged",
    "@Override public void onLinkPropertiesChanged",
    'service.publishUnderlaySnapshot("TUN_UP")',
    'service.publishUnderlaySnapshot("TUN_DOWN")',
    "unregisterUnderlayCallback();",
    "caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)",
    "caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)",
    "backend.dispatchUnderlayChanged(event, backend.currentTunnel != null",
]
for token in required_backend:
    if token not in backend:
        raise SystemExit(f"AWG VpnService underlay observer missing: {token}")

if backend.count("connectivityManager.registerDefaultNetworkCallback(") != 1 or backend.count("connectivityManager.registerNetworkCallback(") != 1:
    raise SystemExit("AWG underlay callback must be registered exactly once per VpnService instance")
if backend.count("connectivityManager.unregisterNetworkCallback(underlayCallback)") != 1 or backend.count("connectivityManager.unregisterNetworkCallback(physicalUnderlayCallback)") != 1:
    raise SystemExit("AWG underlay callback must be unregistered on VpnService teardown")

for token in [
    "activeBackend.setUnderlayChangeListener {",
    '"awg_underlay_observed"',
    '"tunnel_up" to tunnelUp.toString()',
    '"validated" to validatedCount.toString()',
]:
    if token not in controller:
        raise SystemExit(f"AWG underlay observer is not connected to the controller: {token}")

for token in ['"tunnel_up"', '"ipv6_count"']:
    if token not in event_log:
        raise SystemExit(f"AWG underlay event metadata is not allowlisted: {token}")

# Observation is deliberately not represented as a DNS route proof or a leak-free guarantee.
if "VERIFIED_AWG" in backend or "route verified" in backend.lower():
    raise SystemExit("Physical network observation must not be mislabeled as verified AWG DNS routing")

print("AWG VpnService lifecycle-owned physical underlay observer contract passed.")
