#!/usr/bin/env python3
"""Apply KSZ TUN inspection and ADR-0004 physical TCP test sources to pinned AWG."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: patch-awg-tun-inspector.py <amneziawg-go-module-dir>")

module = Path(sys.argv[1]).resolve()
device = module / "device"
send = device / "send.go"
if not send.is_file() or not (module / "go.mod").is_file():
    raise SystemExit(f"Not an AmneziaWG Go module: {module}")

source = send.read_text(encoding="utf-8")
needle = "\t\t\telem.padding = padding\n"
replacement = needle + (
    '\t\t\tif !kszIsInternalDNSForwardingExemptPacket(elem.packet) {\n'
    '\t\t\tif decision, ok := device.kszClassifier.classify(elem.packet, time.Now()); ok {\n'
    '\t\t\t\tappliedRoute, enforcement := kszApplyLiveDecision(decision)\n'
    '\t\t\t\tif appliedRoute == "BLOCK" {\n'
    '\t\t\t\t\tdevice.log.Verbosef("KSZ TUN packet dropped route=%s reason=%s country=%s service=%s", decision.route, decision.reason, decision.country, decision.service)\n'
    '\t\t\t\t\tcontinue // BLOCK is enforced before the packet enters the AWG peer path.\n'
    '\t\t\t\t}\n'
    '\t\t\t\tif decision.hostname != "" || decision.country != "" || len(decision.geoSiteTags) != 0 || decision.service != "" {\n'
    '\t\t\t\t\tdevice.log.Verbosef("KSZ TUN policy candidate_route=%s candidate_reason=%s applied_route=%s enforcement=%s country=%s service=%s", decision.route, decision.reason, appliedRoute, enforcement, decision.country, decision.service)\n'
    '\t\t\t\t}\n'
    '\t\t\t}\n'
    '\t\t\t}\n'
    '\t\t\tif info, ok := inspectKSZDNSPacket(elem.packet); ok {\n'
    '\t\t\t\tdevice.log.Verbosef("KSZ TUN DNS packet observed ip_version=%d protocol=%d direction=%s", info.ipVersion, info.protocol, info.direction)\n'
    '\t\t\t}\n'
)
if "inspectKSZDNSPacket(elem.packet)" not in source:
    if needle not in source:
        raise SystemExit("Pinned AWG TUN read-loop anchor changed; refusing unsafe patch")
    source = source.replace(needle, replacement, 1)
    send.write_text(source, encoding="utf-8")

consumer_go_mod = module.parent / "go.mod"
mod_text = consumer_go_mod.read_text(encoding="utf-8")
replace_line = "replace github.com/amnezia-vpn/amneziawg-go/v3 => ./amneziawg-go"
if replace_line not in mod_text:
    mod_text = mod_text.rstrip() + "\n\n" + replace_line + "\n"
    consumer_go_mod.write_text(mod_text, encoding="utf-8")

repo_root = Path(__file__).resolve().parents[1]
for name in ("ksz_packet_inspector.go", "ksz_packet_inspector_test.go", "ksz_live_classifier.go", "ksz_live_classifier_test.go", "ksz_live_catalog_wire.go", "ksz_live_catalog_wire_test.go", "ksz_doh_proxy.go", "ksz_doh_proxy_test.go", "ksz_dns_response_cache.go", "ksz_dns_response_cache_test.go", "ksz_tcp_dns_proxy.go", "ksz_tcp_dns_proxy_test.go", "ksz_physical_tcp_dial.go", "ksz_physical_tcp_dial_test.go", "ksz_gvisor_tcp_forwarder_api_test.go"):
    src = repo_root / "scripts" / "awg" / name
    if not src.is_file():
        raise SystemExit(f"KSZ inspector source missing: {src}")
    (device / name).write_bytes(src.read_bytes())


# Wire the bounded UDP DoH proxy into the same AWG-owned TUN packet loop.
device_go = device / "device.go"
ds = device_go.read_text(encoding="utf-8")
if '"context"' not in ds:
    ds = ds.replace("import (\n", "import (\n\t\"context\"\n", 1)
field_anchor = "\ttun struct {\n\t\tdevice tun.Device\n\t\tmtu    atomic.Int32\n\t}\n"
field_add = field_anchor + "\n\t// KSZ serializes injected DNS replies with normal decrypted TUN writes.\n\tkszTunWriteMu sync.Mutex\n\tkszDoHQueue   chan []byte\n\tkszDoHCtx context.Context\n\tkszDoHCancel context.CancelFunc\n\tkszDoHWorkers sync.WaitGroup\n\tkszTCPDNS     *kszTCPDNSProxy\n\tkszDoHRouteProof kszDoHRouteProof\n\tkszDoHProviders *kszDoHProviderManager\n\tkszDNSCache *kszDNSResponseCache\n\tkszClassifier *kszLiveClassifier\n"
if "kszDoHQueue" not in ds:
    if field_anchor not in ds:
        raise SystemExit("Pinned AWG Device TUN field anchor changed; refusing DoH integration")
    ds = ds.replace(field_anchor, field_add, 1)
if "kszDoHRouteProof kszDoHRouteProof" not in ds:
    tcp_field = "\tkszTCPDNS     *kszTCPDNSProxy\n"
    if tcp_field not in ds:
        raise SystemExit("Pinned AWG Device TCP DNS field anchor changed")
    ds = ds.replace(tcp_field, tcp_field + "\tkszDoHRouteProof kszDoHRouteProof\n", 1)
init_anchor = "\tdevice.closed = make(chan struct{})\n"
if "device.kszDoHQueue = make(chan []byte, 64)" not in ds:
    if init_anchor not in ds:
        raise SystemExit("Pinned AWG Device initialization anchor changed")
    ds = ds.replace(init_anchor, init_anchor + "\tdevice.kszDoHQueue = make(chan []byte, 64)\n\tdevice.kszDoHProviders = newKSZDoHProviderManager()\n\tdevice.kszDNSCache = &kszDNSResponseCache{}\n\tdevice.kszClassifier = newKSZLiveClassifier()\n", 1)
if "device.kszDoHCtx, device.kszDoHCancel = context.WithCancel" not in ds:
    queue_init = "\tdevice.kszDoHQueue = make(chan []byte, 64)\n"
    if queue_init not in ds:
        raise SystemExit("KSZ DoH queue initialization anchor changed")
    ds = ds.replace(queue_init, queue_init + "\tdevice.kszDoHCtx, device.kszDoHCancel = context.WithCancel(context.Background())\n\tdevice.kszDoHWorkers.Add(4)\n\tfor i := 0; i < 4; i++ { go func() { defer device.kszDoHWorkers.Done(); device.kszDoHWorker() }() }\n\tdevice.kszDoHWorkers.Add(1)\n\tgo func() { defer device.kszDoHWorkers.Done(); device.kszDoHProbeWorker() }()\n", 1)
proxy_anchor = "\tdevice.tun.mtu.Store(int32(mtu))\n"
if "newKSZTCPDNSProxy(device, mtu)" not in ds:
    if proxy_anchor not in ds:
        raise SystemExit("Pinned AWG MTU initialization anchor changed")
    ds = ds.replace(proxy_anchor, proxy_anchor + "\tif proxy, err := newKSZTCPDNSProxy(device, mtu); err != nil {\n\t\tdevice.log.Errorf(\"KSZ TCP DNS proxy unavailable; TCP/53 will fail closed: %v\", err)\n\t} else {\n\t\tdevice.kszTCPDNS = proxy\n\t}\n", 1)
close_state_anchor = "\tdevice.state.state.Store(uint32(deviceStateClosed))\n"
if "device.kszDoHCancel()" not in ds:
    if close_state_anchor not in ds:
        raise SystemExit("Pinned AWG Device close-state anchor changed")
    ds = ds.replace(close_state_anchor, close_state_anchor + "\tdevice.kszDoHCancel()\n\tif device.kszTCPDNS != nil { device.kszTCPDNS.Close() }\n\tdevice.kszDoHWorkers.Wait()\n", 1)
close_anchor = "\tdevice.tun.device.Close()\n"
if "device.kszTCPDNS.Close()" not in ds:
    if close_anchor not in ds:
        raise SystemExit("Pinned AWG Device close anchor changed")
    ds = ds.replace(close_anchor, "\tif device.kszTCPDNS != nil { device.kszTCPDNS.Close() }\n" + close_anchor, 1)
serialized_close = "\tdevice.kszTunWriteMu.Lock()\n\tdevice.tun.device.Close()\n\tdevice.kszTunWriteMu.Unlock()\n"
if serialized_close not in ds:
    if close_anchor not in ds:
        raise SystemExit("Pinned AWG TUN close anchor changed; refusing unsynchronized shutdown")
    ds = ds.replace(close_anchor, serialized_close, 1)
device_go.write_text(ds, encoding="utf-8")

receive = device / "receive.go"
rs = receive.read_text(encoding="utf-8")
write_anchor = "\t\t\t_, err := device.tun.device.Write(bufs, MessageTransportOffsetContent)\n"
write_replacement = "\t\t\tdevice.kszTunWriteMu.Lock()\n\t\t\t_, err := device.tun.device.Write(bufs, MessageTransportOffsetContent)\n\t\t\tdevice.kszTunWriteMu.Unlock()\n"
if "device.kszTunWriteMu.Lock()" not in rs:
    if write_anchor not in rs:
        raise SystemExit("Pinned AWG inbound TUN write anchor changed")
    rs = rs.replace(write_anchor, write_replacement, 1)
receive.write_text(rs, encoding="utf-8")

needle = "\t\t\telem.packet = bufs[i][offset : offset+sizes[i]]\n\t\t\telem.padding = padding\n"
replacement = needle + (
    '\t\t\tif info, ok := inspectKSZDNSPacket(elem.packet); ok {\n'
    '\t\t\t\tdevice.log.Verbosef("KSZ TUN DNS packet observed ip_version=%d protocol=%d direction=%s", info.ipVersion, info.protocol, info.direction)\n'
    '\t\t\t}\n'
    '\t\t\tif device.kszInterceptDNS(elem.packet) {\n'
    '\t\t\t\tcontinue // handled asynchronously; failure is fail-closed, never plaintext DNS fallback\n'
    '\t\t\t}\n'
    '\t\t\tif device.kszInterceptTCPDNS(elem.packet) {\n'
    '\t\t\t\tcontinue // terminated by the bounded gVisor TCP DNS proxy; never plaintext fallback\n'
    '\t\t\t}\n'
)
if "device.kszInterceptDNS(elem.packet)" not in source:
    if needle not in source:
        raise SystemExit("Pinned AWG TUN read-loop anchor changed; refusing DoH packet interception")
    source = source.replace(needle, replacement, 1)

if "device.kszObserveDoHBootstrapPacket(elem.packet)" not in source:
    route_anchor = "\t\t\tif device.kszInterceptDNS(elem.packet) {"
    if route_anchor not in source:
        raise SystemExit("Pinned AWG TUN read-loop DNS interception anchor changed; refusing route proof patch")
    source = source.replace(route_anchor, "\t\t\tdevice.kszObserveDoHBootstrapPacket(elem.packet)\n" + route_anchor, 1)

send.write_text(source, encoding="utf-8")

print("KSZ native flow classifier and DNS-to-IP attribution wired into the AWG TUN loop; BLOCK is enforced at TUN egress and DIRECT remains fail-closed through AWG")

