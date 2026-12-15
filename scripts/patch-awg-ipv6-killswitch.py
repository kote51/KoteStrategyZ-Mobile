#!/usr/bin/env python3
"""Patch the pinned AmneziaWG Android builder to fail closed for unrouted IPv6."""
from pathlib import Path
import sys

target = Path(sys.argv[1])
source = target.read_text(encoding="utf-8")
marker = "KSZ_IPV6_FAIL_CLOSED_ROUTE"
if marker in source:
    if 'builder.addRoute("::", 0);' not in source:
        raise SystemExit("KSZ IPv6 route marker exists but route enforcement is missing")
    print("AmneziaWG IPv6 fail-closed route already present.")
    raise SystemExit(0)

old = """            boolean sawDefaultRoute = false;
            for (final Peer peer : config.getPeers()) {
                for (final InetNetwork addr : peer.getAllowedIps()) {
                    if (addr.getMask() == 0)
                        sawDefaultRoute = true;
                    builder.addRoute(addr.getAddress(), addr.getMask());
                }
            }

            // "Kill-switch" semantics
            if (!(sawDefaultRoute && config.getPeers().size() == 1)) {
                builder.allowFamily(OsConstants.AF_INET);
                builder.allowFamily(OsConstants.AF_INET6);
            }
"""
new = """            boolean sawDefaultRoute = false;
            boolean sawIpv6DefaultRoute = false;
            for (final Peer peer : config.getPeers()) {
                for (final InetNetwork addr : peer.getAllowedIps()) {
                    if (addr.getMask() == 0) {
                        sawDefaultRoute = true;
                        if (addr.getAddress().getAddress().length == 16)
                            sawIpv6DefaultRoute = true;
                    }
                    builder.addRoute(addr.getAddress(), addr.getMask());
                }
            }

            // KSZ_IPV6_FAIL_CLOSED_ROUTE
            // Android implicitly permits an address family when an interface address,
            // DNS server, or route of that family is configured. Split profiles can
            // therefore leak IPv6 when the upstream backend calls allowFamily(AF_INET6).
            // Capture all IPv6 in the existing AWG TUN unless the peer explicitly has
            // an IPv6 default AllowedIP. WireGuard's AllowedIPs lookup then forwards
            // only destinations authorized by the peer; unmatched IPv6 is dropped.
            if (!sawIpv6DefaultRoute) {
                builder.addRoute("::", 0);
                Log.i(TAG, "KSZ IPv6 fail-closed: profile has no IPv6 default AllowedIP; unmatched IPv6 packets are dropped");
            }

            // "Kill-switch" semantics. Never allow an un-routed IPv6 family to fall
            // through to the physical underlay; the explicit ::/0 route above captures it.
            if (!(sawDefaultRoute && config.getPeers().size() == 1)) {
                builder.allowFamily(OsConstants.AF_INET);
            }
"""
if source.count(old) != 1:
    raise SystemExit("Pinned GoBackend route block changed; refusing unsafe IPv6 patch")
target.write_text(source.replace(old, new, 1), encoding="utf-8")
print("Patched pinned AmneziaWG GoBackend with an IPv6 fail-closed route.")
