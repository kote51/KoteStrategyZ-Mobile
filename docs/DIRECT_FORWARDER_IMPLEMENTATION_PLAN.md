# DIRECT physical-network forwarder — implementation plan

- **Status:** Stage A partial — Android fail-closed per-socket binding endpoint and AWG-lifecycle publication of one unambiguous validated physical Network are implemented. Go/JNI invocation, native call-site close-once enforcement, source verification from the native flow, and device acceptance remain open. The Kotlin JNI-facing adapter now duplicates the caller FD with ParcelFileDescriptor.fromFd(), binds/closes only that duplicate, and leaves the original owned by the native caller. No DIRECT packet forwarding is enabled.
- **Date:** 2026-12-16
- **Related decisions:** ADR-0001, ADR-0002, ADR-0003

## Verified repository baseline

- The existing AmneziaWG engine is the sole Android VPN/TUN owner.
- `scripts/awg/ksz_live_classifier.go` classifies packets in the AWG TUN reader, but `kszApplyLiveDecision` deliberately maps DIRECT and BLOCK candidates back to AMNEZIA_WG.
- `scripts/awg/ksz_tcp_dns_proxy.go` already embeds gVisor's TCP/IP stack, a channel link endpoint, packet injection, and a TCP listener. Its scope is TCP/53 termination for DNS-over-HTTPS, not general-purpose flow forwarding.
- `android-adapter/.../MtProtoPhysicalNetworkRoute.kt` demonstrates validation and socket binding for ordinary Kotlin MTProto sockets. It is not a raw-IP TUN packet forwarder and is not currently connected to the AWG Go packet loop.
- The existing underlay JNI bridge reports network changes and refreshes AWG's own UDP sockets. It does not expose a physical-network socket-binding service to arbitrary DIRECT flows.

## Required data-plane shape

Do not skip AWG peer lookup and do not write an unmodified TUN IP packet to a normal TCP/UDP socket. A TUN packet is an IP-layer datagram; an ordinary socket expects transport-layer stream/datagram semantics.

The implementation should terminate and proxy eligible flows at the existing AWG TUN boundary:

1. Parse IPv4/IPv6 safely and classify each flow. Unknown, ambiguous, malformed, unsupported, or untracked traffic remains on the existing AWG path.
2. For DIRECT TCP, use a bounded transparent TCP forwarder backed by the already-pinned gVisor TCP/IP stack. Preserve the original destination tuple, stream ordering, half-close, resets, timeouts, and backpressure.
3. For DIRECT UDP, use a bounded UDP forwarder with explicit datagram boundaries, per-flow idle expiry, source/destination tuple tracking, and bounded queues. QUIC must remain datagram-preserving.
4. Outbound connections must be created on the selected, validated physical Android Network. A dedicated Android/JNI socket-binding bridge is required; the current MTProto helper alone is insufficient. Never assume that the process default route is the intended underlay.
5. Replies must be translated back into the corresponding virtual flow by the packet stack. No reply may be injected into AWG's ordinary peer path as though it came from the remote peer.
6. Each flow is pinned to one underlay generation. On Wi-Fi/cellular handover, network loss, policy/catalog replacement, AWG shutdown, or generation change, cancel and remove stale flows; do not silently migrate an established TCP flow.
7. DNS must obey ADR-0003. Until DIRECT DNS has a separately proven resolver bound to the same physical Network, DNS and unclassifiable flows stay on the safe AWG path. No cross-class resolver fallback.
8. Add privacy-safe counters/reasons only; do not log payloads, full hostnames, or user traffic contents.

## Implementation stages and acceptance gates

### Stage A — socket-binding bridge

Progress (2026-12-16):
- Added `KszPhysicalNetworkSocketBinder` as an Android-side endpoint accepting an exact `Network`, generation, and `FileDescriptor`.
- The endpoint rejects VPN/unvalidated networks, stale generations, identity mismatches, invalid descriptors, and source addresses not present in the selected Network's LinkProperties.
- Failed publication invalidates the previous selection before checking the replacement; failed binds return a non-zero status and leave descriptor closure to the native owner.
- Added a static contract test and wired it into the Android engine workflow.
- The AWG controller now registers a physical-network callback for the lifetime of the active tunnel, filters out VPN/unvalidated/non-Internet networks, and publishes a monotonically increasing generation to the Android endpoint. If zero or multiple eligible physical networks exist, it clears the selection rather than guessing. Callback registration is removed and the endpoint invalidated on connect failure and disconnect.
- A static lifecycle contract test is wired into Android Engine CI. This closes Android-to-endpoint lifecycle publication only; it does not yet publish the identity/generation into Go, invoke the binder from a Go-created socket, or prove descriptor ownership/source verification.

### Stage A — socket-binding bridge — remaining acceptance gates
- Publish the selected physical Network identity and monotonically increasing generation from Android to the existing AWG backend. (Android lifecycle → Kotlin endpoint is implemented; Go/backend propagation remains open.)
- Add a narrowly scoped native request/response contract for binding a newly created socket to that exact Network. The Android endpoint now exposes the JNI-friendly duplicate-FD entry point; the Go/JNI callback path is still open.
- Verify that a bound socket's local source address belongs to the selected Network's LinkProperties.
- Fail closed on missing, stale, ambiguous, or unvalidated Network; do not substitute the process default.
- Test concurrent Wi-Fi/cellular availability, VPN-as-default, network loss during bind, and descriptor cleanup. Current static coverage verifies that Android closes only its duplicate; Go close-once and JNI failure-path tests are still required.

### Stage B — TCP flow forwarding
- Extend the existing gVisor stack with transparent TCP forwarding for explicitly eligible DIRECT flows.
- Bound active connections, pending handshakes, buffers, and idle lifetime.
- Preserve destination ports and IPv4/IPv6 behavior; reject unsupported fragments/extensions safely.
- Test SYN/SYN-ACK/ACK, retransmission, FIN, RST, half-close, timeout, cancellation, and socket-bind failure.
- Keep the production route adapter disabled until the packet-level tests pass.

### Stage C — UDP flow forwarding
- Add datagram-preserving UDP forwarding with bounded per-flow state and expiry.
- Test UDP and QUIC-sized datagrams, loss/reordering, IPv4/IPv6, fragmentation policy, and handover invalidation.
- Never route ambiguous shared-CDN attribution DIRECT.

### Stage D — DNS and end-to-end route proof
- Implement a DIRECT resolver bound to the same selected physical Network and generation.
- Associate DNS-derived IP attribution with resolver route and catalog/policy generation.
- Prove DIRECT packets and DNS leave through the same physical Network; prove AWG-selected traffic and DNS remain inside AWG.
- Test Wi-Fi → cellular → Wi-Fi, AWG restart, DNS failure, TCP/UDP, IPv4/IPv6, and real-device packet captures.

## Non-negotiable safety gate

Until all required stages and acceptance evidence pass, `kszApplyLiveDecision` must continue to apply AMNEZIA_WG for DIRECT candidates and report `DIRECT_FORWARDER_NOT_READY`. Do not mark country-aware split routing complete and do not describe Russian traffic as physically direct merely because GeoIP returns RU or the policy candidate says DIRECT.
