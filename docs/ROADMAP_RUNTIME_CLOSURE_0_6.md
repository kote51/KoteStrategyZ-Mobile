# Runtime closure workstream: roadmap gaps 0–6

Branch: `feature/runtime-closure-0-6`
Base: `integration/roadmap-0-12-r8-off`
Status: implementation in progress. This document does not mark any runtime acceptance gate complete.

## Non-negotiable boundaries

- Preserve the existing AmneziaWG backend as the only Android VPN/TUN owner.
- Preserve the known-good MTProto relay path; changes must be isolated and regression-tested.
- Keep R8/minification/resource shrinking disabled in this workstream.
- Never route DNS or service traffic to the physical underlay as an implicit fallback.
- A policy unit test, source guard, CI build, or APK installation is not proof of packet-level routing or end-to-end service connectivity.
- Do not mark device-only acceptance complete without device logs and repeatable test evidence.

## Work items and acceptance gates

### A. DNS through the existing AWG TUN

Implementation note: the Android connect path validates configured DNS servers against peer AllowedIPs before establishing AWG. The pinned AWG Go TUN reader now intercepts UDP/53 only when the destination resolves to an active AllowedIPs peer, forwards it through an unprotected UDP socket (so Android routes it through the same VPN TUN), suppresses recursive interception by tracking the upstream socket tuple, and injects a synthesized response into the existing TUN with validated DNS ID/QR, IPv4/IPv6 and UDP checksums, MTU-aware TC truncation, bounded queue/workers, and teardown cancellation. TCP/53 remains transparently forwarded by the normal AWG peer packet path and is not terminated by the adapter. Go tests cover response packet construction/checksums/MTU handling. This is source+CI evidence, not proof of no physical-underlay leakage; device packet capture remains mandatory.

1. Validate packet ownership, bounded queue behavior, socket routing, response injection, write serialization, cancellation and backpressure in the existing AWG TUN owner (UDP path implemented; device verification pending).
2. Keep UDP DNS interception and TCP DNS transparent forwarding distinct; test IPv4 and IPv6, transaction IDs, response size/MTU, TCP fallback and fragmentation behavior.
3. Confirm adapter-created sockets are not protected and their destination is covered by the active AWG peer AllowedIPs; prove with packet capture that the sockets traverse the AWG peer and do not use physical underlay.
4. Feed real resolver probe outcomes into DnsResolverHealthController and implement deterministic provider failover (not yet wired to adapter outcomes).
5. Tests: Go packet tests, Android UDP/TCP integration tests, IPv4/IPv6 tests, timeout/cancellation tests, queue saturation/no-recursion tests, and device packet capture proving requests and responses remain inside AWG.

Acceptance: DNS queries succeed through AWG; AWG loss in FAIL_CLOSED blocks rather than leaks; captures show no DNS on the physical underlay.

### B. DNS leak protection

The native AWG TUN ingress now applies a fail-closed DNS/UDP decision: a query is intercepted only when its destination is covered by an active peer AllowedIPs route; the original packet is withheld from the peer queue; the adapter's unprotected upstream UDP socket is routed back through the same VPN TUN; queue saturation, resolver failure, invalid response, or adapter shutdown drops the query rather than using a physical fallback. TCP/53 remains on the ordinary AWG peer path and is dropped by that path when no AllowedIPs peer matches. Android connect also rejects profiles that exclude KSZ itself from the VPN, which would otherwise let adapter-created sockets bypass the TUN.

The portable DnsLeakProtectionPolicy class is still not called directly by the native Go boundary; native enforcement currently implements the required fail-closed behavior independently. This is source-level enforcement evidence, not proof of physical-underlay absence.

1. Add a native-to-Kotlin route-state/evidence bridge only if it can be done without creating a second VPN/TUN or blocking the TUN reader.
2. Default to FAIL_CLOSED for unknown, starting, stopping, unverified, queue-full, and resolver-failure states.
3. Cover startup, disconnect, handover, shutdown, IPv4, IPv6, UDP, and TCP.
4. Capture both VPN TUN and physical underlay on device; verify no port-53 DNS leaves the underlay during steady state, resolver timeout, AWG loss, and network handover.

Acceptance: automated packet-level tests and Xiaomi/second-device captures demonstrate that DNS queries either traverse the AWG peer or are blocked, with no port-53 packets on the physical underlay. Do not mark complete before captures exist.

### C. Live service routing

1. Connect PacketClassificationPipeline to the one existing packet path without introducing a second VpnService/TUN.
2. Bind stable flow keys to service decisions and publish only verified loopback engine endpoints.
3. Require engine RUNNING + successful local socket probe before publishing a route.
4. Handle unknown traffic through the verified safe default; unavailable or conflicting routes must never bypass AWG.
5. Add route revocation on engine stop, generation change, network handover, and app shutdown.

