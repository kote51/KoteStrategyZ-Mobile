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
    'routeName = "direct"',
    "buildSelectedRouteBinding(prefs)",
]
missing = [token for token in required_service if token not in service]
if missing:
    raise SystemExit("AWG explicit native-TCP route configuration missing: " + ", ".join(missing))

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
missing = [token for token in required_activity if token not in activity]
if missing:
    raise SystemExit("MTProto explicit TCP opt-in UI missing: " + ", ".join(missing))

print("KSZ MTProto direct TCP fallback requires explicit opt-in on both AWG and physical routes: OK")
