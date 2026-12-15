#!/usr/bin/env python3
"""Patch the pinned AmneziaWG Android builder for IPv6 and system-DNS fail-closed routing."""
from pathlib import Path
import sys

target = Path(sys.argv[1])
source = target.read_text(encoding="utf-8")

ipv6_marker = "KSZ_IPV6_FAIL_CLOSED_ROUTE"
ipv6_old = """            boolean sawDefaultRoute = false;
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
ipv6_new = """            boolean sawDefaultRoute = false;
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
            // Capture IPv6 in the existing AWG TUN when no peer IPv6 default exists.
            // AllowedIPs remains authoritative: unmatched destinations are dropped.
            if (!sawIpv6DefaultRoute) {
                builder.addRoute("::", 0);
                Log.i(TAG, "KSZ IPv6 fail-closed: unmatched IPv6 packets are dropped");
            }

            // Preserve split IPv4 routing; never allow an unrouted IPv6 family to escape.
            if (!(sawDefaultRoute && config.getPeers().size() == 1)) {
                builder.allowFamily(OsConstants.AF_INET);
            }
"""
if ipv6_marker not in source:
    if source.count(ipv6_old) != 1:
        raise SystemExit("Pinned GoBackend IPv6 route block changed; refusing unsafe patch")
    source = source.replace(ipv6_old, ipv6_new, 1)
elif 'builder.addRoute("::", 0);' not in source:
    raise SystemExit("KSZ IPv6 marker exists but route enforcement is missing")

dns_marker = "KSZ_SYSTEM_DNS_FAIL_CLOSED_ROUTES"
dns_old = """            for (final InetAddress addr : config.getInterface().getDnsServers())
                builder.addDnsServer(addr.getHostAddress());
"""
dns_new = """            // KSZ_SYSTEM_DNS_FAIL_CLOSED_ROUTES
            // Route Android's configured system resolvers into the AWG-owned TUN.
            // If a resolver is outside peer AllowedIPs, WireGuard drops it rather
            // than letting Android send it over the physical underlay.
            for (final InetAddress addr : config.getInterface().getDnsServers()) {
                builder.addDnsServer(addr.getHostAddress());
                builder.addRoute(addr, addr.getAddress().length * 8);
            }
"""
if dns_marker not in source:
    if source.count(dns_old) != 1:
        raise SystemExit("Pinned GoBackend DNS server block changed; refusing unsafe patch")
    source = source.replace(dns_old, dns_new, 1)
elif "builder.addRoute(addr, addr.getAddress().length * 8);" not in source:
    raise SystemExit("KSZ system-DNS marker exists but resolver routes are missing")

target.write_text(source, encoding="utf-8")
print("Patched pinned AmneziaWG GoBackend with IPv6 and system-DNS fail-closed routes.")
