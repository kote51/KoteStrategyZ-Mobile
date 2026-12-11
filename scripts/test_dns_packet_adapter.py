#!/usr/bin/env python3
from pathlib import Path

root = Path(__file__).resolve().parents[1]
patch = (root / "scripts/patch-awg-tun-inspector.py").read_text(encoding="utf-8")
adapter = (root / "scripts/awg/ksz_dns_adapter.go").read_text(encoding="utf-8")
parser = (root / "scripts/awg/ksz_packet_inspector.go").read_text(encoding="utf-8")
controller = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")
roadmap = (root / "docs/DNS_PACKET_ADAPTER_IMPLEMENTATION.md").read_text(encoding="utf-8")

for token in [
    "device.dnsAdapter.Enqueue(info, elem.packet)",
    "device.allowedips.Lookup(dnsDestination) != nil",
    "device.dnsAdapter.Close()",
    "device.tunWriteMu.Lock()",
    "ksz_dns_adapter_test.go",
]:
    if token not in patch:
        raise SystemExit(f"AWG DNS adapter patch is missing integration guard: {token}")

for token in [
    "net.DialUDP",
    "kszDNSExchangeTimeout",
    "kszDNSQueueSize       = 64",
    "kszDNSWorkerCount     = 2",
    "a.device.tun.device.Write([][]byte{packet}, 0)",
    "kszUDPChecksum",
    "kszInternetChecksum",
    "kszDNSUpstreamKey",
]:
    if token not in adapter:
        raise SystemExit(f"DNS UDP adapter implementation is missing: {token}")

if "protect(" in adapter or "VpnService.protect" in adapter:
    raise SystemExit("DNS upstream sockets must remain unprotected so Android routes them through AWG")

for token in ["destinationIP()", "payloadOffset", "payloadLength", "fragment&0x3fff"]:
    if token not in parser:
        raise SystemExit(f"DNS packet parser is missing: {token}")

for token in [
    "checkDnsAdapterApplicationRouting(context, configText)",
    "DNS_ADAPTER_APP_EXCLUDED_FROM_AWG",
    "DNS_ADAPTER_APP_NOT_INCLUDED_IN_AWG",
]:
    if token not in controller:
        raise SystemExit(f"DNS adapter app-routing fail-closed guard is missing: {token}")

for token in [
    "TCP DNS is not intercepted",
    "physical-underlay",
    "UDP DNS forwarding",
    "existing TUN",
]:
    if token not in roadmap:
        raise SystemExit(f"DNS adapter implementation evidence is missing: {token}")

print("KSZ DNS UDP adapter integration and fail-closed source guards: OK")
