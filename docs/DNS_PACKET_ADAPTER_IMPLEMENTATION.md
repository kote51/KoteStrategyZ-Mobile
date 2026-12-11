# KSZ DNS packet adapter implementation

Status: UDP DNS forwarding and synthetic TUN response injection are implemented in the AWG Go device path and covered by deterministic Go tests. TCP DNS is transparently forwarded by the existing AWG peer route (not terminated by the adapter). Physical-underlay leak protection is NOT yet device-verified.

## Safety invariants

- AmneziaWG remains the sole Android VPN/TUN owner.
- No DNS packet may be sent through an unverified physical-underlay socket.
- The packet reader must never block on a resolver, a Kotlin callback, or a full work queue.
- Unknown, malformed, fragmented, oversized, or unsupported packets retain the existing safe behavior until a tested handler explicitly owns them.
- No DNS packet content, query names, or response data may be written to application logs.
- R8/minification remains disabled in this workstream.

## Phase 1 — bounded packet metadata parser

Implemented in `scripts/awg/ksz_packet_inspector.go`:

- IPv4 and IPv6 base headers.
- IPv4 options and bounded IPv6 extension-header traversal.
- UDP and TCP transport headers.
- DNS query/response direction checks against the DNS QR bit.
- UDP datagram length checks.
- TCP DNS two-byte message-length validation for a single complete DNS frame.
- Explicit payload offsets and lengths plus source/destination address and port metadata.
- Fragmented packets are rejected by this parser; fragment reassembly is not implemented.
- Malformed and incomplete DNS frames are rejected.

The parser is now used by a bounded UDP adapter in the existing AWG TUN reader. UDP queries admitted to a bounded queue are withheld from the ordinary peer packet queue, forwarded through an unprotected UDP socket to the original destination (therefore routed by Android through the same VPN TUN and peer AllowedIPs), and returned to the original app by synthesizing an IP/UDP response into the existing TUN. Adapter-created upstream sockets are identified by their source port + resolver address to prevent recursive interception. The TUN response writer is serialized with normal decrypted peer writes. Queue saturation, resolver errors, invalid responses, and shutdown drop the query rather than sending it outside the VPN.

## Required adapter architecture

1. **TUN ingress ownership:** intercept DNS only inside the existing AWG `RoutineReadFromTUN` path. A packet becomes adapter-owned only after it has been admitted to a bounded queue. No second VPN or TUN is allowed.
2. **UDP path:** implemented with a 64-packet bounded queue, two workers, per-query connected UDP sockets, transaction-ID/QR validation, 3-second deadlines, cancellation on adapter shutdown, source-port recursion suppression, and synthesized replies. Queue saturation or resolver failure drops the query (fail closed).
3. **Resolver path:** current UDP adapter forwards to the DNS server address present in the intercepted packet using an unprotected UDP socket. The address must be covered by the active AWG peer AllowedIPs before the packet is intercepted; Android routes this app socket through the same VPN TUN. The socket is never passed to VpnService.protect. A DoH bridge is not required for this first implementation.
4. **Response injection:** construct a valid response packet back into the existing TUN device. Validate tuple, DNS ID, QR bit, message bounds, IP/UDP checksums, MTU, and cancellation before injection.
5. **TCP DNS:** TCP/53 is not intercepted by the UDP adapter. It remains on the existing AWG TCP packet path and is routed to the peer by AllowedIPs; normal TCP state, segmentation, retransmission, and response delivery remain owned by Android's network stack and the remote resolver. This is transparent TCP forwarding, not a local TCP DNS proxy.
6. **IPv4/IPv6 and fragments:** support both address families. Fragment reassembly must be bounded by memory, fragment count, per-flow lifetime, and global limits; until then fragmented DNS is unsupported and must not be misclassified as a complete query.
7. **Lifecycle:** stop accepting work before TUN teardown; cancel resolver requests; drain or reject pending work; close loopback sockets; ensure no goroutine can inject into a closed TUN.
8. **Health and leak policy:** publish route evidence only after the actual unprotected UDP socket is observed traversing the active AWG peer and a matching response is injected; until device capture confirms this, the state remains unverified. Unknown, starting, stopping, and unverified states fail closed.

## Acceptance gates

- Go unit tests for parser, packet construction, checksums, tuple matching, malformed lengths, fragmentation limits, and concurrent completion.
- Go unit tests for UDP response construction, IPv4/IPv6 checksums, transaction-ID validation, and MTU truncation (added).\n- Device integration tests for UDP DNS and TCP fallback over IPv4 and IPv6 (still required).
- Tests for resolver timeout, cancellation, queue saturation, network handover, TUN shutdown, duplicate IDs, and no recursion.
- Device packet captures prove intercepted UDP DNS queries, adapter-created upstream UDP sockets, TCP DNS, and replies traverse the AWG peer, while no DNS appears on the physical underlay (still required).
- A real Android test verifies both UDP DNS and TCP fallback on the target device and a second device.

Do not mark DNS leak protection or split routing complete until device packet captures prove no physical-underlay DNS. Do not mark the adapter fully accepted until Android device tests pass.
