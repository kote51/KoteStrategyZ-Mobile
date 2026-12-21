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
    'service.safePublishUnderlaySnapshot("TUN_UP")',
    'service.safePublishUnderlaySnapshot("TUN_DOWN")',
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
if backend.count("connectivityManager.unregisterNetworkCallback(underlayCallback)") != 2 or backend.count("connectivityManager.unregisterNetworkCallback(physicalUnderlayCallback)") != 2:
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


# The Android NetworkCallback boundary must also contain failures in the AWG-owned
# GoBackend observer, including the JNI underlay notification added by the next patch.
for token in (
    "private void safePublishUnderlaySnapshot(final String event)",
    'safePublishUnderlaySnapshot("AVAILABLE")',
    'safePublishUnderlaySnapshot("LOST")',
    'safePublishUnderlaySnapshot("CAPABILITIES_CHANGED")',
    'safePublishUnderlaySnapshot("LINK_PROPERTIES_CHANGED")',
    'safePublishUnderlaySnapshot("PHYSICAL_AVAILABLE")',
    'safePublishUnderlaySnapshot("PHYSICAL_LOST")',
    'safePublishUnderlaySnapshot("PHYSICAL_CAPABILITIES_CHANGED")',
    'safePublishUnderlaySnapshot("PHYSICAL_LINK_PROPERTIES_CHANGED")',
    "catch (final VirtualMachineError | ThreadDeath fatal)",
    "catch (final Throwable failure)",
):
    if token not in backend:
        raise SystemExit(f"AWG system callback is not protected against backend/JNI failures: {token}")
if any(f'publishUnderlaySnapshot("{event}")' in backend for event in (
    "AVAILABLE", "LOST", "CAPABILITIES_CHANGED", "LINK_PROPERTIES_CHANGED",
    "PHYSICAL_AVAILABLE", "PHYSICAL_LOST", "PHYSICAL_CAPABILITIES_CHANGED",
    "PHYSICAL_LINK_PROPERTIES_CHANGED",
)):
    raise SystemExit("Raw snapshot publication must not be called directly from system callbacks")

print("AWG VpnService lifecycle-owned physical underlay observer contract passed.")
