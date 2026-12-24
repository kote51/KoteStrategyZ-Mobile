# ADR-0004: Treat physical network handover as a new network generation

- **Status:** Accepted
- **Date:** 2026-12-16
- **Owners:** KSZ maintainers
- **Related roadmap items:** 0 (AWG underlay handover), 1 (TUN integration), 4 (DNS/IP leak protection), 26 (country-aware and service-aware split routing), 27 (ADR adoption)
- **Supersedes:** None
- **Superseded by:** None

## Context

KSZ supports operation over changing Android physical networks, including Wi-Fi-to-mobile and mobile-to-Wi-Fi transitions. The physical Network supplies the underlay for DIRECT flows and may also change the underlay used by the active AWG tunnel. DNS servers, network-bound sockets, MTProto relay sessions, DNS-to-IP attribution, and route bindings can all become stale when Android replaces or loses a Network.

A callback from an older network or an asynchronous probe started before handover may complete after a newer network has become active. Without an explicit generation boundary, stale work can overwrite current state or reuse sockets on the wrong underlay.

## Decision

1. **Represent each accepted physical-network change as a monotonically increasing generation.** A generation changes when the validated active Network changes, is lost, or is replaced. Do not use a network name, SSID, interface label, or IP address alone as a stable identity.
2. **Validate before publishing.** A candidate Network is not eligible for DIRECT traffic until the required capabilities/link properties and connectivity validation have succeeded. Publish the selected Network and its generation atomically to consumers.
3. **Invalidate generation-scoped state.** On generation change, invalidate network-bound DIRECT sockets, resolver transports, DNS server snapshots, DNS-to-IP attribution, and flow bindings tied to the previous Network. Clear or revalidate MTProto upstream sessions and probes that depend on the old underlay.
4. **Reject stale asynchronous completions.** Every probe, reconnect, resolver operation, and callback that can mutate active state captures its starting generation. Its result may be committed only if that generation is still current and the candidate Network remains valid.
5. **Keep route classes separate during handover.** DIRECT traffic may use only sockets bound to the current validated physical Network. AWG-selected traffic remains on the existing AWG route; AWG underlay migration is coordinated through the backend's supported underlay-change mechanism. Do not create a second VPN/TUN or bypass AWG as a handover shortcut.
6. **Do not silently reclassify on network loss.** If the DIRECT Network is unavailable, suspend/fail the affected direct operation until a new Network is validated or policy is explicitly recomputed. Do not silently send DIRECT traffic through AWG, or AWG traffic through the physical network.
7. **Make transitions idempotent and serialized.** Duplicate Android callbacks for the same effective Network must not start duplicate handovers. A newer generation supersedes older pending work; teardown and replacement must not race.
8. **Handle IPv4 and IPv6 consistently.** Link-property and DNS changes apply to both families. Unsupported or unavailable address families must be represented explicitly rather than assumed healthy.

## Alternatives considered

1. **Keep using the previous Network until a new connection attempt succeeds** — Rejected as a general rule. The previous Network may already be lost or no longer route-bound; stale sockets can fail unpredictably or escape through a different default route.
2. **Use the process/system default network for DIRECT sockets** — Rejected. It can change independently and does not prove that the socket uses the selected physical Network.
3. **Allow old asynchronous probes to update the new state** — Rejected. Results from a previous underlay are not evidence about the current Network.
4. **Restart the entire VPN service for every handover** — Rejected as the default. The existing AWG backend has an underlay-change lifecycle; unnecessary service restarts add disruption and can race TUN ownership.

## Consequences

### Positive
- Network-bound resources have a clear lifetime.
- Stale probes and callbacks cannot legitimately overwrite newer network state.
- DIRECT, AWG, DNS, and MTProto components share one explicit handover boundary.
- Wi-Fi/mobile transitions become deterministic and testable.

### Trade-offs and limitations
- Consumers must carry generation identifiers and reject stale work.
- Handover may temporarily suspend DIRECT traffic while the new Network is being validated.
- Android callback ordering and transient capability changes require careful serialization and idempotence.
- A generation model does not itself prove packet routing or leak freedom.

## Verification and evidence

- `docs/TUN_AWG_PACKET_PATH_AUDIT.md` establishes the AWG TUN ownership and packet lifecycle boundary.
- `docs/COUNTRY_AWARE_SPLIT_ROUTING.md` requires DIRECT sockets to bind to the currently validated physical Network and identifies stale network bindings/loop prevention as open work.
- `docs/DNS_PACKET_PIPELINE_MILESTONE.md` and `docs/DNS_HEALTH_LEAK_POLICY_MILESTONE.md` describe DNS state and resolver health that must be invalidated or reset on network changes.
- `docs/adr/0001-single-android-vpn-tun-owner.md` remains the governing VPN/TUN ownership decision.
- Required acceptance: repeated Wi-Fi → mobile → Wi-Fi and reverse transitions, duplicate/lost callback simulation, stale probe completion, IPv4/IPv6 DNS refresh, DIRECT socket rebinding, AWG underlay migration, and MTProto session recovery on real devices with packet captures. This ADR does not claim handover acceptance is complete.

## Change history

- 2026-12-16 — Accepted network-generation and handover architecture. No runtime code was changed by this record.
