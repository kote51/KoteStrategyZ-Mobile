# ADR-0001: Keep a single Android VPN/TUN owner

- **Status:** Accepted
- **Date:** 2026-12-16
- **Owners:** KSZ maintainers
- **Related roadmap items:** 1 (TUN integration), 4 (DNS/IP leak protection), 26 (country-aware and service-aware split routing)
- **Supersedes:** None
- **Superseded by:** None

## Context

KSZ integrates AmneziaWG and a separate ByeDPI/hev-based VPN engine. Android VPN services establish TUN interfaces with distinct lifecycle and packet-processing ownership. Running both as competing VPN services would create ambiguous ownership and routing/lifecycle behavior.

The source audit in docs/TUN_AWG_PACKET_PATH_AUDIT.md identifies the active AmneziaWG backend as the owner of the established TUN file descriptor and native packet loop. The controller stops ByeDPI and waits for teardown before starting AWG. The ByeDPI/hev packet loop is separate and is not the AWG packet loop.

## Decision

- Keep exactly one active Android VPN/TUN owner for the combined AWG path: the existing AmneziaWG backend.
- Do not start a second concurrent VpnService or create a second TUN interface to attach packet inspection, DNS interception, or routing features.
- Integrate compatible packet inspection, classification, DNS handling, and route-policy hooks within the existing AWG-owned TUN path, preserving upstream packet ownership and semantics.
- Treat ByeDPI as a separate, mutually exclusive VPN mode. Stop it and complete teardown before starting AWG; do not assume its independent hev/SOCKS loop can be attached to the AWG descriptor.
- Any proposed change to this topology requires a new ADR that supersedes this one and includes lifecycle, routing, concurrency, and leak-safety evidence.

## Alternatives considered

1. **Run AWG and ByeDPI as simultaneous Android VPN services** — Rejected. It creates competing TUN ownership and is not supported by the current controller/backend architecture.
2. **Create a second TUN and bridge it to AWG** — Rejected for the current design. It adds another packet boundary, routing state, lifecycle, and failure modes without a demonstrated need.
3. **Attach features to the existing AWG TUN packet loop** — Accepted. It preserves the established VPN owner and provides identified packet-boundary hooks, subject to packet-buffer, ordering, concurrency, MTU, cancellation, and upstream-regression constraints.

## Consequences

### Positive
- One clear owner controls TUN establishment, packet I/O, and shutdown.
- DNS and classification work can be integrated without introducing a competing Android VPN service.
- Wi-Fi/mobile handover and shutdown behavior have one primary VPN lifecycle to coordinate.

### Trade-offs and limitations
- Features that only exist in the independent ByeDPI/hev loop cannot be assumed to run inside AWG; they need explicit compatible integration or remain mutually exclusive.
- Hooks in the native AWG loop must preserve packet order, buffer lifetime, peer selection, MTU behavior, concurrency, and cancellation.
- A single TUN owner does not itself prove DNS/IP leak freedom or correct route enforcement. Packet captures and real-device acceptance remain required.
- This decision does not claim that all planned DNS, GeoIP/GeoSite, or direct-routing behavior is implemented.

## Verification and evidence

- docs/TUN_AWG_PACKET_PATH_AUDIT.md documents the Android VPN ownership boundary, TUN file-descriptor handoff, AWG Go packet loop, and separate ByeDPI/hev path.
- The audit identifies device/send.go:RoutineReadFromTUN() and device/receive.go as packet-boundary locations in the pinned AWG engine.
- The audit records a read-only DNS observer and native flow-classifier hook, while explicitly noting that observation/classification is not equivalent to route enforcement or leak protection.
- Remaining verification: generated-engine CI for each relevant change, regression tests, and real-device packet captures on Wi-Fi/mobile networks, including handover and shutdown.

## Change history

- 2026-12-16 — Initial ADR created from the existing TUN/AWG packet-path audit. No runtime code was changed by this record.
