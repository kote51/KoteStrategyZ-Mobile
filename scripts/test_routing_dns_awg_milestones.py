#!/usr/bin/env python3
"""Guard the boundary between existing ByeDPI routing and unfinished AWG DNS routing."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
native_patch = (root / "scripts/prepare-native-routing.py").read_text(encoding="utf-8")
native_route = (root / "scripts/native-routing/ksz-route.c").read_text(encoding="utf-8")
native_header = (root / "scripts/native-routing/ksz-route.h").read_text(encoding="utf-8")
engine_manager = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineManager.kt").read_text(encoding="utf-8")
awg_patch = (root / "scripts/patch-awg-tun-inspector.py").read_text(encoding="utf-8")
awg_inspector = (root / "scripts/awg/ksz_packet_inspector.go").read_text(encoding="utf-8")
dns_adapter = (root / "scripts/awg/ksz_dns_udp_adapter.go").read_text(encoding="utf-8")
dns_adapter_tests = (root / "scripts/awg/ksz_dns_udp_adapter_test.go").read_text(encoding="utf-8")
pipeline = (root / "core/src/main/kotlin/com/kotestrategyz/core/PacketClassificationPipeline.kt").read_text(encoding="utf-8")
leak_policy = (root / "core/src/main/kotlin/com/kotestrategyz/core/DnsLeakProtectionPolicy.kt").read_text(encoding="utf-8")
doh = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/DnsOverHttpsTransport.kt").read_text(encoding="utf-8")
milestone = (root / "docs/LIVE_ROUTING_DNS_AWG_PLAN.md").read_text(encoding="utf-8")

# The native per-service router is currently attached to the ByeDPI/hev tunnel.
for token in (
    "app/src/main/jni/hev-socks5-tunnel",
    "ksz_route_port_for_sockaddr",
    "ksz_route_dns_response_from",
    "ksz-youtube-port",
    "ksz-telegram-port",
    "ksz_route_set_worker_available",
):
    if token not in native_patch:
        raise SystemExit(f"Existing ByeDPI service-routing integration missing: {token}")
for token in ("ksz_route_port_for_sockaddr", "ksz_route_dns_response_from", "ksz_route_set_worker_available"):
    if token not in native_route or token not in native_header:
        raise SystemExit(f"Native routing API missing: {token}")

if "Socks5ServiceProbe.probe(" not in engine_manager or "engine_route_verified" not in engine_manager:
    raise SystemExit("Service worker must pass its service-specific probe before route publication")

# The AWG hook is explicitly observational. Keep this guard until an actual
# diversion/forward/reinject adapter replaces it with packet-level tests.
if "inspectKSZDNSPacket(elem.packet)" not in awg_patch:
    raise SystemExit("AWG TUN read-loop observer hook disappeared")
if "log.Verbosef" not in awg_patch or "intercept" in awg_patch.lower():
    raise SystemExit("AWG observer must remain clearly observational until a real adapter is added")
if "inspectKSZDNSPacket" not in awg_inspector:
    raise SystemExit("AWG packet inspector source missing")
if "not wired into the upstream" not in pipeline:
    raise SystemExit("Packet classification pipeline must not be misrepresented as live AWG routing")
if "not a packet interceptor" not in leak_policy:
    raise SystemExit("DNS leak policy must not be misrepresented as packet enforcement")
if "network.socketFactory.createSocket()" not in doh:
    raise SystemExit("Bound-network DoH transport primitive missing")
for phrase in (
    "not the AmneziaWG TUN router",
    "not intercepted",
    "not an enforcement point",
    "packet capture",
):
    if phrase not in milestone:
        raise SystemExit(f"Routing/DNS milestone boundary missing: {phrase}")

print("KSZ routing/DNS roadmap boundary and existing integration guards: OK")
