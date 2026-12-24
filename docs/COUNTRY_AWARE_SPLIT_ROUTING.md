# KSZ country-aware and service-aware split-routing plan

Status: implementation in progress. Portable Kotlin GeoIP/GeoSite matching, bounded V2Fly/v2ray protobuf ingestion, DNS-to-IP attribution, and a pure route-precedence policy are tested. A native Go flow classifier is now invoked directly by the existing AWG TUN reader before peer lookup; it parses IPv4/IPv6 TCP/UDP, learns A/AAAA answers from validated DoH responses into a bounded TTL cache, and supports GeoIP-prefix/GeoSite matching once a verified catalog is supplied. The native catalog feed is not yet connected to the Kotlin decoder, production-catalog validation and signed/versioned delivery remain pending, and native decisions are observational only. Physical-network direct forwarding and live route enforcement are not implemented.

## Country-aware and service-aware split routing

Target behavior: **Russian apps and Russian destinations use the physical network directly; foreign apps/services and destinations restricted on the Russian network use AmneziaWG.** This is a routing policy, not a promise that an app cannot detect Android's system-level active VPN.

- [~] Define explicit route outcomes and precedence. `DestinationRoutePolicy` now returns DIRECT, AMNEZIA_WG, or BLOCK with a reason; the default for unknown destinations is AMNEZIA_WG. Separate DIRECT_RU/VPN_FOREIGN/VPN_RESTRICTED UI states and live route application remain pending.
- [ ] Add a package catalog for known Russian and foreign apps, keyed by Android package name and app-signature identity where available; do not classify by display name alone.
- [~] Add a separately versioned destination catalog for verified domains/CIDRs, with source, update time, expiry, integrity validation, and rollback to the last-known-good snapshot. `GeoCountryClassifier` matches IPv4/IPv6 CIDRs by longest prefix and GeoSite FULL/DOMAIN/KEYWORD/REGEX rules; `V2FlyGeoCatalogDecoder` reads V2Fly/v2ray protobuf `geoip.dat` and `geosite.dat`, retaining typed attributes and a combined SHA-256 digest. Catalog persistence/update/expiry, signature verification, and rollback remain pending.
- [ ] Keep app classification and destination classification separate: a Russian app may contact foreign/restricted endpoints, and a foreign app may use Russian endpoints.
- [~] Implement deterministic precedence: user override > service override > GeoSite tag override > explicit country override/default country policy > unknown safe default. The portable policy returns a structured reason and matched classification metadata; per-app/package identity rules, destination-rule IDs, privacy-safe event logging, and native enforcement remain pending.
- [ ] Provide per-app DIRECT / VPN / AUTO controls. On Android, package-level allow/disallow rules apply to the whole app; document this limitation in the UI.
- [ ] For mixed apps, route individual connections by destination only after the existing AWG TUN packet path is integrated. Do not claim domain-level split routing from package exclusions alone.
- [~] Build destination classification with DNS/IP association and bounded TTL-aware caches; account for shared CDNs, IP reuse, IPv4/IPv6, DNS-over-HTTPS, encrypted ClientHello/ECH, QUIC, and applications with hard-coded IPs. The portable `PacketClassificationPipeline` now combines DNS A/AAAA answer observations, its bounded TTL/network-generation address registry, GeoIP/GeoSite matching for later IP-only flows (including QUIC flows whose hostname came from DNS), and an optional structured route decision from `DestinationRoutePolicy`. This is still a Kotlin portable component, not a live TUN hook. App-owned DoH/DoT, ECH/QUIC uncertainty without DNS attribution, hard-coded IPs, shared-CDN ambiguity, and safe-default route enforcement remain pending.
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
- Per-destination routing requires classification and a forwarding adapter in the existing AmneziaWG TUN path, which remain separate integration tasks. A Kotlin route decision is not a route change; packets without an AWG peer are dropped, not automatically sent through the physical network.
- Unknown destinations must follow an explicit user-selected safe default.
- Android may continue to report the system VPN transport to apps; KSZ does not spoof platform APIs or promise VPN invisibility.


## GeoIP/GeoSite classifier foundation

Implemented in `core/src/main/kotlin/com/kotestrategyz/core/GeoCountryClassifier.kt`:

- GeoIP: IPv4 and IPv6 CIDR matching, longest-prefix selection, country code and matched CIDR output.
- GeoSite: FULL, DOMAIN (label-boundary suffix), and KEYWORD matching; IDN normalization; multiple category tags.
- IP-derived country takes precedence over a GeoSite country hint when both are available.
- Invalid country codes, CIDRs, domains, tags, digests, and oversized catalogs are rejected. No hostname DNS lookup is performed. Unmatched destinations remain UNKNOWN.
- Records retain source IDs and priority for provenance and deterministic conflict handling.

