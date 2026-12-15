#!/usr/bin/env python3
"""Static integration check for KSZ AWG IPv6 and system-DNS route guards."""
from pathlib import Path
import sys

source = Path(sys.argv[1]).read_text(encoding="utf-8")
required = [
    "KSZ_IPV6_FAIL_CLOSED_ROUTE",
    "boolean sawIpv6DefaultRoute = false;",
    "if (!sawIpv6DefaultRoute)",
    'builder.addRoute("::", 0);',
    "KSZ_SYSTEM_DNS_FAIL_CLOSED_ROUTES",
    "builder.addRoute(addr, addr.getAddress().length * 8);",
    "AllowedIPs remains authoritative",
]
missing = [item for item in required if item not in source]
if missing:
    raise SystemExit("AWG leak-guard integration check failed: " + ", ".join(missing))

start = source.index("KSZ_IPV6_FAIL_CLOSED_ROUTE")
end = source.index("builder.setMtu", start)
block = source[start:end]
if "builder.allowFamily(OsConstants.AF_INET6)" in block:
    raise SystemExit("AWG leak-guard integration check failed: IPv6 bypass is still enabled")
family_policy = block.find("if (!(sawDefaultRoute")
if family_policy < 0:
    raise SystemExit("AWG leak-guard integration check failed: IPv4 split-family policy was not found")
if block.index('builder.addRoute("::", 0);') > family_policy:
    raise SystemExit("AWG IPv6 fail-closed route is installed after family policy")

dns_start = source.index("KSZ_SYSTEM_DNS_FAIL_CLOSED_ROUTES")
dns_end = source.index("for (final String dnsSearchDomain", dns_start)
dns_block = source[dns_start:dns_end]
if "builder.addDnsServer(addr.getHostAddress());" not in dns_block:
    raise SystemExit("AWG leak-guard integration check failed: Android DNS configuration was removed")
if "builder.addRoute(addr, addr.getAddress().length * 8);" not in dns_block:
    raise SystemExit("AWG leak-guard integration check failed: system resolver host route is missing")
print("AWG IPv6 and system-DNS fail-closed integration checks passed.")
