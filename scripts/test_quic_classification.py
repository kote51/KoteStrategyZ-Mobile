#!/usr/bin/env python3
"""Guard QUIC Initial classification and service endpoint selection."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
inspector = (root / "core/src/main/kotlin/com/kotestrategyz/core/QuicPacketInspector.kt").read_text(encoding="utf-8")
packet = (root / "core/src/main/kotlin/com/kotestrategyz/core/IpPacketInspector.kt").read_text(encoding="utf-8")
pipeline = (root / "core/src/main/kotlin/com/kotestrategyz/core/PacketClassificationPipeline.kt").read_text(encoding="utf-8")
route_test = (root / "core/src/test/kotlin/com/kotestrategyz/core/ServiceEngineRouteTableTest.kt").read_text(encoding="utf-8")
quic_test = (root / "core/src/test/kotlin/com/kotestrategyz/core/QuicPacketInspectorTest.kt").read_text(encoding="utf-8")
pipeline_test = (root / "core/src/test/kotlin/com/kotestrategyz/core/PacketClassificationPipelineTest.kt").read_text(encoding="utf-8")

for token in ["QUIC_V1", "QUIC_V2", "MAX_CONNECTION_ID", "fun isInitial"]:
    if token not in inspector:
        raise SystemExit(f"QUIC recognizer missing {token}")
for token in ["PacketTrafficKind.QUIC_INITIAL", "QuicPacketInspector.isInitial(payload)"]:
    if token not in packet:
        raise SystemExit(f"UDP packet inspector missing {token}")
if "decoded.trafficKind" not in pipeline:
    raise SystemExit("Packet classification pipeline does not preserve QUIC traffic kind")
if "dnsAddresses.resolve(" not in pipeline:
    raise SystemExit("QUIC service attribution must use DNS-derived destination IP mapping")
if "dnsClassifiedQuicFlowsResolveToTheMatchingServiceEndpoint" not in route_test:
    raise SystemExit("Missing service endpoint route test for QUIC classifications")
if "recognizesQuicV2InitialType" not in quic_test or "classifiesQuicInitialByRecentDnsAddress" not in pipeline_test:
    raise SystemExit("Missing QUIC v1/v2 or DNS-based service classification tests")

print("QUIC Initial recognition and DNS-based service endpoint classification: OK")
