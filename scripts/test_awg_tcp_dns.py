#!/usr/bin/env python3
"""Verify the bounded gVisor TCP DNS-over-DoH path is wired into AWG."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_awg_tcp_dns.py <prepared-engine-dir>")

root = Path(__file__).resolve().parents[1]
engine = Path(sys.argv[1])
patcher = (root / "scripts/patch-awg-tun-inspector.py").read_text(encoding="utf-8")
source = (root / "scripts/awg/ksz_tcp_dns_proxy.go").read_text(encoding="utf-8")
tests = (root / "scripts/awg/ksz_tcp_dns_proxy_test.go").read_text(encoding="utf-8")
send = (engine / "awg-tunnel/tools/libwg-go/amneziawg-go/device/send.go").read_text(encoding="utf-8")
device = (engine / "awg-tunnel/tools/libwg-go/amneziawg-go/device/device.go").read_text(encoding="utf-8")

required_source = [
    "kszTCPDNSMaxConnections = 64",
    "kszTCPDNSMaxAddresses   = 16",
    "kszTCPDNSQueueSize      = 128",
    "kszTCPDNSFragmentTracker",
    "rememberFirst",
    "observeContinuation",
    "packet[:meta.packetEnd]",
    "gonet.ListenTCP",
    "kszReadTCPDNSMessage",
    "kszWriteTCPDNSMessage",
    "kszDoHQuery(device, ctx, query)",
    "device.kszDoHBootstrapRouted()",
    "context.WithTimeout(p.ctx, kszDoHTimeout)",
    "device.kszTunWriteMu.Lock()",
]
missing = [item for item in required_source if item not in source]
if missing:
    raise SystemExit("TCP DNS safety contract missing: " + ", ".join(missing))

if "device.kszInterceptTCPDNS(elem.packet)" not in patcher or "device.kszInterceptTCPDNS(elem.packet)" not in send:
    raise SystemExit("TCP/53 interception is not wired into the AWG TUN reader")
if "newKSZTCPDNSProxy(device, mtu)" not in patcher or "device.kszTCPDNS.Close()" not in patcher:
    raise SystemExit("TCP DNS proxy startup/shutdown is not wired to AWG Device lifecycle")
if "ksz_tcp_dns_proxy.go" not in patcher or "ksz_tcp_dns_proxy_test.go" not in patcher:
    raise SystemExit("TCP DNS source/tests are not copied into the pinned AWG module")
if "kszTCPDNS" not in device or "*kszTCPDNSProxy" not in device:
    raise SystemExit("TCP DNS proxy is not attached to the AWG Device")

for test in (
    "TestKSZTCPDNSPacketParserIPv4AndIPv6",
    "TestKSZTCPDNSPacketParserRejectsOtherTrafficAndTracksFragments",
    "TestKSZTCPDNSFragmentTrackerIsBoundedAndExpires",
    "TestKSZTCPDNSOutOfOrderFragmentsStayOnOneAWGPath",
    "TestKSZTCPDNSAcceptsShortFirstFragmentsWithDNSDestinationPort",
    "TestKSZTCPDNSPacketParserBoundsTrailingPadding",
    "TestKSZTCPDNSProxyStartsDualStackListener",
    "TestKSZTCPDNSProxyAcceptsIPv4AndIPv6TCPConnections",
    "TestKSZTCPDNSProxyForwardsFramedDNSOverIPv4AndIPv6",
    "TestKSZTCPDNSProxyRejectsMismatchedDoHResponse",
    "TestKSZTCPDNSLengthPrefixedQueryRoundTrip",
    "TestKSZTCPDNSRejectsInvalidLengthsAndTruncatedFrames",
):
    if test not in tests:
        raise SystemExit(f"Missing TCP DNS regression test: {test}")

print("KSZ bounded TCP DNS-over-DoH integration contract: OK")
