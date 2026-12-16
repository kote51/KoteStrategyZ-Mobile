# KSZ country-aware and service-aware split-routing plan

Status: implementation in progress. A portable GeoIP/GeoSite matching core now exists; binary dataset ingestion, signed/versioned catalog delivery, TUN integration, and live route enforcement are not yet implemented.

## Country-aware and service-aware split routing

Target behavior: **Russian apps and Russian destinations use the physical network directly; foreign apps/services and destinations restricted on the Russian network use AmneziaWG.** This is a routing policy, not a promise that an app cannot detect Android's system-level active VPN.

- [ ] Define explicit route classes: DIRECT_RU, VPN_FOREIGN, VPN_RESTRICTED, USER_OVERRIDE, and UNKNOWN.
- [ ] Add a package catalog for known Russian and foreign apps, keyed by Android package name and app-signature identity where available; do not classify by display name alone.
- [~] Add a separately versioned destination catalog for verified domains/CIDRs, with source, update time, expiry, integrity validation, and rollback to the last-known-good snapshot. The portable `GeoCountryClassifier` now matches IPv4/IPv6 CIDRs by longest prefix and GeoSite FULL/DOMAIN/KEYWORD rules with source provenance and unknown-state handling; binary dataset decoders, catalog persistence/update/expiry, and rollback remain pending.
- [ ] Keep app classification and destination classification separate: a Russian app may contact foreign/restricted endpoints, and a foreign app may use Russian endpoints.
- [ ] Implement deterministic precedence: explicit per-app user override; explicit destination rule; verified per-app class; safe default. Log the selected rule ID and reason without collecting browsing history.
- [ ] Provide per-app DIRECT / VPN / AUTO controls. On Android, package-level allow/disallow rules apply to the whole app; document this limitation in the UI.
- [ ] For mixed apps, route individual connections by destination only after the existing AWG TUN packet path is integrated. Do not claim domain-level split routing from package exclusions alone.
- [ ] Build destination classification with DNS/IP association and bounded TTL-aware caches; account for shared CDNs, IP reuse, IPv4/IPv6, DNS-over-HTTPS, encrypted ClientHello/ECH, QUIC, and applications with hard-coded IPs. Unknown or ambiguous destinations must follow the configured safe default.
- [ ] Bind DIRECT flows to the currently validated physical Android Network; bind VPN flows to the existing AWG path. Prevent loops, cross-route socket reuse, and stale network bindings after handover.
- [ ] Enforce DNS route consistency: DNS for a DIRECT flow must not silently escape through AWG, and DNS for a VPN flow must not leak to the physical network. Preserve IPv4/IPv6 parity.
- [ ] Add a visible per-app/per-flow route inspector showing DIRECT, AWG, UNKNOWN, and the decision reason; do not expose full browsing history by default.
- [ ] Add fail-safe modes: prefer privacy (unknown -> VPN) or prefer reachability (unknown -> DIRECT), clearly disclose the trade-off, and never silently change the user's choice.
- [ ] Add route conflict detection, bounded policy updates, offline operation using the last-known-good catalog, and rollback if a new ruleset causes connectivity regressions.
- [ ] Test representative Russian apps, foreign apps, restricted services, mixed-domain apps, IPv4/IPv6, Wi-Fi/mobile handover, tunnel loss, DNS leaks, and app restart. Unit tests and green CI are not real-device acceptance.
- [ ] Keep the distinction explicit: direct-routed apps may still detect the Android VPN transport/system state. Do not spoof Android APIs or claim VPN invisibility.
- [ ] Future compatibility investigation: SOCKS5, HTTP CONNECT, and additional MTProxy transport options over AmneziaWG.
- [ ] Keep any third-party service credentials isolated, securely stored, and out of logs.


## Implementation boundary

- Android package-level VPN allow/disallow applies to the whole app; it cannot route only some domains from that app.
- Per-destination routing requires classification in the existing AmneziaWG TUN path, which remains a separate integration task.
- Unknown destinations must follow an explicit user-selected safe default.
- Android may continue to report the system VPN transport to apps; KSZ does not spoof platform APIs or promise VPN invisibility.


## GeoIP/GeoSite classifier foundation

Implemented in `core/src/main/kotlin/com/kotestrategyz/core/GeoCountryClassifier.kt`:

- GeoIP: IPv4 and IPv6 CIDR matching, longest-prefix selection, country code and matched CIDR output.
- GeoSite: FULL, DOMAIN (label-boundary suffix), and KEYWORD matching; IDN normalization; multiple category tags.
- IP-derived country takes precedence over a GeoSite country hint when both are available.
- Invalid country codes, CIDRs, domains, tags, digests, and oversized catalogs are rejected. No hostname DNS lookup is performed. Unmatched destinations remain UNKNOWN.
- Records retain source IDs and priority for provenance and deterministic conflict handling.

Not yet implemented: native V2Fly/v2ray `geoip.dat` / `geosite.dat` protobuf ingestion, MaxMind MMDB ingestion, catalog signature/update/expiry/rollback pipeline, DNS-to-IP association with TTL, cache invalidation on network generation, and connection-level routing in the AWG TUN packet path. This classifier alone does not change routes or prove country accuracy; production datasets require explicit source/license review and freshness verification.
