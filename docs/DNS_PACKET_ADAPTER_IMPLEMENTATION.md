# KSZ DNS packet adapter implementation

Status: phase 1 packet-boundary parsing only. DNS forwarding is NOT implemented by this document or the current parser.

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

This is parser groundwork, not a packet adapter: the current AWG hook remains observational and does not intercept, forward, drop, rewrite, or inject DNS packets.

## Required adapter architecture

1. **TUN ingress ownership:** intercept DNS only inside the existing AWG `RoutineReadFromTUN` path. A packet becomes adapter-owned only after it has been admitted to a bounded queue. No second VPN or TUN is allowed.
2. **UDP path:** bounded per-query work queue, transaction correlation, timeout/cancellation, duplicate suppression, and exactly-once completion. The original DNS packet must not be sent to the peer after the adapter accepts ownership.
3. **Resolver bridge:** use a loopback-only IPC bridge between the Go TUN adapter and Android. Android must issue DoH using a socket explicitly bound to the active AWG VPN Network. The DoH TCP/443 traffic then follows the existing AWG TUN; it must not use a protected physical-underlay socket.
4. **Response injection:** construct a valid response packet back into the existing TUN device. Validate tuple, DNS ID, QR bit, message bounds, IP/UDP checksums, MTU, and cancellation before injection.
5. **TCP DNS:** use a real TCP stream implementation with SYN/ACK state, sequence/acknowledgment handling, retransmission, reassembly, FIN/RST and bounded connection lifetime. Do not treat individual TCP segments as complete DNS messages. Prefer a maintained userspace TCP/IP stack rather than a hand-written partial TCP state machine.
6. **IPv4/IPv6 and fragments:** support both address families. Fragment reassembly must be bounded by memory, fragment count, per-flow lifetime, and global limits; until then fragmented DNS is unsupported and must not be misclassified as a complete query.
7. **Lifecycle:** stop accepting work before TUN teardown; cancel resolver requests; drain or reject pending work; close loopback sockets; ensure no goroutine can inject into a closed TUN.
8. **Health and leak policy:** publish route evidence only after the actual DoH socket is bound to the active AWG Network and successful request/response validation. Unknown, starting, stopping, and unverified states fail closed.

## Acceptance gates

- Go unit tests for parser, packet construction, checksums, tuple matching, malformed lengths, fragmentation limits, and concurrent completion.
- UDP and TCP DNS integration tests over IPv4 and IPv6.
- Tests for resolver timeout, cancellation, queue saturation, network handover, TUN shutdown, duplicate IDs, and no recursion.
- Device packet captures prove DNS queries and replies traverse the AWG peer, while no DNS appears on the physical underlay.
- A real Android test verifies both UDP DNS and TCP fallback on the target device and a second device.

Do not mark DNS forwarding, DNS leak protection, or split routing complete until all applicable gates pass.
