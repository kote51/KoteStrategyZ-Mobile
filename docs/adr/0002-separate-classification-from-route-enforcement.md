# ADR-0002: Separate destination classification from route enforcement

- **Status:** Accepted
- **Date:** 2026-12-16
- **Owners:** KSZ maintainers
- **Related roadmap items:** 1 (TUN integration), 4 (DNS/IP leak protection), 26 (country-aware and service-aware split routing), 27 (ADR adoption)
- **Supersedes:** None
- **Superseded by:** None

## Context

KSZ is implementing country-aware and service-aware split routing inside the existing AmneziaWG-owned TUN path. The intended policy is:

- Russian destinations selected for direct access use the currently validated physical Android Network.
- Foreign or explicitly restricted destinations use the existing AmneziaWG path.
- User and service overrides may refine the default classification.
- Unknown or ambiguous destinations use an explicit safe default; the current privacy-oriented default is AmneziaWG.

The repository contains portable GeoIP/GeoSite classification, DNS-to-IP attribution, a pure route-precedence policy, and a native Go flow-classifier hook in the AWG TUN reader. The Android controller now hands a stored catalog to the live classifier through the generated GoBackend/JNI bridge only after the repository returns a publisher-signature-verified snapshot; a missing trust anchor or verified snapshot leaves the classifier without an active catalog. A production publisher key and a complete authenticated catalog update/freshness workflow are still outstanding. Native decisions remain observational: the TUN hook records both the candidate and the applied route, while the safety adapter deliberately maps DIRECT and BLOCK candidates back to the existing AWG path until their forwarding/enforcement adapters exist. Physical-network direct forwarding and live DIRECT/BLOCK enforcement are not implemented. DNS interception also has a distinct implementation boundary and must remain route-consistent.

A classification result is evidence about a destination; it is not itself a packet-routing operation. Treating these as one operation would risk silently dropping packets, sending direct traffic into AWG, bypassing the tunnel for restricted destinations, or creating routing loops.

## Decision

The project adopts the following architecture:

1. **Keep classification pure and explicit.** GeoIP/GeoSite, DNS attribution, app identity, and user/service overrides produce a structured classification result with provenance, confidence/ambiguity, catalog version, and a stable reason. Classification must not open sockets or mutate packet routes.
2. **Apply deterministic policy separately.** Route policy consumes the classification plus explicit user settings and returns one of DIRECT, AMNEZIA_WG, or BLOCK, together with the matched rule and reason. Precedence is: explicit user override > service override > GeoSite tag override > country policy > configured unknown-destination default.
3. **Use country as destination evidence, not app identity.** App/package classification and destination classification remain independent. A Russian app can contact foreign/restricted endpoints; a foreign app can contact Russian endpoints. Mixed apps require per-flow destination decisions, not package-wide VPN exclusions.
4. **Enforce at the existing AWG TUN boundary.** The active AWG packet loop remains the sole VPN/TUN owner under ADR-0001. The route-enforcement adapter must consume the policy decision before ordinary AWG peer lookup and preserve packet ownership, ordering, MTU, cancellation, and backpressure.
5. **DIRECT means the validated physical Network.** Direct forwarding must use an explicitly selected, currently validated Android Network and its network-bound sockets. It must not be implemented by simply skipping AWG peer lookup or by sending a packet to an arbitrary process/system socket. Network-generation changes invalidate stale direct sockets and flow bindings.
6. **AMNEZIA_WG means the existing AWG route.** VPN-selected packets remain on the existing AWG forwarding path. They must not be re-injected into the physical network.
7. **DNS follows the same route class.** DIRECT destinations use a resolver bound to the selected physical Network; AMNEZIA_WG destinations use a resolver transport proven to traverse AWG. Resolver fallback must remain within the selected route class unless the user explicitly changes policy. DNS classification/observation alone is not proof of leak protection.
8. **Fail safely and expose uncertainty.** Invalid, stale, unavailable, or ambiguous catalog evidence must not be silently treated as a verified Russian destination. Apply the configured unknown policy (default AMNEZIA_WG) and retain a bounded, privacy-safe reason for diagnostics. A BLOCK result is permitted only when an explicit rule requires it.
9. **Catalogs are data, not executable policy.** GeoIP/GeoSite inputs require source/license review, size and parser bounds, integrity/version metadata, freshness handling, and last-known-good rollback. No runtime network fetch or catalog update may block the packet loop.