V2Fly/v2ray `geoip.dat` / `geosite.dat` protobuf ingestion is now implemented in `V2FlyGeoCatalogDecoder`, including all four GeoSite rule types (Plain/Regex/RootDomain/Full), preservation of typed rule attributes, strict UTF-8/protobuf bounds, and a combined SHA-256 digest. Regex matching uses RE2J to avoid catastrophic backtracking. MaxMind MMDB ingestion and catalog signature/update/expiry/rollback remain pending. The portable `PacketClassificationPipeline` now associates DNS A/AAAA answers with destination IPs using bounded TTL and network-generation state, then returns GeoIP/GeoSite classification for later flows. The Kotlin pipeline itself is still not called by the native AWG TUN packet loop. A native Go classifier is now invoked in RoutineReadFromTUN() before AllowedIPs lookup, but its catalog handoff and connection-level route enforcement remain pending. `DestinationRoutePolicy` separately implements user/service/GeoSite/country precedence and the unknown-to-AWG default, but it is not yet invoked by the packet loop and does not provide direct physical-network forwarding. The decoder is tested with generated binary protobuf fixtures; it has not yet been validated against downloaded production catalogs. This classifier alone does not change routes or prove country accuracy; production datasets require explicit source/license review and freshness verification.


## DNS selection and route consistency for Russian destinations

Target behavior: Russian destination lookups should use the DNS resolver belonging to the currently active physical network by default (the mobile operator's DNS on cellular, or the current Wi-Fi ISP/router-provided DNS). An optional Yandex DNS profile may be offered as a user-selectable resolver for Russian destinations, with explicit endpoint and privacy disclosure. Do not silently force Yandex DNS or hard-code one provider.

- [~] Resolve DIRECT_RU queries through the DNS servers of the currently validated physical Android Network, not through the AWG tunnel. Re-read DNS servers whenever the active physical Network changes; do not retain stale ISP resolvers across Wi-Fi/mobile handover.
- [ ] Offer optional Yandex DNS for Russian destinations as an explicit profile, with endpoint validation, IPv4/IPv6 support, health checks, and fallback to the physical network's configured DNS.
- [ ] Keep foreign/restricted destination DNS inside AWG using the selected VPN-side resolver/DoH endpoint; never send those queries to the physical ISP resolver by accident.
- [ ] Associate DNS answers with the originating query, route class, physical-network generation, and TTL. Expire records on TTL, network change, catalog update, and resolver-policy change.
- [ ] Handle Android Private DNS/DoT, app-owned DoH, hard-coded IPs, shared CDN addresses, and ECH/QUIC uncertainty explicitly; do not claim domain-based routing when the destination cannot be reliably associated.
- [ ] Verify DNS transport and leak behavior on Wi-Fi and cellular, including IPv4/IPv6, resolver failure, handover, tunnel loss, and reboot. DNS selection alone is not proof of leak-free routing.

Important: the default ISP resolver is network-specific and can change on every handover. The DNS policy must bind each query to the same route as its destination: DIRECT_RU -> physical Network; VPN_FOREIGN/VPN_RESTRICTED -> AWG. If a resolver fails, fallback must remain within that route class unless the user explicitly changes policy.


## #26 acceptance work started — device matrix and Android VPN visibility

These tracks are now active, but no real-device result is implied by this plan.

### Real-network acceptance matrix

Run each applicable case on both Wi-Fi and cellular, recording device/Android version, operator or access network, IPv4/IPv6 availability, active route generation, selected policy, expected route, observed route, DNS resolver, and packet-capture evidence. Redact subscriber identifiers, public client IPs, domains unrelated to the test, and all credentials.

| Scenario | Expected behavior | Required evidence |
|---|---|---|
| Russian app → verified Russian destination | DIRECT only after the physical socket forwarder is integrated and source-bound | physical Network ID/generation, source address, socket bind/connect result, packet capture |
| Russian app → foreign/restricted destination | AWG | TUN classification, AWG peer egress, no physical DNS/traffic leak |
| Foreign app → Russian destination | Destination policy, not app nationality alone, determines route | app/package rule plus destination decision and observed egress |
| Mixed-domain app | Each connection follows its destination policy; package-wide exclusions are not accepted as proof | multiple per-flow records and packet captures |
| Unknown/unattributed destination | AWG fail-closed default | decision reason and absence of physical DIRECT egress |
| IPv4-only, IPv6-only, and dual-stack | Same policy semantics per address family; no silent family bypass | separate A/AAAA and TCP/UDP captures |
| Wi-Fi → cellular → Wi-Fi | Stale sockets and DNS associations are invalidated; new DIRECT sockets bind only to current validated Network generation | generation transitions, old-socket rejection, new source address and DNS resolver |
| AWG loss/reconnect and app restart | VPN-class traffic remains fail-closed; DIRECT never falls back through stale or unvalidated network state | lifecycle logs, route observations, leak captures |

Do not mark this matrix passed from unit tests or static checks. Every row needs repeatable device evidence; record failures and rerun after fixes.

### Android system VPN visibility disclosure

KSZ can select the physical Android `Network` for an individual DIRECT socket while the app's VPN service remains active. This does **not** make Android or the app invisible to other applications: Android may still report VPN transport/system state through platform APIs. KSZ must not spoof those APIs, falsify network capabilities, or promise VPN invisibility.

The UI must explain this limitation beside split-routing controls and in the route inspector. A DIRECT label means the socket is bound to the selected physical network; it does not mean the Android device has no active VPN. Acceptance must verify the disclosure is visible and that platform APIs remain unmodified.
