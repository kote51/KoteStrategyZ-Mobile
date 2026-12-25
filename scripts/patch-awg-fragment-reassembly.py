#!/usr/bin/env python3
"""Wire bounded IPv4/IPv6 fragment reassembly into the existing AWG TUN reader."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: patch-awg-fragment-reassembly.py <amneziawg-go-module-dir>")

module = Path(sys.argv[1]).resolve()
device = module / "device"
send = device / "send.go"
if not send.is_file():
    raise SystemExit(f"AmneziaWG send.go missing: {send}")

root = Path(__file__).resolve().parents[1]
for name in ("ksz_ip_reassembly.go", "ksz_ip_reassembly_test.go"):
    source = root / "scripts" / "awg" / name
    if not source.is_file():
        raise SystemExit(f"KSZ reassembly source missing: {source}")
    (device / name).write_bytes(source.read_bytes())

source = send.read_text(encoding="utf-8")
loop_anchor = "\tfor i := range elems {\n\t\telems[i] = device.NewOutboundElement()\n"
loop_replacement = "\tkszReassembler := newKSZIPReassembler()\n\n" + loop_anchor
if "kszReassembler := newKSZIPReassembler()" not in source:
    if loop_anchor not in source:
        raise SystemExit("Pinned AWG TUN buffer initialization anchor changed")
    source = source.replace(loop_anchor, loop_replacement, 1)

packet_anchor = "\t\t\telem.padding = padding\n"
hook = (
    packet_anchor
    + "\t\t\tassembled, fragmentStatus := kszReassembler.Process(elem.packet, time.Now())\n"
    + "\t\t\tif fragmentStatus == kszFragHold || fragmentStatus == kszFragDrop {\n"
    + "\t\t\t\tcontinue // Incomplete or invalid datagrams never enter policy or peer routing.\n"
    + "\t\t\t}\n"
    + "\t\t\tif fragmentStatus == kszFragComplete {\n"
    + "\t\t\t\tif len(assembled) == 0 || offset > len(elem.buffer) || len(assembled) > len(elem.buffer)-offset {\n"
    + "\t\t\t\t\tcontinue // Keep the AWG pooled buffer bound; never truncate a reassembled datagram.\n"
    + "\t\t\t\t}\n"
    + "\t\t\t\tcopy(elem.buffer[offset:offset+len(assembled)], assembled)\n"
    + "\t\t\t\telem.packet = elem.buffer[offset : offset+len(assembled)]\n"
    + "\t\t\t}\n"
)
if "kszReassembler.Process(elem.packet, time.Now())" not in source:
    if packet_anchor not in source:
        raise SystemExit("Pinned AWG TUN packet anchor changed; refusing fragment hook")
    source = source.replace(packet_anchor, hook, 1)

send.write_text(source, encoding="utf-8")
print("Bounded IPv4/IPv6 reassembly, including IPv6 atomic-fragment normalization, is active before DNS interception, classification and AllowedIPs peer lookup.")
