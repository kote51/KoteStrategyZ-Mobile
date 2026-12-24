# KSZ whitelist engine

## Current implementation

The portable `:core` module now contains a provenance-aware whitelist pipeline:

1. `WhitelistSourceRegistry` holds explicit source definitions, including maintainer, license, HTTPS URL, trust tier, format, enabled state, and optional SHA-256 pin.
2. `WhitelistManifestDecoder` reads a bounded KSZ manifest, Amnezia JSON, or plain domain/CIDR text. It never executes remote content.
3. `WhitelistNormalizer` canonicalizes IDN domains and IPv4/IPv6 CIDRs. It rejects malformed values, wildcard domains, local/reverse-DNS zones from Amnezia exports, and default routes.
4. `WhitelistValidator` rejects the entire feed if any entry is invalid or duplicated; it never returns a partially accepted list.
5. `WhitelistRepository` downloads over the existing HTTPS-only transport, rejects redirects through that transport, verifies an optional pinned digest, computes a content digest, and binds the manifest to its registered source ID.
6. `WhitelistEngine` installs immutable per-source snapshots. Failed loads do not call install, stale snapshots and trust-tier changes are rejected, and the previous good snapshot remains active.
7. The AmneziaWG screen can register COMMUNITY HTTPS sources, refresh them, preview added/removed entries, and save a validated snapshot. Source metadata is stored atomically; snapshots are AES-GCM encrypted in Android Keystore-backed app-private storage.

Community data is visible through `allRules()`, but `routingRules()` excludes it by default. A caller must explicitly opt in with `routingRules(includeCommunity = true)`. A source cannot promote itself from COMMUNITY to KSZ_VERIFIED by publishing a new manifest.

Every source also has a semantic `WhitelistPurpose`, independent of file format and trust tier:
- `DIRECT_BYPASS`: destinations intentionally routed through a bypass tunnel. This is the only purpose admitted by `routingRules()`.
- `ALLOW_ONLY`: destinations allowed by a restrictive allow-only policy. It must never be treated as a bypass list.
- `DPI_BLOCKLIST`: blocked/filtered destinations used as input to DPI strategy logic. It must never become an AWG route list.
- `UNCLASSIFIED`: default for new and legacy sources; inert and excluded from routing.

The purpose is copied onto every normalized rule and snapshot, validated for consistency, and persisted in both source metadata and encrypted snapshots. Older stored data without a purpose is read as `UNCLASSIFIED`, not guessed. The source-manager UI lets the user classify a source's purpose; classification is metadata only and never changes live routes.

## Supported source formats

- `KSZ_MANIFEST`: JSON object with `schemaVersion: 1`, `sourceId`, `revision`, and `entries`. Each entry has `type` (`DOMAIN` or `IP_CIDR`), `value`, and optional `reason`.
- `AMNEZIA_JSON`: Amnezia array format. `hostname` is interpreted as a domain or CIDR; the optional `ip` and `ips` fields are not trusted as routing data. Local and reverse-DNS zones are ignored.
- `DOMAIN_TEXT`: one domain per line; blank lines and text after `#` are ignored.
- `CIDR_TEXT`: one CIDR per line; blank lines and text after `#` are ignored.

The maximum downloaded payload is 2 MiB and the maximum entry count is 50,000. IPv4 and IPv6 CIDRs are canonicalized to their network address. Prefix length zero is rejected to prevent a feed from installing a default route.

## Source trust and onboarding rules

- OFFICIAL means a source is published by the relevant service or network operator and its ownership can be verified. It does not mean every route is correct for every provider.
- COMMUNITY means a third-party list. It remains excluded from routing until the user opts in and is still subject to validation and live probes.
- KSZ_VERIFIED means KSZ has independently tested a specific revision against recorded region/operator/access-type probes. It is a KSZ assessment, not an upstream claim.
- Every source needs a named maintainer and an explicit license record. A missing license is not treated as permission to redistribute.
- Content hashes identify exact snapshots. A mutable feed may omit a fixed hash pin, but the downloaded digest is still recorded. Updates must never silently replace user-approved configuration.
- VPN subscription links and proxy credentials are not whitelist data and must never be imported by these adapters.

## Reviewed upstream candidates (not enabled automatically)

- `lib4u/amnezia-tunneling-ru`: offers Amnezia JSON domain data and a compact IPv4 CIDR list recommended by its README for Android/iOS. Its README says the data is generated from v2fly domain/geoip datasets. The repository's license status must be resolved before redistributing or enabling it as a bundled source.
- `V3nilla/IPSets-For-Bypass-in-Russia`: its README describes the IP set as addresses that became inaccessible and says it is based on Flowseal zapret. This is a DPI/blocklist candidate, not a direct-route whitelist; do not feed it into this whitelist engine.
- `igareck/vpn-configs-for-russia`: although the repository is GPL-3.0, its README describes `WHITE-CIDR-RU-*` as VLESS subscriptions for bypassing CIDR blocks and `WHITE-SNI-RU-all` as VLESS fake-SNI profiles. These are proxy configs, not raw CIDR/domain route lists, and must not be ingested by this whitelist engine. A repository-level license also does not automatically clear every generated endpoint/config for redistribution.
- `Flowseal/zapret-discord-youtube` and `romanvht/ByeByeDPI`: strategy/runtime references, not whitelist feeds.
- `iamkuper/amnezia-discord-config`: service-specific Discord route data; keep it separate from a general national whitelist and validate its exact schema before use.
- `nikita29a/FreeProxyList` and `kort0881/vpn-vless-configs-russia`: public proxy configuration sources, not whitelist data. They are untrusted endpoint credentials and are not imported by this subsystem.

