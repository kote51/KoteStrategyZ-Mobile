# DNS response and packet classification pipeline

Added:
- `DnsResponseParser`: bounded parser for successful DNS responses, compressed owner names, and IN-class A/AAAA answers with TTL.
- `PacketClassificationPipeline`: composes IP packet inspection, DNS answer caching, DNS question classification, TLS ClientHello SNI extraction, destination-IP fallback, and stable flow classification.
- Unit tests for compressed DNS answers, pointer loops, TLS SNI classification, and malformed packets.

The pipeline currently accepts complete IP packets from a caller. It is not yet called from the upstream TUN/tun2socks loop. It does not reassemble TCP or IP fragments, decrypt QUIC, inspect ECH, or intercept DoH/DoT. Until a tested adapter is connected, this must not be presented as live per-service routing.

## AWG TUN DoH interception milestone (UDP)

The pinned AmneziaWG Go packet loop now has a fail-closed UDP/53 interception path:
- DNS packets are copied out of the outbound TUN buffer into a bounded queue and handled by a fixed worker pool.
- The DoH client uses literal IPv4 bootstrap addresses, TLS hostname verification, and an AWG AllowedIPs route check before dialing. It does not resolve the DoH hostname through system DNS.
- Replies are injected into the same TUN through a serialized writer, with IP/UDP checksums rebuilt and transaction IDs checked.
- IPv6 Hop-by-Hop and Destination Options headers are walked with strict bounds. IPv4 fragments, IPv6 Fragment/Routing/AH/ESP and unsupported extension headers are not intercepted; they remain on the ordinary AWG route.
- Oversized UDP DNS answers are reduced to a standards-compliant TC response containing the full question when it fits the tunnel MTU. The client may retry over TCP.

Not complete: TCP/53 is not yet terminated by the DoH proxy. A correct implementation requires a bounded TCP state machine or an embedded TCP/IP stack (SYN/ACK, sequence tracking, retransmission, windows, FIN/RST and timeouts); simply treating TCP payloads as DNS datagrams would corrupt connections. Fragment reassembly is also not implemented. The current UDP path is an implementation milestone, not proof of end-to-end DNS operation on Android; device-level route, TLS, loss/recovery and leak tests remain required.
