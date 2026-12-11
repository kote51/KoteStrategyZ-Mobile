# Live service routing and DNS-over-AWG implementation boundary

This milestone tracks roadmap items 9–12. It is intentionally explicit about the two
currently separate data planes.

## What is already present

- The ByeDPI/hev VPN path has a native C service classifier and per-service SOCKS
  worker ports. `scripts/prepare-native-routing.py` patches the pinned hev tunnel,
  parses service worker ports, learns service-to-IP mappings from DNS answers, and
  selects a worker from the destination address.
- `KSZServiceEngineManager` starts isolated workers and publishes a service only
  after its SOCKS endpoint passes a service-specific probe.
- The AmneziaWG Go TUN read loop has a KSZ DNS packet observer. It logs packet
  metadata only; it does not divert or rewrite packets.
- Portable Kotlin packet classification, DNS parsing, resolver selection, DoH
  transport, and DNS fail-closed policy primitives exist.

## What is not yet implemented

- The native ByeDPI/hev service router is not the AmneziaWG TUN router. The app
  currently has mutually exclusive VPN ownership; do not describe the ByeDPI
  service routes as live per-service routes inside AWG.
- `PacketClassificationPipeline` is not called by the AWG Go packet loop.
- DNS UDP/TCP port 53 packets are not intercepted, queued, forwarded to DoH over
  the selected AWG Network, or reinjected as DNS responses into the original TUN.
- The DoH transport primitive is not wired to an AWG packet adapter or active
  resolver health/failover loop.
- `DnsLeakProtectionPolicy` is a pure policy function, not an enforcement point.
  No packet capture currently proves that DNS cannot escape to a physical network.
- Split routing (per-app/per-domain/per-service bypass or tunnel policy) is not
  implemented for AWG and must not silently route around the tunnel.

## Required implementation sequence

1. Preserve and test the existing ByeDPI native service routing as a separate
   backend; expose verified/degraded route state rather than treating a worker
   launch as route success.
2. Define one AWG TUN packet ownership boundary with bounded queues, cancellation,
   backpressure, packet validation, and deterministic shutdown.
3. Add a DNS transaction adapter for IPv4/IPv6 UDP and TCP: parse query, resolve
   using a numeric-bootstrap DoH connection bound to the selected AWG Network,
   validate transaction ID/question, and reinject a correctly checksummed response
   into the original TUN. Prevent recursive interception of resolver transport.
4. Enforce fail-closed/fail-open policy at that same packet boundary; record only
   redacted reason codes. Test tunnel-down, startup, handover, resolver failure,
   IPv4-only, IPv6-only, and dual-stack conditions.
5. Only after packet-level routing and DNS leak tests pass, design AWG split-routing
   rules with explicit precedence, conflict handling, and a user-visible policy.

## Acceptance evidence

A green source-level test or APK build is not packet-routing evidence. Completion
requires deterministic unit/integration tests, a packet capture showing resolver
transport inside AWG and no plaintext DNS on the physical interface, plus device
tests on Wi-Fi/mobile and handover. Until then items remain `[~]` or `[ ]`.


## 2026-12-12 — roadmap item 11 implementation slice

A separate Draft workstream, based on the item 9–12 branch, has started the AWG-side DNS packet adapter core:

- Added a Go adapter contract that accepts an explicitly injected resolver; it does not create a process-default socket or guess a physical-network route.
- Added IPv4/IPv6 UDP/53 query parsing for complete, unfragmented datagrams.
- Added transaction-ID, QR-bit, question-count, and question-section validation before accepting a resolver response.
- Added construction of IPv4/IPv6 UDP response packets with swapped endpoints and computed IP/UDP checksums.
- Added a bounded 1232-byte UDP response policy. Larger valid responses are converted to DNS TC responses so clients can retry over TCP rather than receiving an oversized packet.
- Added deterministic Go tests for IPv4, IPv6, mismatched transactions, fragments, and malformed resolver responses.

This is not yet a live DNS forwarder: the resolver is an injected interface, not yet connected to the existing network-bound DoH transport. The adapter is not yet scheduled from RoutineReadFromTUN, responses are not yet reinjected with tun.Device.Write, and TCP DNS stream handling is not yet implemented. The next slice is the bounded/cancellable resolver bridge through the selected AWG VPN Network, followed by TUN reinjection and TCP/53 support. Item 11 stays [~] until those paths and packet-level tests pass.