No upstream list is currently enabled by default. User-added feeds remain COMMUNITY and do not alter active routes. A source must pass license review, schema validation, and KSZ live tests before it can be promoted to KSZ_VERIFIED. The downloader rejects HTTP redirects, so use direct HTTPS raw-file URLs rather than GitHub release-asset redirect URLs.

## KSZ manifest example

```json
{
  "schemaVersion": 1,
  "sourceId": "ksz-russian-services",
  "revision": "2026-12-14.1",
  "updatedAt": "2026-12-14T00:00:00Z",
  "entries": [
    { "type": "DOMAIN", "value": "example.ru", "reason": "service endpoint" },
    { "type": "IP_CIDR", "value": "203.0.113.0/24", "reason": "verified service network" }
  ]
}
```

The example ranges are documentation-only and must not be used as live routing data.

## Next integration stage

The source-manager UI now lets the user classify a source as `DIRECT_BYPASS`, `ALLOW_ONLY`, `DPI_BLOCKLIST`, or `UNCLASSIFIED`; previews show the selected meaning. Reclassification deletes the old encrypted snapshot and forces a fresh download/validation. The selection is metadata only and does not change live routes.

`WhitelistAwgConfigPlanner` now builds a reviewable config candidate for the narrow safe case: exactly one `[Peer]`, one valid `AllowedIPs` field, and CIDR-only `DIRECT_BYPASS` rules. It preserves existing routes and rejects domain rules (until a DNS route adapter exists), multi-peer configs, ambiguous/malformed `AllowedIPs`, and non-bypass purposes. It does not write the candidate or restart the tunnel.

Saved lists are not yet connected to the live AWG route table. The Android GoBackend currently owns the TUN routes at tunnel creation, so the remaining adapter must own the full reconfiguration lifecycle: retain the active encrypted profile, show the config diff, run a real probe through the intended tunnel, obtain explicit approval, restart with the candidate, verify handshake/traffic, and restore the previous config on any failure. Do not patch live routes or claim application until that lifecycle is implemented and tested. Regional/operator validation belongs to the separate Network Probe subsystem.


## Transactional AWG config replacement

The portable core now includes `AwgConfigApplyCoordinator`, a fail-closed transaction around an already reviewed candidate. It requires explicit approval, a live tunnel, and a previous last-known-good config. The platform adapter must replace the config through the existing GoBackend tunnel, verify the new handshake, and run a probe bound to that tunnel. Only after both checks pass may it persist the candidate as the active encrypted profile.

If restart, handshake, or tunnel-bound probe fails, the coordinator attempts to restore the previous config and verifies its handshake and probe. A failed rollback is reported distinctly; it is never described as recovered. The coordinator is not yet wired to the Android UI or GoBackend. The Android adapter must implement the runtime contract and must not use a physical-network probe as proof of AWG reachability. Candidate and previous config text are never included in result values or diagnostic reasons.


### Android GoBackend adapter status

An Android-side runtime adapter now uses the existing `AmneziaWgController` backend instance for a controlled DOWN/UP replacement. It fingerprints the in-memory active config (SHA-256 only) and refuses to start a transaction unless the encrypted last-known-good config matches the live tunnel. The adapter waits for a fresh peer handshake and performs a TLS probe through the uniquely identified `kszawg` Android VPN Network; it verifies the socket source address belongs to that VPN interface. It never accepts a physical-network fallback as success.

This adapter is not yet exposed in the UI and is not automatically invoked. Its default probe target is `www.cloudflare.com:443`; split-tunnel profiles that do not route that target will fail closed. A later UI must let the user review/select an appropriate probe target that is actually covered by the candidate routes before enabling application. The candidate is persisted only after the core transaction reports successful handshake and VPN-bound TLS verification. MTProto dependent routing is refreshed only after this verified commit; a candidate replacement never changes MTProto routing before verification. If the candidate fails, the coordinator restores the previous profile, verifies its handshake and VPN-bound probe, and only then asks the Android adapter to restore MTProto routing for that previous profile. If candidate persistence succeeds but dependent-route refresh fails, the rollback hook also rewrites the encrypted last-known-good profile to the restored previous config before refreshing dependent routes. A dependent-route restoration failure is reported as `ROLLBACK_FAILED`, not as a successful rollback.

The current read-only Android route preview also accepts a user-entered literal IPv4/IPv6 probe address and checks whether it is covered by the candidate `AllowedIPs`. Hostnames are rejected so a DNS lookup on the physical network cannot be mistaken for candidate-tunnel coverage. This is only a static route-membership check: it does not resolve DNS, open a socket, prove reachability, restart AWG, or apply the candidate. A real VPN-bound probe and explicit transaction confirmation are still required before enabling Apply.

### Route-bound TLS probe transaction

The AWG transaction now accepts an explicit `AwgProbeTarget`: a literal IPv4/IPv6 address, a TLS server name, and a port. Before restarting anything, the core verifies that the address is covered by exactly one valid `AllowedIPs` entry in both the candidate and the last-known-good profile. This is intentional: the same target must be usable to verify either the candidate or its rollback.

The Android runtime connects the socket directly to that literal address using the uniquely identified AWG VPN `Network`, verifies that the socket's local source address belongs to the VPN interface, then performs TLS with the supplied server name for SNI and certificate hostname validation. The explicit-target path does not perform DNS resolution and never retries on the physical network. The original default-host probe remains available to existing runtime callers. The UI must obtain a separate explicit confirmation before invoking the transaction; a successful static CIDR check alone is not authorization to change the live tunnel.

Existing `AllowedIPs` default routes (`0.0.0.0/0` and `::/0`) are preserved and considered when checking probe coverage. This does not relax feed validation: downloaded whitelist sources still cannot add a default route.
