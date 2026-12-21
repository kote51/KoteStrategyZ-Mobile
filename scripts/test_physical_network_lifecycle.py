#!/usr/bin/env python3
"""Static contract for AWG-lifecycle publication of a physical Android Network."""
from pathlib import Path

source = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")

required = (
    "private fun startPhysicalNetworkPublication(context: Context)",
    "registerNetworkCallback(",
    "NetworkCapabilities.NET_CAPABILITY_NOT_VPN",
    "NetworkCapabilities.NET_CAPABILITY_VALIDATED",
    "NetworkCapabilities.TRANSPORT_VPN",
    "NetworkCapabilities.TRANSPORT_WIFI",
    "NetworkCapabilities.TRANSPORT_CELLULAR",
    "NetworkCapabilities.TRANSPORT_ETHERNET",
    "physicalNetworks.values.singleOrNull()",
    "physicalNetworkGeneration.incrementAndGet()",
    "KszPhysicalNetworkSocketBinder.publishSelectedNetwork(",
    "backend?.publishPhysicalNetworkSelection(",
    "synchronized(physicalNetworkLock) { publishPhysicalNetworkLocked() }",
    "KszPhysicalNetworkSocketBinder.clearSelectedNetwork(",
    "stopPhysicalNetworkPublication()",
    "connectivity.unregisterNetworkCallback(callback)",
)
for token in required:
    if token not in source:
        raise SystemExit(f"Physical network lifecycle contract missing: {token}")

if "bindProcessToNetwork" in source:
    raise SystemExit("Physical-network publication must not change process-wide routing")
if source.count("startPhysicalNetworkPublication(context.applicationContext)") != 1:
    raise SystemExit("Expected exactly one AWG connect lifecycle publication start")
if source.count("stopPhysicalNetworkPublication()") < 3:
    raise SystemExit("Expected cleanup on connect failure and both disconnect paths")


controller = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")
for callback in (
    'safelyHandlePhysicalNetworkCallback("available", network)',
    'safelyHandlePhysicalNetworkCallback("capabilities_changed", network)',
    'safelyHandlePhysicalNetworkCallback("link_properties_changed", network)',
    'safelyHandlePhysicalNetworkCallback("lost", network)',
):
    if callback not in controller:
        raise SystemExit(f"Physical-network callback is not exception-contained: {callback}")

if "private inline fun safelyHandlePhysicalNetworkCallback(" not in controller:
    raise SystemExit("Missing exception boundary for system-managed network callbacks")
if "direct_underlay_callback_failed" not in controller:
    raise SystemExit("Callback failures must be recorded in diagnostics")
if "direct_underlay_native_publish_failed" not in controller:
    raise SystemExit("JNI publication failures must be recorded and fail closed")

print("AWG physical-network lifecycle publication contract passed.")
