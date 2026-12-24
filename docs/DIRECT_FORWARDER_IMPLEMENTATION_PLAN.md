# DIRECT physical-network forwarder — implementation plan

- **Status:** Stage A partial — Android lifecycle now publishes a validated physical Network identity and generation into Go. The Go-to-Kotlin JNI callback is registered from the Java-owned classloader and exposes a Go entry point that calls Kotlin bindSocketFd() on an attached JNI thread. The Kotlin endpoint duplicates and closes only its copy of the caller FD. The Go helper deliberately retains original-FD ownership; a real DIRECT-flow call site with close-once cleanup, post-connect source verification, and device acceptance remains open. No DIRECT packet forwarding is enabled.
- **Date:** 2026-12-16
- **Related decisions:** ADR-0001, ADR-0002, ADR-0003

## Verified repository baseline

- The existing AmneziaWG engine is the sole Android VPN/TUN owner.
- `scripts/awg/ksz_live_classifier.go` classifies packets in the AWG TUN reader, but `kszApplyLiveDecision` deliberately maps DIRECT and BLOCK candidates back to AMNEZIA_WG.
- `scripts/awg/ksz_tcp_dns_proxy.go` already embeds gVisor's TCP/IP stack, a channel link endpoint, packet injection, and a TCP listener. Its scope is TCP/53 termination for DNS-over-HTTPS, not general-purpose flow forwarding.
- `android-adapter/.../MtProtoPhysicalNetworkRoute.kt` demonstrates validation and socket binding for ordinary Kotlin MTProto sockets. It is not a raw-IP TUN packet forwarder and is not currently connected to the AWG Go packet loop.
- The existing underlay JNI bridge reports network changes and refreshes AWG's own UDP sockets. A separate Go-to-Kotlin callback now exists for future DIRECT flow sockets; it is not called by the AWG peer bind and no production DIRECT flow is enabled.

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
- A static lifecycle contract test is wired into Android Engine CI. After GoBackend obtains its native tunnel handle, the controller republishes the selected Network with a fresh generation; subsequent changes and clears are propagated into a per-tunnel Go selection registry.
- The prepare-engine step compiles the public Kotlin binder inside `:awg-tunnel`, avoiding a reverse dependency from the library into `:app`. The patched Go JNI facade registers the Kotlin binder class as a global reference from the Android classloader. Go's `awgBindPhysicalSocket(handle, fd)` calls a C JNI trampoline, attaches the calling goroutine's native thread when required, invokes Kotlin `bindSocketFd(fd, networkId, generation)`, clears Java exceptions into a non-zero status, and detaches threads it attached. The callback is fail-closed when registration, selection, generation, or FD is missing. This is a callable bridge contract, not yet a production DIRECT-flow call site.

### Stage A — socket-binding bridge — remaining acceptance gates
- Publish the selected physical Network identity and monotonically increasing generation from Android into the per-tunnel Go selection registry. (Implemented in the generated-engine patch; still requires generated-source CI and device verification.)
- Add a narrowly scoped native request/response contract for binding a newly created socket to that exact Network. The Go-to-C-JNI-to-Kotlin callback and Go entry point now exist; wiring that entry point into a real DIRECT TCP/UDP socket creation path remains open.
- Verify that a bound socket's local source address belongs to the exact captured Network's LinkProperties and generation; do not read a newer selection for post-connect verification.
- Snapshot the selected Network ID/generation before socket creation, pass that immutable pair through pre-connect bind and post-connect source verification, and reject/close if a handover occurs between those stages. A regression test now covers the stale-generation rejection.
- Fail closed on missing, stale, ambiguous, or unvalidated Network; do not substitute the process default.
- Test concurrent Wi-Fi/cellular availability, VPN-as-default, network loss during bind, and descriptor cleanup. Static coverage checks callback registration/thread attach/exception containment and Android duplicate-only ownership. Go caller close-once, JNI runtime failure injection, post-connect getsockname verification, and real-device acceptance remain required.

### Stage B — TCP flow forwarding

Progress (2026-12-17):
- Added `kszDirectTCPFlowRegistry`, a bounded (maximum 128) ownership registry for future DIRECT TCP relay connections. Flow identity is the original source/destination address+port tuple; each entry is pinned to the immutable physical Network generation captured by its dial operation.
- Registry lookups reject generation mismatches. Underlay generation changes remove and close stale sockets and invoke per-flow cancellation; explicit removal and registry shutdown also close each owned socket exactly once.
- Duplicate tuples, invalid endpoints/generations, closed registries, and capacity exhaustion are rejected fail-closed. Rejected duplicate/over-capacity connections are closed because ownership is transferred at registration attempt.
- Unit tests cover generation pinning, stale-generation invalidation, exactly-once cancellation/close, duplicate and capacity rejection, and shutdown idempotence.
- This is a tested lifecycle primitive only. It is not yet connected to `tcp.Forwarder`, does not relay application bytes, and does not change `kszApplyLiveDecision`; DIRECT remains disabled.
- Before a TCP forwarder accepts a flow, exclude the AWG-owned DoH transport endpoints using `kszIsInternalDNSForwardingExempt(destination, port)`. The current conservative rule reserves only the exact configured bootstrap IPs on TCP/443; because resolver IPs may be shared, unrelated connections to those same endpoints also remain on AWG rather than being guessed as DIRECT.
- Keep the exemption separate from ordinary user DNS classification: it protects KSZ's own resolver transport and must not bypass DNS interception or route-consistency checks for client DNS queries.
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
