#!/usr/bin/env python3
"""Source-contract checks for MTProto route admission and direct-TCP opt-in."""
from pathlib import Path

proxy = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt"
).read_text(encoding="utf-8")
required_proxy = [
    "private val allowDirectTcpFallback: Boolean = false",
    "if (allowDirectTcpFallback)",
    'record("mtproto_direct_tcp_fallback_skipped"',
    '"reason" to "explicit_opt_in_required"',
    "openCandidateSession(",
    "allowIpv6DirectRoute: Boolean = false",
    "allowIpv6 = allowIpv6DirectRoute && routeLabel.startsWith(\"direct\")",
    "allowIpv6DirectRoute && routeLabel.startsWith(\"direct\") && com.kotestrategyz.core.MtProtoIpv6AddressPolicy.isGlobalUnicast(it)",
]
missing = [token for token in required_proxy if token not in proxy]
if missing:
    raise SystemExit("MTProto direct-TCP admission guard missing: " + ", ".join(missing))

service = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt"
).read_text(encoding="utf-8")
required_service = [
    'allowDirectTcpFallback = directTcpAllowed',
    'ksz_mtproto_direct_tcp_fallback_opt_in',
    "MtProtoFallbackPolicy.canAttempt",
    "ROUTE_POLICY_RECONFIGURE_FAILED",
    "Never keep a listener alive with stale transport permissions",
    "prepareSocket = binding.prepareSocket",
    "verifyConnected = binding.verifyConnected",
    'routeName = "awg"',
    "buildSelectedRouteBinding(prefs)",
]
missing = [token for token in required_service if token not in service]
if missing:
    raise SystemExit("AWG explicit native-TCP route configuration missing: " + ", ".join(missing))
if 'routeName = if (mode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_WSS) "direct_wss" else "direct"' not in service:
    raise SystemExit("Physical MTProto routes must distinguish DIRECT_WSS from legacy direct mode")

policy = Path(
    "core/src/main/kotlin/com/kotestrategyz/core/MtProtoFallbackPolicy.kt"
).read_text(encoding="utf-8")
if "allowDirectTcp" not in policy or "MtProtoFallbackRoute.DIRECT_TCP" not in policy:
    raise SystemExit("Core fallback policy no longer describes explicit direct-TCP opt-in")

activity = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt"
).read_text(encoding="utf-8")
required_activity = [
    "ksz_mtproto_direct_tcp_fallback_opt_in",
    "showMtProtoDirectTcpFallbackDialog()",
    "Прямой TCP fallback: ",
    "По умолчанию выключено.",
]
route_mode_handler = activity.split("private fun showMtProtoRouteModeDialog()", 1)[1].split(
    "private fun showRotateMtProtoSecretDialog()", 1
)[0]
if "AmneziaMtProtoRelayService.reconfigure(applicationContext)" not in route_mode_handler:
    raise SystemExit("Changing MTProto route mode must explicitly reconfigure the active relay")
if "AmneziaMtProtoRelayService.start(applicationContext)" in route_mode_handler:
    raise SystemExit("Route-mode changes must not use START, which is ignored by an already-running service")
missing = [token for token in required_activity if token not in activity]
if missing:
    raise SystemExit("MTProto explicit TCP opt-in UI missing: " + ", ".join(missing))

connector = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoTlsWebSocketConnector.kt"
).read_text(encoding="utf-8")
required_connector = [
    "private val allowIpv6: Boolean = false",
    "it is Inet4Address || (allowIpv6 && com.kotestrategyz.core.MtProtoIpv6AddressPolicy.isGlobalUnicast(it))",
    '"ipv6_count" to addresses.count { it is Inet6Address }.toString()',
    '"address_family" to addressFamily',
]
if 'throw IOException("MTPROTO_WS_NO_ALLOWED_ADDRESS")' not in connector:
    raise SystemExit("Filtered-out address candidates must not be reported as DNS failure")

missing = [token for token in required_connector if token not in connector]
if missing:
    raise SystemExit("MTProto dual-stack DIRECT connector contract missing: " + ", ".join(missing))

if "val ipv6Supported = selected.supportsIpv6()" not in service or "allowIpv6DirectRoute = ipv6Supported" not in service:
    raise SystemExit("Physical DIRECT route must derive and pass IPv6 eligibility from the selected validated Network")
if "allowIpv6DirectRoute = false" not in service:
    raise SystemExit("AWG route must not inherit physical-network IPv6 eligibility")
if "allowIpv6DirectRoute = binding.allowIpv6DirectRoute" not in service:
    raise SystemExit("Relay construction must consume the immutable selected-route IPv6 policy")

if 'message.contains("MTPROTO_WS_NO_ALLOWED_ADDRESS")' not in proxy or 'return "candidate_policy"' not in proxy:
    raise SystemExit("Filtered candidate exhaustion must remain distinct from DNS failure")

print("KSZ MTProto direct-TCP opt-in and DIRECT-only IPv6 route contracts: OK")

fallback_gate = service[service.index("private fun directTcpFallbackEnabled("):service.index("private fun readRouteMode(")]
if "prefs.getBoolean(\"ksz_mtproto_direct_tcp_fallback_opt_in\", false)" not in fallback_gate:
    raise SystemExit("DIRECT_ONLY native TCP fallback must remain explicit opt-in")
if "mode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_ONLY ||" in fallback_gate:
    raise SystemExit("DIRECT_ONLY must not bypass the explicit native-TCP fallback opt-in")