## Alternatives considered

1. **Classification directly changes packet routing** — Rejected. It couples catalog/parser behavior to socket and packet lifecycle, makes testing harder, and obscures the difference between a match and an enforced route.
2. **Use Android package allow/disallow lists as the entire split-routing solution** — Rejected for mixed apps. Android VPN package rules apply to the whole app and cannot select individual destinations within it.
3. **Treat every Russian app as DIRECT** — Rejected. App origin does not determine the country or policy of every destination contacted by that app.
4. **Skip AWG peer lookup for DIRECT packets and let the OS handle them** — Rejected. The TUN packet is not automatically delivered to the physical network; a validated physical-network forwarding adapter is required.
5. **Default unknown destinations to DIRECT** — Rejected as the default privacy posture. It can leak traffic when catalog or DNS attribution is missing. A future explicit reachability-first mode may allow this with clear disclosure.

## Consequences

### Positive
- Classification can be tested independently from packet forwarding.
- The route decision is deterministic and explainable.
- Russian direct traffic and foreign/restricted AWG traffic have explicit, testable network boundaries.
- DNS policy can be checked against the same route decision.
- Catalog updates cannot directly mutate active packet-routing state.

### Trade-offs and limitations
- A complete implementation requires a physical-network forwarding adapter, per-flow state, network-bound sockets, lifecycle handling, and loop prevention.
- DNS-to-IP attribution is imperfect for app-owned DoH/DoT, ECH, hard-coded IPs, shared CDNs, and destinations without observed DNS answers. Such flows must remain explicitly uncertain.
- IPv4 and IPv6 require equivalent classification and forwarding behavior; partial-family support must not be presented as complete.
- Android may still expose system VPN state to apps; direct destination routing does not make an app invisible to Android's VPN APIs.
- The current native classifier is observational. This ADR does not claim that DIRECT or AMNEZIA_WG route enforcement is complete.

## Verification required before marking implementation complete

- Unit tests for policy precedence, unknown/ambiguous results, overrides, and catalog version changes.
- Packet-level tests proving DIRECT packets leave through the selected physical Network and AMNEZIA_WG packets remain inside AWG.
- Loop-prevention and stale-flow tests across Wi-Fi/mobile handover, physical-network loss, AWG restart, and shutdown.
- DNS leak tests for UDP/TCP DNS, DoH, IPv4/IPv6, startup, resolver failure, and handover.
- Real-device packet captures on Wi-Fi and cellular, with explicit confirmation of route and resolver paths.
- Regression tests showing ordinary AWG peer routing remains unchanged for VPN-selected traffic.

## Evidence and implementation status

- `docs/COUNTRY_AWARE_SPLIT_ROUTING.md` records the intended behavior, current portable classifier/policy foundations, and the explicit gap between classification and live route enforcement.
- `docs/DIRECT_FORWARDER_IMPLEMENTATION_PLAN.md` records the verified gVisor/TUN baseline, the missing Android physical-network socket-binding bridge, staged TCP/UDP forwarding work, and mandatory acceptance gates.
- `docs/DNS_PACKET_PIPELINE_MILESTONE.md` documents the current UDP/53 DoH interception boundary and the still-missing TCP/53 termination and device acceptance.
- `docs/DNS_HEALTH_LEAK_POLICY_MILESTONE.md` states that health and leak policies are portable foundations and are not yet enforced from the AWG TUN packet loop.
- `docs/adr/0001-single-android-vpn-tun-owner.md` establishes the single TUN-owner constraint.
- Accepted by the KSZ maintainer on 2026-12-16. This records the architecture decision only; it does not claim that runtime route enforcement, physical-network forwarding, or DNS leak protection are implemented. No runtime code is changed by this ADR.

## Change history

- 2026-12-16 — Initial proposal documenting the separation between classification and live route enforcement.
- 2026-12-16 — Accepted by the KSZ maintainer; the decision and verification requirements are now normative for implementation.
