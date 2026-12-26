# ADR-0009: Keep the AWG DNS resolver pool minimal

- **Status:** Accepted
- **Date:** 2026-12-17
- **Owners:** KSZ maintainers
- **Related roadmap items:** 1 (TUN integration), 2 (DNS provider manager), 3 (resolver health/failover), 4 (DNS/IP leak protection)
- **Supersedes:** None
- **Superseded by:** None

## Context

The AWG DoH path currently carries four public resolver definitions (Cloudflare, Google Public DNS, Quad9, and AdGuard) in both the Go runtime and Kotlin metadata. The roadmap also lists additional providers and future DoT/DoQ transports. The current live path already has substantial correctness obligations: explicit literal bootstrap, TLS hostname verification, proof that the resolver TCP SYN traversed the AWG TUN, UDP and TCP DNS handling, bounded retries, a shared TTL cache, cancellation on underlay generation changes, and fail-closed behavior.

Expanding the provider catalog and exposing provider-specific controls adds duplicated endpoint metadata and policy surface without completing the core route, leak, and device acceptance work. The Kotlin manual-selection/health foundations are not wired to the native runtime and must not be presented as functioning user controls.

## Decision

1. Keep **Cloudflare DoH as the primary resolver** and **Google Public DNS DoH as the sole automatic fallback** in the live AWG resolver catalog.
2. Use deterministic order: primary first; try the backup only when the primary attempt fails or cannot be proven routed. Retain bounded per-provider timeout/cooldown and sticky healthy-provider behavior only as needed to avoid retrying a known-bad endpoint on every packet.
3. Remove Quad9 and AdGuard from the active runtime and mirrored Android catalog for now. Do not add further providers until the core DNS path passes route, packet-capture, and device acceptance.
4. Keep DNS transport to **DoH only**. Do not implement DoT or DoQ in this release scope.
5. Do not expose manual provider pinning, provider-specific profiles, or resolver catalog management in the user interface. The app chooses automatically.
6. Preserve ADR-0003 invariants without weakening them: DNS stays inside the selected route class; AWG DoH bootstrap remains explicit and non-recursive; TLS hostname verification and TUN-observed route proof remain mandatory; there is no plaintext or cross-route fallback; unsupported DNS paths remain explicitly outside the protection claim.
7. Preserve the existing UDP/53 and TCP/53 packet semantics, DNS response validation, positive/negative TTL cache, generation invalidation, bounded queues, and lifecycle cancellation. This decision reduces provider choice, not protocol correctness or leak protection.
8. Keep additional providers as future research only. Reintroducing one requires verified reachability on target networks, a reviewed endpoint/bootstrap definition, tests, and an ADR/roadmap update.

## Alternatives considered

1. **Keep four active providers and add more** — Rejected for the current release. It increases duplicated catalog, route-proof, test, and recovery surface before device acceptance.
2. **Use one resolver with no backup** — Rejected because a resolver outage or network-specific block would unnecessarily make DNS unavailable.
3. **Allow system DNS/plaintext fallback when DoH fails** — Rejected because it breaks the route and privacy boundary established by ADR-0003.
4. **Add DoT and DoQ alongside DoH** — Deferred. Multiple transports add protocol, bootstrap, routing, and lifecycle complexity without a demonstrated requirement.

## Consequences

### Positive
- One primary and one backup make provider selection deterministic and easier to test.
- Android metadata and AWG runtime carry only two endpoint definitions.
- No unsupported promise of manual provider selection or provider-specific DNS profiles.
- Engineering effort can focus on route proof, DNS correctness, handover, leak testing, and device acceptance.

### Trade-offs and limitations
- If both providers are blocked or unreachable on a particular network, AWG DNS fails closed and connectivity may degrade.
- Cloudflare and Google are not guaranteed to be reachable on every operator/network.
- This decision does not establish DNS leak freedom or complete device-wide DNS interception.
- The portable health-policy classes may remain as internal foundations, but are not user-facing provider controls and must not expand the active catalog by themselves.

## Verification and evidence

- Active runtime endpoint definitions: `scripts/awg/ksz_doh_proxy.go`.
- Mirrored Android catalog: `core/src/main/kotlin/com/kotestrategyz/core/DnsProviderCatalog.kt`.
- Runtime catalog/route-proof tests: `scripts/awg/ksz_doh_proxy_test.go`.
- Engine integration contract: `scripts/test_awg_doh_route_safety.py`.
- Existing DNS route and leak invariants remain governed by [ADR-0003](0003-route-consistent-dns-and-doh.md).
- CI and real-device packet-capture acceptance are required before claiming the simplified path is verified.

## Change history

- 2026-12-17 — Accepted a two-provider DoH-only release scope: Cloudflare primary, Google backup. No runtime completion is claimed by this ADR alone.
- 2026-12-17 — Implemented the reduced Go and Kotlin endpoint catalogs and updated failover/parity regression contracts in source commit `c7322ae44dc8abcf70c5bfd944269bea149d6adc`. CI and real-device validation remain pending.
- 2026-12-17 — Added explicit primary/backup ordering and a regression guard preventing Quad9/AdGuard from re-entering the active catalog in test commit `7bd486e67881393e33facff24fba10d5a738aa35`. The implementation review register is synchronized in the same documentation commit.

- 2026-12-26 — Extended the Android Engine integration contract in source commit `e26762514e91c544f8cd23fdeacd91511935fc22`: CI now requires the periodic AWG-bound provider probe to be lifecycle-wired, underlay-generation fenced, and to retain TLS hostname verification, redirect rejection, strict DoH response validation, and probe regression coverage. This is source-level evidence only; target Wi-Fi/cellular reachability and physical packet-capture acceptance remain open.