Acceptance: packet captures and per-flow logs show YouTube/Discord/Telegram/Instagram reach only their selected engine; unknown flows use safe default; no physical bypass.

### D. Split routing

1. Keep disabled until DNS leak enforcement and service-routing protocol coverage are proven. Current split routing remains disabled; do not enable it as a UI-only switch.
2. Implement per-app selection using Android VpnService.Builder.addAllowedApplication/disallowed application only if compatible with the existing AWG ownership model; do not create a second VPN service.
3. For per-destination split, use verified packet-level route publication inside the existing TUN owner.
4. Persist user choice and expose explicit Auto/manual state.
5. Test overlap, DNS bootstrap, IPv4/IPv6, QUIC/UDP, unknown traffic, and route teardown.

Acceptance: device-level packet capture proves each selected app/flow follows the configured route and no unselected traffic is accidentally captured or leaked.

### E. MTProto end-to-end

1. Preserve existing local listener, upstream transport order, socket binding, and circuit-breaker behavior unless a regression test justifies a change.
2. Report listener alive, client handshake accepted, upstream transport connected, Telegram resPQ verified, and sustained session health as distinct states.
3. Test Wi-Fi and cellular independently, then handover, IPv4/IPv6, server rotation, retry/circuit half-open, and 3-minute sustained traffic.
4. Record sent/received byte counters at 30/60/120/180 seconds and verify no reconnect loop.

Acceptance: successful Telegram client handshake and sustained bidirectional traffic through AWG on the target device and a second Android device. CI alone cannot satisfy this gate.

### F. Automatic recovery and Android lifecycle

Implementation note: the MTProto foreground service now rejects duplicate concurrent start intents with an atomic single-start gate, releases that gate in a finally block, and rejects new starts once destruction begins. This prevents duplicate relay listeners from being created by overlapping onStartCommand calls. This is a source/CI lifecycle safeguard; process-death, OEM doze, VPN revocation, and device-level restart acceptance remain open.

1. Exercise process death, service recreation, task removal, screen-off/doze, reboot, VPN revocation, network loss/handover, and native worker crash.
2. Ensure one recovery owner per component, bounded retries, one half-open attempt, cancellation on manual stop, and no duplicate workers.
3. Ensure native sockets, callbacks, foreground notifications, coroutines, and TUN resources are closed exactly once.
4. Persist only non-secret recovery state needed to resume; never persist transient "connected" claims as truth.
5. Add deterministic tests for each lifecycle transition and device scenarios for OEM background restrictions.

Acceptance: repeated lifecycle test matrix passes without orphan processes, duplicate TUN owners, stale green status, or unbounded retry loops.

## Current source baseline (known gaps, not completed features)

- Android's AWG GoBackend installs profile DNS servers with VpnService.Builder.addDnsServer and peer AllowedIPs with addRoute. KSZ validates before connection that every configured DNS server is covered by an AllowedIPs route, and fails closed if DNS is absent, malformed, or unrouted. This establishes the DNS path into the existing AWG TUN at configuration level.
- The AWG TUN hooks remain read-only observers; they do not intercept, rewrite, forward, or block DNS packets.
- Live packet-capture verification that DNS queries and replies traverse the AWG peer, and verification for apps using hard-coded external DNS destinations, remain required before claiming complete DNS leak protection.
- AwgBoundDohTransport binds to an explicit Android Network but is intentionally not called by a DNS interceptor.
- DnsLeakProtectionPolicy is portable policy and is not enforced by the live packet path.
- PacketClassificationPipeline and ServiceEngineRouteTable remain portable components; they are not yet invoked by the upstream packet loop.
- Separately, `scripts/prepare-native-routing.py` wires a DNS-answer cache and TCP destination dispatcher into the generated hev-socks5-tunnel loop. Verified worker endpoints are selected for classified TCP flows; unknown, ambiguous, expired, or unavailable routes use the shared SOCKS endpoint. UDP/QUIC sessions deliberately return the shared route and are not yet split to per-service workers. This is partial live TCP service routing, not full protocol coverage.
- ServiceRoutingPolicy has deterministic precedence tests; that is not live split routing.
- MTProto relay has a local health probe/watchdog and underlay callback; target-device sustained end-to-end validation remains outstanding.
- Service engine recovery is bounded in source; full Android lifecycle/OEM acceptance remains outstanding.

## Execution order

1. Complete and test the single-owner AWG packet adapter and DNS forwarding boundary.
2. Enforce leak policy at that boundary and prove no physical DNS escape.
3. Wire classification and verified service endpoint publication.
4. Enable split routing only after the previous gates pass.
5. Run MTProto sustained tests without destabilizing the known-good path.
6. Run the full Android lifecycle matrix and then build the next R8-off candidate.

No item is complete until its stated acceptance evidence is attached to the PR.
