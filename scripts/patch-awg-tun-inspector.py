#!/usr/bin/env python3
"""Apply the KSZ read-only DNS packet observer to the pinned AWG Go module."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: patch-awg-tun-inspector.py <amneziawg-go-module-dir>")

module = Path(sys.argv[1]).resolve()
device = module / "device"
send = device / "send.go"
receive = device / "receive.go"
if not send.is_file() or not receive.is_file() or not (module / "go.mod").is_file():
    raise SystemExit(f"Not an AmneziaWG Go module: {module}")

source = send.read_text(encoding="utf-8")
needle = "\t\t\telem.packet = bufs[i][offset : offset+sizes[i]]\n\t\t\telem.padding = padding\n"
replacement = needle + (
    '\t\t\tif info, ok := inspectKSZDNSPacket(elem.packet); ok {\n'
    '\t\t\t\tdevice.log.Verbosef("KSZ TUN DNS packet observed ip_version=%d protocol=%d direction=%s", info.ipVersion, info.protocol, info.direction)\n'
    '\t\t\t}\n'
)
if "inspectKSZDNSPacket(elem.packet)" not in source:
    if needle not in source:
        raise SystemExit("Pinned AWG TUN read-loop anchor changed; refusing unsafe patch")
    source = source.replace(needle, replacement, 1)
    send.write_text(source, encoding="utf-8")

# Observe authenticated DNS responses immediately before they are delivered
# back into the Android TUN. The normal AWG receive path still performs the
# actual packet reinjection; this hook never rewrites or diverts packet bytes.
receive_source = receive.read_text(encoding="utf-8")
receive_needle = "\t\t\tbufs = append(bufs, elem.buffer[int(elem.padding):int(elem.padding)+MessageTransportHeaderSize+len(elem.packet)])"
receive_replacement = (
    '\t\t\tif info, ok := inspectKSZDNSPacket(elem.packet); ok {\\n'
    '\t\t\t\tdevice.log.Verbosef("KSZ TUN DNS packet delivered ip_version=%d protocol=%d direction=%s", info.ipVersion, info.protocol, info.direction)\\n'
    '\t\t\t}\\n' + receive_needle
)
if "KSZ TUN DNS packet delivered" not in receive_source:
    if receive_needle not in receive_source:
        raise SystemExit("Pinned AWG receive-to-TUN anchor changed; refusing unsafe patch")
    receive_source = receive_source.replace(receive_needle, receive_replacement, 1)
    receive.write_text(receive_source, encoding="utf-8")

consumer_go_mod = module.parent / "go.mod"
mod_text = consumer_go_mod.read_text(encoding="utf-8")
replace_line = "replace github.com/amnezia-vpn/amneziawg-go/v3 => ./amneziawg-go"
if replace_line not in mod_text:
    mod_text = mod_text.rstrip() + "\n\n" + replace_line + "\n"
    consumer_go_mod.write_text(mod_text, encoding="utf-8")

repo_root = Path(__file__).resolve().parents[1]
for name in (
    "ksz_packet_inspector.go",
    "ksz_packet_inspector_test.go",
    "ksz_dns_udp_adapter.go",
    "ksz_dns_udp_adapter_test.go",
    "ksz_dns_udp_dispatcher.go",
    "ksz_dns_udp_dispatcher_test.go",
):
    src = repo_root / "scripts" / "awg" / name
    if not src.is_file():
        raise SystemExit(f"KSZ AWG DNS source missing: {src}")
    (device / name).write_bytes(src.read_bytes())

print("KSZ AWG DNS observer and UDP packet-adapter core prepared")
