#!/usr/bin/env python3
"""Static integration check for the pinned AmneziaWG IPv6 fail-closed patch."""
from pathlib import Path
import sys

source = Path(sys.argv[1]).read_text(encoding="utf-8")
required = [
    "KSZ_IPV6_FAIL_CLOSED_ROUTE",
    "boolean sawIpv6DefaultRoute = false;",
    "if (!sawIpv6DefaultRoute)",
    'builder.addRoute("::", 0);',
    "WireGuard's AllowedIPs lookup",
]
missing = [item for item in required if item not in source]
if missing:
    raise SystemExit("AWG IPv6 fail-closed integration check failed: " + ", ".join(missing))

start = source.index("KSZ_IPV6_FAIL_CLOSED_ROUTE")
end = source.index("builder.setMtu", start)
block = source[start:end]
if "builder.allowFamily(OsConstants.AF_INET6)" in block:
    raise SystemExit("AWG IPv6 fail-closed integration check failed: IPv6 bypass is still enabled")
if block.index('builder.addRoute("::", 0);') > block.index("// \"Kill-switch\" semantics"):
    raise SystemExit("AWG IPv6 fail-closed route is installed after family policy")
print("AWG IPv6 fail-closed integration check passed.")
