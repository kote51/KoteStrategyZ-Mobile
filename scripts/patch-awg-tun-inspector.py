#!/usr/bin/env python3
"""Apply the KSZ bounded DNS-over-UDP adapter to the pinned AWG Go module."""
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
needle = "\t\t\telem.packet = bufs[i][offset : offset+sizes[i]]\n\t\t\telem.padding = padding\n"
replacement = needle + (
    '\t\t\tif info, ok := inspectKSZDNSPacket(elem.packet); ok {\n'
    '\t\t\t\tdevice.log.Verbosef("KSZ TUN DNS packet observed ip_version=%d protocol=%d direction=%s", info.ipVersion, info.protocol, info.direction)\n'
    '\t\t\t\tif info.protocol == 17 && info.direction == "query" && !device.dnsAdapter.IsUpstreamPacket(info) {\n'
    '\t\t\t\t\tvar dnsDestination []byte\n'
    '\t\t\t\t\tif info.ipVersion == 4 {\n'
    '\t\t\t\t\t\tdnsDestination = elem.packet[IPv4offsetDst : IPv4offsetDst+net.IPv4len]\n'
    '\t\t\t\t\t} else {\n'
    '\t\t\t\t\t\tdnsDestination = elem.packet[IPv6offsetDst : IPv6offsetDst+net.IPv6len]\n'
    '\t\t\t\t\t}\n'
    '\t\t\t\t\tif device.allowedips.Lookup(dnsDestination) != nil {\n'
    '\t\t\t\t\t\tif !device.dnsAdapter.Enqueue(info, elem.packet) {\n'
    '\t\t\t\t\t\t\tdevice.log.Verbosef("KSZ DNS adapter queue full or stopping; dropping DNS query")\n'
    '\t\t\t\t\t\t}\n'
    '\t\t\t\t\t\tcontinue\n'
    '\t\t\t\t\t}\n'
    '\t\t\t\t}\n'
    '\t\t\t}\n'
    '\t\t\t}\n'
)
if "device.dnsAdapter.Enqueue(info, elem.packet)" not in source:
    if needle not in source:
        raise SystemExit("Pinned AWG TUN read-loop anchor changed; refusing unsafe DNS adapter patch")
    source = source.replace(needle, replacement, 1)
    send.write_text(source, encoding="utf-8")

consumer_go_mod = module.parent / "go.mod"
mod_text = consumer_go_mod.read_text(encoding="utf-8")
replace_line = "replace github.com/amnezia-vpn/amneziawg-go/v3 => ./amneziawg-go"
if replace_line not in mod_text:
    mod_text = mod_text.rstrip() + "\n\n" + replace_line + "\n"
    consumer_go_mod.write_text(mod_text, encoding="utf-8")

repo_root = Path(__file__).resolve().parents[1]
for name in ("ksz_packet_inspector.go", "ksz_packet_inspector_test.go", "ksz_dns_adapter.go", "ksz_dns_adapter_test.go"):
    src = repo_root / "scripts" / "awg" / name
    if not src.is_file():
        raise SystemExit(f"KSZ inspector source missing: {src}")
    (device / name).write_bytes(src.read_bytes())

# Attach the adapter to the existing AWG device lifecycle. Adapter workers are
# stopped and joined before the TUN descriptor is closed.
device_go = device / "device.go"
device_source = device_go.read_text(encoding="utf-8")
tun_anchor = "\ttun struct {\n\t\tdevice tun.Device\n\t\tmtu    atomic.Int32\n\t}\n"
tun_replacement = tun_anchor + "\n\ttunWriteMu sync.Mutex\n\tdnsAdapter *kszDNSAdapter\n"
if "dnsAdapter *kszDNSAdapter" not in device_source:
    if tun_anchor not in device_source:
        raise SystemExit("Pinned AWG Device struct changed; refusing DNS adapter attachment")
    device_source = device_source.replace(tun_anchor, tun_replacement, 1)
new_device_anchor = "\tdevice.tun.device = tunDevice\n"
if "device.dnsAdapter = newKSZDNSAdapter(device)" not in device_source:
    if new_device_anchor not in device_source:
        raise SystemExit("Pinned AWG NewDevice anchor changed; refusing DNS adapter startup")
    device_source = device_source.replace(new_device_anchor, new_device_anchor + "\tdevice.dnsAdapter = newKSZDNSAdapter(device)\n", 1)
close_anchor = "\tdevice.tun.device.Close()\n"
if "device.dnsAdapter.Close()" not in device_source:
    if close_anchor not in device_source:
        raise SystemExit("Pinned AWG Device.Close anchor changed; refusing DNS adapter teardown")
    device_source = device_source.replace(close_anchor, "\tdevice.dnsAdapter.Close()\n" + close_anchor, 1)
device_go.write_text(device_source, encoding="utf-8")

# Serialize all packet writes into the single TUN device, including decrypted
# peer packets and DNS responses synthesized by the adapter.
receive = device / "receive.go"
receive_source = receive.read_text(encoding="utf-8")
receive_anchor = "\t\tif len(bufs) > 0 {\n\t\t\t_, err := device.tun.device.Write(bufs, MessageTransportOffsetContent)"
receive_replacement = (
    '\t\tif len(bufs) > 0 {\n'
    '\t\t\tdevice.tunWriteMu.Lock()\n'
    '\t\t\t_, err := device.tun.device.Write(bufs, MessageTransportOffsetContent)\n'
    '\t\t\tdevice.tunWriteMu.Unlock()'
)
if "device.tunWriteMu.Lock()" not in receive_source:
    if receive_anchor not in receive_source:
        raise SystemExit("Pinned AWG TUN receive write anchor changed; refusing unsafe serialization patch")
    receive_source = receive_source.replace(receive_anchor, receive_replacement, 1)
    receive.write_text(receive_source, encoding="utf-8")


# Observe decrypted packets returning from the AWG peer immediately before
# they are written back into the existing TUN. This remains read-only.
receive = device / "receive.go"
receive_source = receive.read_text(encoding="utf-8")
receive_anchor = "\t\tif len(bufs) > 0 {\n\t\t\t_, err := device.tun.device.Write(bufs, MessageTransportOffsetContent)"
receive_replacement = (
    '\t\tif len(bufs) > 0 {\n'
    '\t\t\tfor _, packet := range bufs {\n'
    '\t\t\t\tif len(packet) >= MessageTransportOffsetContent {\n'
    '\t\t\t\t\tif info, ok := inspectKSZDNSPacket(packet[MessageTransportOffsetContent:]); ok {\n'
    '\t\t\t\t\t\tdevice.log.Verbosef("KSZ TUN DNS packet observed ip_version=%d protocol=%d direction=%s", info.ipVersion, info.protocol, info.direction)\n'
    '\t\t\t\t\t}\n'
    '\t\t\t\t}\n'
    '\t\t\t}\n'
    '\t\t\t_, err := device.tun.device.Write(bufs, MessageTransportOffsetContent)'
)
if 'KSZ TUN DNS packet observed' not in receive_source:
    if receive_anchor not in receive_source:
        raise SystemExit("Pinned AWG TUN write-loop anchor changed; refusing unsafe patch")
    receive_source = receive_source.replace(receive_anchor, receive_replacement, 1)
    receive.write_text(receive_source, encoding="utf-8")

print("KSZ bounded UDP DNS forwarding and TUN response injection wired into the existing AWG device")
