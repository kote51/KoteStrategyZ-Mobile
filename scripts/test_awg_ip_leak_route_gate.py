#!/usr/bin/env python3
"""Source guard for fail-closed routing of IP families available on the physical underlay."""
from pathlib import Path

source = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt"
).read_text(encoding="utf-8")

checks = {
    "underlay-aware route policy runs before TUN activation":
        "validateFullIpRoutes(context, config)" in source
        and source.index("validateFullIpRoutes(context, config)") < source.index("activeBackend.setState(tunnel, Tunnel.State.UP, config)"),
    "physical non-VPN default routes determine required families":
        "requiredUnderlayIpFamilies(context)" in source
        and "NetworkCapabilities.TRANSPORT_VPN" in source
        and "it.isDefaultRoute" in source,
    "IPv4 full-route coverage is enforced when underlay has IPv4":
        "hasFullFamilyRoute(networks, 4)" in source
        and "AWG_IPv4_DEFAULT_ROUTE_REQUIRED" in source,
    "IPv6 full-route coverage is enforced when underlay has IPv6":
        "hasFullFamilyRoute(networks, 16)" in source
        and "AWG_IPv6_DEFAULT_ROUTE_REQUIRED" in source,
    "unknown underlay state fails closed for both families":
        "?: return true to true" in source,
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
print("AWG underlay-aware IPv4/IPv6 route gate source checks passed; OS lockdown and packet capture remain required.")
