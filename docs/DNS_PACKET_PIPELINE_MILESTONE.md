# DNS response and packet classification pipeline

Added:
- `DnsResponseParser`: bounded parser for successful DNS responses, compressed owner names, and IN-class A/AAAA answers with TTL.
- `PacketClassificationPipeline`: composes IP packet inspection, DNS answer caching, DNS question classification, TLS ClientHello SNI extraction, destination-IP fallback, and stable flow classification.
- Unit tests for compressed DNS answers, pointer loops, TLS SNI classification, and malformed packets.

The pipeline currently accepts complete IP packets from a caller. It is not yet called from the upstream TUN/tun2socks loop. It does not reassemble TCP or IP fragments, decrypt QUIC, inspect ECH, or intercept DoH/DoT. Until a tested adapter is connected, this must not be presented as live per-service routing.
