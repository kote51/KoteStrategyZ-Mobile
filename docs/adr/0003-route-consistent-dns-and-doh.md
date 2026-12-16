# ADR-0003: Keep DNS and DoH inside the selected route class

- **Status:** Accepted
- **Date:** 2026-12-16
- **Owners:** KSZ maintainers
- **Related roadmap items:** 1 (TUN integration), 4 (DNS/IP leak protection), 26 (country-aware and service-aware split routing), 27 (ADR adoption)
- **Supersedes:** None
- **Superseded by:** None

## Context

KSZ has two distinct destination route classes: DIRECT through the currently validated physical Android Network, and AMNEZIA_WG through the existing AmneziaWG-owned TUN. ADR-0002 requires DNS to follow the same route class as the destination. A resolver's configured address or a successful DNS response is not proof of the network path used by its socket.

The repository contains a UDP/53-to-DoH interception path in the pinned AWG packet loop, using literal IPv4 bootstrap addresses, TLS hostname verification, and an AWG AllowedIPs route check. It injects validated responses back into the TUN. The implementation is not equivalent to complete device-wide DNS interception: TCP/53, arbitrary app-owned DoH/DoT, some fragmented packets, and real-device leak acceptance have separate limitations. The portable DNS health and leak policies are not, by themselves, live packet enforcement.

A DoH connection also has a bootstrap dependency: resolving the DoH hostname through the resolver being bootstrapped can recurse or escape through Android's default resolver. DNS transport must therefore have an explicit bootstrap and route-binding contract.

## Decision

1. **DNS inherits the originating flow's route decision.** DIRECT queries use a resolver transport bound to the same currently validated physical Android Network. AMNEZIA_WG queries use a resolver transport whose socket is explicitly bound to, and verified as traversing, the active AWG path. Do not infer the route from the resolver IP alone.
2. **No silent cross-class fallback.** If the selected resolver or route is unavailable, do not silently retry a DIRECT query through AWG or an AWG query through the physical underlay. Apply the configured fail-closed/degraded behavior and expose a stable reason. A user-visible policy change is required to change the route class.
3. **DoH bootstrap is explicit and non-recursive.** The bootstrap must use a bounded, reviewed set of literal endpoint addresses or an independently trusted bootstrap mechanism. It must not depend on the DoH resolver hostname being resolved by that same DoH transport. TLS certificate and hostname verification remain mandatory; bootstrap addresses do not replace endpoint identity verification.
4. **AWG DoH must prove tunnel routing.** Bind the transport to the active AWG network where supported and verify that the endpoint is covered by the active AWG route/AllowedIPs configuration before sending. If the route cannot be proven, fail closed rather than using the system resolver or physical network as an implicit fallback.
5. **DNS attribution is scoped and expiring.** Associate each accepted A/AAAA answer with its originating query/flow, route class, network generation, resolver-policy/catalog generation, and TTL. Expire or invalidate the association on TTL, network handover, policy/catalog change, resolver change, and tunnel lifecycle changes.
6. **Preserve protocol semantics.** UDP and TCP DNS are distinct transports. TCP/53 requires a real bounded TCP termination/forwarding implementation or an equivalent packet-stack facility; DNS payloads must not be treated as standalone TCP datagrams. Fragment handling must be explicit, bounded, and must not split one datagram/stream across handlers.
7. **Do not overstate coverage.** System DNS interception does not cover app-owned DoH/DoT, hard-coded resolver protocols, encrypted DNS, or every fragmented packet. Unknown or unobservable DNS paths remain uncertain and must follow the explicit safe policy.

## Alternatives considered

1. **Use Android's default/system resolver for every query** — Rejected as the universal design. Its selected underlay can differ from the destination's route class and can change during handover.
2. **Allow resolver fallback across DIRECT and AWG** — Rejected. It can disclose DNS metadata on the wrong network and makes route guarantees unverifiable.
3. **Resolve the DoH endpoint through the same DoH client** — Rejected. This creates a bootstrap recursion/dependency cycle.
4. **Treat UDP/53 interception as complete DNS protection** — Rejected. TCP/53, fragments, app-owned DoH/DoT, and device-level route evidence require separate handling and acceptance.

## Consequences

### Positive
- DNS routing has the same explicit policy boundary as packet routing.
- Bootstrap recursion and accidental resolver escape are addressed as first-class failure modes.
- DNS-derived destination attribution can be invalidated when its network or policy context changes.
- Resolver failure is visible rather than silently changing the privacy boundary.

### Trade-offs and limitations
- Strict route consistency can reduce reachability when a selected resolver or route is unavailable.
- The implementation needs explicit socket binding and verifiable route evidence for both physical Network and AWG transports.
- DNS coverage cannot be claimed for encrypted app-owned DNS or protocols KSZ does not intercept.
- IPv4/IPv6, UDP/TCP, fragments, startup, tunnel loss, handover, and shutdown require separate tests.

## Verification and evidence

- `docs/DNS_PACKET_PIPELINE_MILESTONE.md` records the UDP/53 DoH interception path, bootstrap behavior, packet handling, and remaining TCP/fragment/device limitations.
- `docs/DNS_HEALTH_LEAK_POLICY_MILESTONE.md` records portable resolver-health and fail-open/fail-closed policy foundations and explicitly states that they are not yet live TUN enforcement.
- `docs/TUN_AWG_PACKET_PATH_AUDIT.md` records the single AWG TUN owner, read-only DNS observer history, DNS route guard, and DoH worker shutdown ordering.
- `docs/COUNTRY_AWARE_SPLIT_ROUTING.md` defines DIRECT DNS on the current physical Network and VPN DNS inside AWG, with no cross-class fallback.
- Remaining acceptance: packet-capture proof of resolver paths for IPv4/IPv6, UDP/TCP, Wi-Fi/cellular, tunnel loss, handover, startup and shutdown on real Android devices. This ADR does not claim DNS leak protection is complete.

## Change history

- 2026-12-16 — Accepted route-consistent DNS/DoH architecture and explicit bootstrap/fallback constraints. No runtime code was changed by this record.
