#!/usr/bin/env python3
"""Source guard for fail-closed IPv4/IPv6 default-route enforcement."""
from pathlib import Path

source = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt"
).read_text(encoding="utf-8")

checks = {
    "full IP route policy runs before TUN activation":
        "validateFullIpRoutes(config)" in source
        and source.index("validateFullIpRoutes(config)") < source.index("activeBackend.setState(tunnel, Tunnel.State.UP, config)"),
    "IPv4 full-route coverage is required":
        'hasFullFamilyRoute(networks, 4)' in source
        and "AWG_IPv4_DEFAULT_ROUTE_REQUIRED" in source,
    "IPv6 full-route coverage is required":
        'hasFullFamilyRoute(networks, 16)' in source
        and "AWG_IPv6_DEFAULT_ROUTE_REQUIRED" in source,
    "full default and paired /1 routes are recognized":
        "it.getMask() == 0" in source and "it.getMask() == 1" in source
        and "hasLower && hasUpper" in source,
    "route rejection is recorded separately":
        "awg_ip_route_rejected" in source,
    "Always-on lockdown limitation is documented":
        "Always-on VPN + lockdown" in source,
}
missing = [label for label, ok in checks.items() if not ok]
if missing:
    raise SystemExit("AWG IP leak route gate regression: " + ", ".join(missing))
print("AWG IPv4/IPv6 fail-closed route gate source checks passed; OS lockdown and packet capture remain required.")
