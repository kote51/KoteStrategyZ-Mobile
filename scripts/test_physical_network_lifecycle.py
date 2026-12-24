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
    "private fun resolvePhysicalNetworkLocked(connectivity: ConnectivityManager): Network?",
    "selectedPhysicalNetwork?.let { bound ->",
    "physicalNetworks[bound.hashCode()] == bound",
    "connectivity.activeNetwork",
    "// Android's VPN-underlay accessor is hidden from the public SDK.",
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



if "direct_underlay_binder_publish_failed" not in controller:
    raise SystemExit("Android binder publication exceptions must be diagnosed and fail closed")
if "tryPublishNativePhysicalNetworkSelection(-1, failedGeneration)" not in controller:
    raise SystemExit("Binder publication failure must revoke the native selection at a newer generation")
if "} catch (error: Throwable) {\n                rethrowIfVmFatal(error)" not in controller:
    raise SystemExit("Physical-network registration must contain non-fatal failures and rethrow VM-fatal errors")

event_log = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
for key in ('"component"', '"error_type"', '"code"', '"settings_count"'):
    if key not in event_log:
        raise SystemExit(f"Physical-network diagnostic field is not allowlisted: {key}")
refresh_body = controller.split("private fun refreshPhysicalNetwork", 1)[1].split("private fun publishPhysicalNetworkLocked", 1)[0]
if "runCatching { connectivity.getNetworkCapabilities(network) }" in refresh_body or "runCatching { connectivity.getLinkProperties(network) }" in refresh_body:
    raise SystemExit("VM-fatal platform errors must not be swallowed inside the system callback")


relay_service = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
for callback in (
    'safelyHandleUnderlayNetworkCallback("available", network)',
    'safelyHandleUnderlayNetworkCallback("lost", network)',
    'safelyHandleUnderlayNetworkCallback("capabilities_changed", network)',
):
    if callback not in relay_service:
        raise SystemExit(f"MTProto system callback is not exception-contained: {callback}")
for token in (
    "private inline fun safelyHandleUnderlayNetworkCallback(",
    "if (failure is VirtualMachineError || failure is ThreadDeath) throw failure",
    '"mtproto_network_callback_failed"',
    "private val underlayEventMutex = Mutex()",
    "scope.launch(Dispatchers.IO)",
    "underlayEventMutex.withLock",
    "private fun processUnderlayNetworkChanged(",
):
    if token not in relay_service:
        raise SystemExit(f"MTProto underlay callback lifecycle guard is incomplete: {token}")
dispatch_start = relay_service.index("private fun onUnderlayNetworkChanged(")
dispatch_end = relay_service.index("private fun processUnderlayNetworkChanged(", dispatch_start)
dispatch_body = relay_service[dispatch_start:dispatch_end]
if "MtProtoLastGoodRouteStore.clearAll" in dispatch_body or "invalidateUpstreamSessions()" in dispatch_body:
    raise SystemExit("Blocking relay/session invalidation must not run on the Android system callback thread")

print("AWG physical-network lifecycle publication contract passed.")

if "private fun rethrowIfVmFatal(failure: Throwable)" not in controller:
    raise SystemExit("VM-fatal errors must not be swallowed by physical-network guards")
if "private fun tryPublishNativePhysicalNetworkSelection(networkId: Int, generation: Long): Throwable?" not in controller:
    raise SystemExit("Native selection publication must use one exception-contained boundary")
if controller.count("backend?.publishPhysicalNetworkSelection(") != 1:
    raise SystemExit("All native physical-network publication must use the guarded helper")
if "rethrowIfVmFatal(failure)" not in controller:
    raise SystemExit("Non-fatal backend errors may be contained, but VM-fatal errors must propagate")
if "tryPublishNativePhysicalNetworkSelection(-1, failedGeneration)" not in controller:
    raise SystemExit("Failed native publication must attempt a newer-generation native revoke")
if "tryPublishNativePhysicalNetworkSelection(-1, generation)" not in controller:
    raise SystemExit("Callback and stop cleanup must publish a native clear generation")
if "private fun stopPhysicalNetworkPublication()" not in controller or "connectivity.unregisterNetworkCallback(callback)" not in controller:
    raise SystemExit("Stop lifecycle must unregister the Android callback")
stop_body = controller.split("private fun stopPhysicalNetworkPublication()", 1)[1].split("private fun connectFailureMessage", 1)[0]
if "tryPublishNativePhysicalNetworkSelection(-1, generation)" not in stop_body:
    raise SystemExit("Stop lifecycle must use guarded native clear publication")
if "catch (failure: Throwable)" not in stop_body or "rethrowIfVmFatal(failure)" not in stop_body:
    raise SystemExit("Stop lifecycle must contain non-fatal unregister/cleanup failures")
