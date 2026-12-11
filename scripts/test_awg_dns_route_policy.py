#!/usr/bin/env python3
"""Source-level guard for fail-closed DNS routing through AWG AllowedIPs.

This checks that the Android integration validates configured DNS destinations
before starting the tunnel. It is not a packet-capture or device-level proof.
"""
from pathlib import Path

source = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt"
).read_text(encoding="utf-8")

required = {
    "DNS route validation is invoked": "validateDnsRoutes(config)",
    "DNS servers must be explicit": 'check(dnsServers.isNotEmpty()) { "AWG_DNS_SERVER_REQUIRED" }',
    "every DNS server must match a peer route": "dnsServers.filterNot",
    "peer AllowedIPs are inspected": "it.getAllowedIps()",
    "IPv4 and IPv6 prefix lengths are checked": "prefixLength !in 0..(addressBytes.size * 8)",
    "unrouted DNS servers fail closed": "AWG_DNS_SERVER_NOT_ROUTED_THROUGH_TUNNEL",
    "rejection is recorded": '"awg_dns_route_rejected"',
    "successful validation is recorded": '"awg_dns_route_validated"',
}
missing = [label for label, marker in required.items() if marker not in source]
if missing:
    raise SystemExit("AWG DNS route policy regression: " + ", ".join(missing))

validation_at = source.index("validateDnsRoutes(config)")
activation_at = source.index("activeBackend.setState(tunnel, Tunnel.State.UP, config)")
if validation_at >= activation_at:
    raise SystemExit("AWG DNS route policy must run before tunnel activation")

print("AWG DNS route policy source checks passed (device packet-path proof still required)")
