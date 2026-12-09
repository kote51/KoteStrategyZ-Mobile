#!/usr/bin/env python3
"""Regression checks for exact AmneziaWG binding, relay status and network recovery."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
server = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt").read_text(encoding="utf-8")
activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")

required_service = [
    "VpnTransportInfo",
    '(caps.transportInfo as? VpnTransportInfo)?.sessionId == "kszawg"',
    "vpnNetworks.singleOrNull",
    "ambiguous_vpn_networks",
    "awg_session_id_mismatch",
    "registerNetworkCallback(request, callback)",
    "onUnderlayNetworkChanged(",
    '"UNDERLAY_NETWORK_CHANGED"',
    '"RECOVERING"',
    '"RECOVERY_FAILED"',
    '"ksz_mtproto_proxy_state"',
    '"ksz_mtproto_proxy_error"',
    '"ksz_mtproto_proxy_clients"',
]
missing = [item for item in required_service if item not in service]
if missing:
    raise SystemExit("Missing AmneziaWG/MTProto safeguards: " + "; ".join(missing))

if "firstOrNull" in service[service.index("private fun prepareAwgSocket"):service.index("private fun recordRouteFailure")]:
    raise SystemExit("MTProto must not bind to the first arbitrary VPN network")

if "fun activeClientCount(): Int = clients.size" not in server:
    raise SystemExit("MTProto relay does not expose live accepted-client count")

for item in ['"Клиенты Telegram: ${mtClients}"', '"Причина: ${mtError}"', '"RECOVERING"']:
    if item not in activity:
        raise SystemExit(f"AmneziaWG screen is missing MTProto status field: {item}")

print("AmneziaWG exact-network binding, MTProto status and network recovery wiring: OK")
