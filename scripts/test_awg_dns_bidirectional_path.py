#!/usr/bin/env python3
"""Source guard for observing both directions of the AWG DNS packet path."""
from pathlib import Path
import re

patcher = Path("scripts/patch-awg-tun-inspector.py").read_text(encoding="utf-8")
inspector = Path("scripts/awg/ksz_packet_inspector.go").read_text(encoding="utf-8")
normalized_inspector = re.sub(r"^\s*//\s?", "", inspector, flags=re.MULTILINE)
normalized_inspector = " ".join(normalized_inspector.split())

checks = {
    "TUN ingress observer patches the pinned AWG reader": 'send = device / "send.go"' in patcher and "KSZ TUN DNS packet observed" in patcher,
    "decrypted DNS response observer patches AWG receive path": 'receive = device / "receive.go"' in patcher and "KSZ TUN DNS packet delivered" in patcher,
    "both UDP and TCP DNS are recognized": "case 6:" in inspector and "case 17:" in inspector,
    "DNS direction is identified from port 53": "destinationPort == 53" in inspector and "sourcePort == 53" in inspector,
    "observer remains read-only": "never changes packet bytes" in normalized_inspector,
}
missing = [label for label, ok in checks.items() if not ok]
if missing:
    raise SystemExit("AWG DNS bidirectional path regression: " + ", ".join(missing))
print("AWG DNS bidirectional path source checks passed (packet capture is still required for leak-proof verification)")
