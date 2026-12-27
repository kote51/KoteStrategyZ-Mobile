#!/usr/bin/env python3
"""Static regression contract for KSZ's single Android VPN/TUN ownership."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CONTROLLER = ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt"
source = CONTROLLER.read_text(encoding="utf-8")


def require(condition: bool, message: str) -> None:
    if not condition:
        raise SystemExit("single VPN/TUN ownership contract: " + message)


connect = source.split("fun connect(", 1)[1].split("fun replaceConfigForTransaction(", 1)[0]
stop = source.split("private fun stopByeDpiAndAwait(", 1)[1].split("fun disconnect(", 1)[0]
replace = source.split("fun replaceConfigForTransaction(", 1)[1].split("fun refreshDependentRoutesAfterVerifiedConfig(", 1)[0]
disconnect = source.split("fun disconnect(", 1)[1]

require("ServiceManager.stop(context)" in stop, "AWG connect must request ByeDPI stop")
require("while (appStatus.first == AppStatus.Running" in stop, "AWG connect must await ByeDPI teardown")
require("BYEDPI_STOP_TIMEOUT_MS" in stop and '"BYEDPI_STOP_TIMEOUT"' in stop,
        "ByeDPI teardown must be bounded and fail closed")
require(connect.index("stopByeDpiAndAwait(") < connect.index("Tunnel.State.UP, config"),
        "ByeDPI teardown must complete before AWG TUN establishment")
require("activeBackend.getState(tunnel) != Tunnel.State.UP" in connect,
        "connect must reject an already-running AWG backend")
require("fun isRunning(): Boolean = state == Tunnel.State.UP" in source,
        "UI-facing running-state checks must not block behind the native backend transaction lock")
require("fun isRunning(): Boolean = synchronized(lock)" not in source,
        "isRunning must remain lock-free while connect holds the backend lock")
require("activeBackend.setState(tunnel, Tunnel.State.DOWN, null)" in connect,
        "failed AWG startup must attempt to release a partially established TUN")
require("activeBackend.setUnderlayChangeListener(null)" in connect,
        "failed AWG startup must detach its underlay listener")
require("val activeBackend = backend ?: error" in replace,
        "profile replacement must reuse the existing backend")
require("GoBackend(" not in replace and "VpnService.Builder" not in replace,
        "profile replacement must not create another backend or TUN")
require("activeBackend.setState(tunnel, Tunnel.State.DOWN, null)" in replace,
        "profile replacement must stop the existing tunnel before reconfiguration")
require("peerCheckTask?.cancel(false)" in disconnect,
        "disconnect must cancel pending peer-check work")
require("activeBackend.setUnderlayChangeListener(null)" in disconnect,
        "disconnect must detach the underlay listener")
require("private var selectedPhysicalNetwork: Network? = null" in source,
        "AWG physical underlay must retain a sticky selected Network")
require("private fun resolvePhysicalNetworkLocked(connectivity: ConnectivityManager): Network?" in source,
        "AWG underlay selection must use an explicit deterministic resolver")
require("selectedPhysicalNetwork?.let { bound ->" in source and
        "physicalNetworks[bound.hashCode()] == bound" in source,
        "a still-valid physical underlay must survive unrelated network callbacks")
require("connectivity.activeNetwork" in source and
        "physicalNetworks.values.minByOrNull" in source and
        "NetworkCapabilities.TRANSPORT_WIFI" in source and
        "NetworkCapabilities.TRANSPORT_CELLULAR" in source and
        "// Android's VPN-underlay accessor is hidden from the public SDK." in source,
        "AWG selection must use public-SDK active-network preference and deterministic validated-transport fallback")
require("underlyingNetworks" not in source,
        "AWG selection must not compile against hidden LinkProperties.underlyingNetworks")
require("physicalNetworks.values.singleOrNull()" not in source,
        "multiple validated transports must not clear AWG physical underlay")
stop_underlay = source.split("private fun stopPhysicalNetworkPublication(", 1)[1].split("private fun connectFailureMessage(", 1)[0]
require("selectedPhysicalNetwork = null" in stop_underlay,
        "AWG teardown must clear sticky underlay state")
require("state = Tunnel.State.DOWN" in disconnect,
        "disconnect must publish DOWN after teardown")
require("private fun nativeConfigText(configText: String): String" in source,
        "native AWG parsing must normalize importer-supported BOM/comment syntax")
require('configText.removePrefix("\\uFEFF")' in source,
        "native AWG parsing must remove a UTF-8 BOM")
require(".filterNot { it.trimStart().startsWith(';') }" in source,
        "native AWG parsing must skip whole-line semicolon comments without truncating I* values")
require("Config.parse(BufferedReader(StringReader(nativeConfigText(configText))))" in connect and
        "Config.parse(BufferedReader(StringReader(nativeConfigText(configText))))" in replace,
        "connect and profile replacement must pass normalized text to the pinned upstream parser")
print("Single Android VPN/TUN ownership static contract passed.")
