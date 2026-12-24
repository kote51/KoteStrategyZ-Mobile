# TUN packet inspection milestone

`IpPacketInspector` is a bounded, side-effect-free decoder for complete IPv4 and IPv6 packets. It extracts TCP/UDP endpoints and a copied transport payload so a future Android TUN adapter can pass DNS and TLS bytes into the hostname/classification layer.

## Supported now
- IPv4 and IPv6 base headers.
- TCP and UDP header validation and payload extraction.
- IPv6 Hop-by-Hop, Routing, Fragment, AH, and Destination Options header traversal.
- Strict length bounds and rejection of fragmented IP packets.

## Explicitly not implemented
- IP fragment reassembly.
- TCP stream reassembly (TLS ClientHello can span TCP segments).
- DNS response parsing and IP-to-hostname observation from live packets.
- QUIC Initial decryption / SNI extraction, ECH, DoH/DoT.
- Feeding packet decisions into hev-socks5-tunnel or independent ByeDPI engines.

The inspector is a tested core building block, not yet connected to the running VPN data plane. Fragmented packets are rejected rather than misclassified; the live adapter must forward them through a safe default path or add a proper reassembler before enabling service-specific routing.
