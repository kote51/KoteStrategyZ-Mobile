#!/usr/bin/env python3
"""Apply the KSZ read-only DNS packet observer to the pinned AWG Go module."""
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
needle = """\t\t\telem.packet = bufs[i][offset : offset+sizes[i]]
\t\t\telem.padding = padding
"""
replacement = needle + """\t\t\tif info, ok := inspectKSZDNSPacket(elem.packet); ok {
\t\t\t\tdevice.log.Verbosef("KSZ TUN DNS packet observed ip_version=%d protocol=%d direction=%s", info.ipVersion, info.protocol, info.direction)
\t\t\t}
"""
if "inspectKSZDNSPacket(elem.packet)" not in source:
    if needle not in source:
        raise SystemExit("Pinned AWG TUN read-loop anchor changed; refusing unsafe patch")
    source = source.replace(needle, replacement, 1)
    send.write_text(source, encoding="utf-8")

repo_root = Path(__file__).resolve().parents[1]
for name in ("ksz_packet_inspector.go", "ksz_packet_inspector_test.go"):
    src = repo_root / "scripts" / "awg" / name
    if not src.is_file():
        raise SystemExit(f"KSZ inspector source missing: {src}")
    (device / name).write_bytes(src.read_bytes())

print("KSZ read-only DNS packet observer wired into AmneziaWG RoutineReadFromTUN")
