# ADR-0010: Treat external AWG profiles, split-routing lists, and WARP transports as untrusted inputs

- **Status:** Proposed
- **Date:** 2026-12-19
- **Owners:** KSZ maintainers
- **Related roadmap items:** 1 (TUN integration), 2–4 (DNS and leak protection), 9/26 (split routing), 14 (Security Center), 15 (Network Intelligence), 17 (Self-Diagnostics), 24–25 (release gates), 33 (Network Combiner)
- **Supersedes:** None
- **Superseded by:** None

## Context

The project is evaluating external sources for AmneziaWG configuration analysis/generation, service/domain/IP split-routing catalogs, and Cloudflare WARP/WireGuard/MASQUE profile generation. These sources differ in format, update cadence, provenance, license, privacy disclosures, and operational maturity. A syntactically valid profile or a published route list is not proof that its endpoints are safe, current, compatible, or reachable on a particular carrier.

The current KSZ route classifier and AWG TUN hook deliberately separate classification from enforcement (ADR-0002). DNS must remain within the selected route class (ADR-0003), and the existing AWG service remains the single Android VPN/TUN owner (ADR-0001). The current native classifier's DIRECT path is not a general transparent physical-network forwarder; this ADR must not be interpreted as permission to bypass those gates.

## Decision

This is a proposal only; it authorizes no runtime behavior.

1. **Treat all imported profiles and catalogs as untrusted data.** Parse with strict size, count, nesting, token, numeric-range, address-family, and time limits. Reject malformed, duplicate, ambiguous, unsupported, or over-limit entries. Never execute scripts or shell commands supplied by a source.
2. **Separate inspection from mutation.** The AWG analyzer is read-only by default and reports parsed values, compatibility, suspicious routes, DNS, MTU, endpoint, and obfuscation fields. A generator creates a new draft; it must not silently overwrite an existing profile or mutate a live tunnel.
3. **Preserve secrets.** Private keys, preshared keys, registration tokens, WARP device identifiers, and credentials must never enter logs, analytics, crash reports, remote diagnostics, or source-control fixtures. Redact before display/export; never upload an existing user profile to a third-party analyzer.
4. **Require provenance for route lists.** Each catalog snapshot needs source identity, retrieval time, version/revision, declared license, content hash, schema version, and optional signature/publisher identity. A hash proves integrity relative to a manifest, not publisher authenticity. Signed catalogs require a provisioned trust anchor and expiry/rollback policy.
5. **Validate route semantics before activation.** Reject private, loopback, link-local, multicast, unspecified, reserved, and local/CGNAT ranges unless an explicitly scoped LAN rule requires them. Detect default routes, broad prefixes, duplicates, overlaps, unexpected IPv6, excessive route counts, foreign CDN/cloud ASN contamination, and DNS answers that would widen the route set.
6. **Keep DIRECT, AMNEZIA_WG, and BLOCK enforcement behind ADR-0002 gates.** An imported list may produce candidate classification data only. It cannot activate direct forwarding or alter DNS routing until the corresponding enforcement and leak/loop/handover acceptance is complete.
7. **Use staged updates with last-known-good rollback.** Download to a bounded temporary snapshot, validate schema/hash/signature/freshness/route semantics, compare changes, then atomically publish. On any failure retain the previous verified snapshot and expose a non-secret reason. Never partially apply a catalog.
8. **Respect licenses and attribution.** Do not copy upstream code, generated data, branding, or bundled catalogs until the exact license and applicable upstream-data licenses are reviewed. Keep provenance notices and attribution with derived artifacts. A public URL or permissive-looking README is not a license grant.
9. **Keep WARP and MASQUE exploratory and isolated.** WARP-generated WireGuard/AWG profiles and MASQUE-over-HTTP/2/3 are candidate transports, not replacements for the current AWG/MTProto/DPI path. No dependency on an unofficial generator, mirror, bot, or endpoint; no automatic registration, credential exchange, or route activation without a separate security/privacy review and device acceptance.
10. **Measure per network and carrier.** Any transport or list candidate must be tested separately on Wi-Fi and mobile underlay, IPv4/IPv6, handover, DNS, and real application traffic. A remote status page or generator success response is not a connectivity acceptance result.

## Alternatives considered

- **Import ready-made lists/configs directly:** rejected; format validity and upstream claims do not establish safe route semantics, compatibility, or provenance.
- **Trust a remote generator as the runtime control plane:** rejected; it introduces availability, privacy, supply-chain, and endpoint risks.
- **Merge WARP/MASQUE into the existing AWG path immediately:** rejected; transport ownership, failure recovery, DNS routing, and Android VPN lifecycle are not yet proven.
- **Copy catalogs into KSZ and maintain them manually:** deferred; it creates stale data and attribution obligations. Prefer reproducible ingestion with a pinned source snapshot and validation.

## Consequences

The first deliverable is a read-only analyzer and source/license inventory, not a live configuration writer. A list manager may display and stage candidate catalogs, but activation remains disabled until publisher trust, freshness, rollback, route-count, DNS consistency, and device acceptance pass. A profile generator must validate AWG version/client compatibility and preserve the existing known-good profile unchanged. WARP/MASQUE prototypes must be feature-flagged and must not change the default route or interfere with the existing AWG, MTProto, or ByeDPI lifecycle.

## Acceptance gates

- This ADR remains Proposed until reviewed against implementation plans and tests. Acceptance of the ADR itself does not mean any feature is implemented.

## Change history

- 2026-12-19: Initial proposal based on review of the external profile, split-routing, WARP, and MASQUE references listed in ROADMAP section 33.
