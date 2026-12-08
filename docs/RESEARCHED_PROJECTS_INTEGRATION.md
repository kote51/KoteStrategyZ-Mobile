# External project research and KSZ integration plan

Research date: 2026-12-09

Repositories reviewed:
- https://github.com/whoahaow/rjsxrd
- https://github.com/hufrea/byedpi
- https://github.com/amnezia-vpn/amnezia-client
- https://github.com/amnezia-vpn/amneziawg-android
- https://github.com/ValdikSS/GoodbyeDPI
- https://github.com/MagilaWEB/unblock-youtube-discord
- https://github.com/igareck/anti-dpi-for-russia
- https://github.com/igareck/vpn-configs-for-russia

This document records architecture and integration candidates. It does not assert that external binaries, endpoints, or public VPN configurations are trusted or functional.

## Findings and reusable ideas

### ByeDPI (hufrea/byedpi)
- Local SOCKS proxy with protocol-aware DPI desynchronization.
- Supports split, disorder, OOB/disoob, fake packets, TLS record manipulation, HTTP mutations, host/protocol/port/IP filters, UDP fake packets, and trigger-driven option groups.
- Its automatic mode can react to events such as timeout/reset after first request, suspicious redirect, and TLS handshake errors; strategy groups can be cached per destination IP with TTL.
- KSZ implication: preserve upstream argument semantics and native behavior; keep profiles per service and per host where supported. Do not equate SOCKS listener readiness with a successful target request. Validate platform-specific behavior; some switches are Linux-only or have different Windows behavior.

### Amnezia client and AmneziaWG Android
- Amnezia client is a multi-platform client with classic and obfuscated transports, app/site split tunneling, and self-hosted server setup.
- amneziawg-android is the Android GUI reference and builds with its submodules.
- KSZ implication: compare our import, native backend lifecycle, Android VPN permission, state reporting, and rollback against the upstream Android implementation. Keep private-key parsing/storage local; never send private keys to a remote config generator. Pin upstream revisions and preserve license notices.

### ValdikSS / GoodbyeDPI
- GoodbyeDPI is a Windows-specific passive/active DPI countermeasure with DNS redirection examples and platform/driver assumptions.
- KSZ implication: use it as protocol-behavior and diagnostic research, not as an Android engine to embed. Avoid importing Windows driver/service code into Android. Separate DNS poisoning symptoms from TCP/TLS DPI symptoms in diagnostics.

### MagilaWEB / Unblock
- Combines zapret2 and classic Zapret as mutually exclusive engines.
- Its adaptive strategy design starts with direct or a service-specific baseline, detects failures (RST, early handshake failure, redirect, retransmission/stall, UDP stagnation), rotates candidates, remembers successful strategy per host, and can probe upgrades.
- A helper process generates fresh target traffic while packet-level evidence is judged by the strategy engine; helper health and target health are separate signals.
- Discord voice has a separate UDP/STUN plan.
- KSZ implication: adopt a per-(service, host, network-generation) strategy state machine, explicit failure evidence, cooldown, success persistence, and a helper/probe interface. Do not copy Windows helper or winws assumptions into Android. UDP voice remains a distinct transport path and must not be inferred from TCP success.

### Igareck / Anti-DPI
- Provides a large catalog of ready-made Zapret2 strategies and a CLI/UI for trying them against real target reachability.
- Its README describes Android support and local SOCKS5 integration, plus separate UDP-over-SOCKS and Discord/STUN handling.
- KSZ implication: build a versioned strategy catalog with provenance, platform compatibility metadata, deterministic candidate ordering, and per-network validation. Do not import hundreds of opaque profiles without parsing, license review, bounds, and regression tests. User-visible PASS must be based on target traffic, not process liveness alone.

### rjsxrd
- Automated subscription pipeline: multiple source types, parsing/conversion, deduplication, security filtering, raw versus verified outputs, Xray-core verification and latency sorting, Telegram MTProto/SOCKS5 proxy checks, source health statistics, and dead-source cleanup.
- Explicit compatibility filtering rejects unsupported or insecure protocol combinations.
- KSZ implication: if KSZ later offers subscription import, implement a local parser/validator and staged verification pipeline. Separate untrusted raw imports from verified profiles; show source, protocol, security flags, last-tested time, and measured latency. Never auto-connect public proxies or treat a ping-only check as full application-level validation.

### vpn-configs-for-russia
- Publishes frequently refreshed public VPN/Tor config collections grouped by network/whitelist characteristics, with automated reachability, latency, and speed checks and mirror links.
- KSZ implication: optional user-configured subscription sources could be supported in a later feature, but not silently bundled as trusted defaults. Public endpoints can disappear, be malicious, log traffic, or change ownership. Require explicit user opt-in, provenance, expiry, and per-profile verification.

## Proposed KSZ architecture changes

1. **Strategy catalog:** define immutable profile metadata (engine/version, service, protocol, supported platforms, args, source/license, compatibility tags). Keep profile arguments validated and bounded.
2. **Adaptive strategy controller:** isolate state by service + hostname + physical-network generation. Start with known-good/direct policy, rotate only after evidence-based failure, persist only after multiple successful end-to-end samples, add cooldown and rollback.
3. **Probe plane:** distinguish engine liveness, SOCKS handshake, TCP CONNECT, TLS handshake, HTTP response, and service-specific checks. Each result must identify which level passed.
4. **Discord UDP:** design separately from TCP strategy selection; track STUN/UDP reachability and voice-path health without marking the TCP engine failed.
5. **Profile/subscription import:** raw -> parse -> security/compatibility validation -> endpoint reachability -> end-to-end verification -> user approval -> activation. Never upload secrets. Public proxy sources remain opt-in and untrusted.
6. **AmneziaWG diagnostics:** distinguish Android VPN interface UP from peer handshake, and report last handshake, RX/TX, endpoint resolution/reachability, and data-plane probe independently.
7. **Safe routing:** keep the existing shared route as fallback. Only route confidently classified TCP flows to isolated service engines. Unknown, stale, ambiguous, IP-literal, UDP/QUIC flows remain on safe default until explicitly supported.
8. **Supply chain:** pin exact commits/tags, verify checksums/signatures where available, retain third-party notices, and review each dependency license before code reuse.

## License and integration cautions

- ByeDPI repository declares MIT.
- AmneziaWG Android repository declares Apache-2.0.
- Amnezia client and Igareck Anti-DPI declare GPL-3.0 in their repository metadata/README.
- rjsxrd README states MIT.
- GoodbyeDPI repository declares Apache-2.0.
- Unblock README displays MIT, but its bundled components and adapted strategy/config assets have their own upstream notices; review the full third-party notices before reuse.
- vpn-configs-for-russia repository license and each included config/source must be checked before redistribution.

Do not copy code across licenses without checking compatibility and retaining required notices. Strategy concepts can be independently reimplemented without copying source code.

## Current implementation truth (must remain explicit)

- KSZ has portable per-service strategy, health/rollback, DNS attribution, and route-table foundations.
- Three isolated Android ByeDPI service processes have been added as a foundation.
- The live Android TUN-to-per-service SOCKS dispatch is not yet connected.
- The default candidate probe remains engine-liveness-only unless the Android adapter supplies a real service-specific request.
- No complete automatic real-traffic strategy search, persistent per-host winner, or Discord voice UDP route should be claimed complete yet.
- MASQUE H2/H3 is research only and not implemented.
- Public config subscriptions and third-party proxy aggregation are not implemented.
- Existing shared route remains the live compatibility path.

## Suggested implementation order

1. Audit current AmneziaWG status and add peer-handshake/RX/TX diagnostics.
2. Finish DNS answer attribution and deterministic sticky TCP flow dispatch while preserving shared safe-default.
3. Implement a full SOCKS CONNECT + target probe adapter for each isolated engine.
4. Add adaptive per-host strategy selection with explicit evidence levels and rollback.
5. Implement and test a separate Discord UDP/STUN route.
6. Only then consider opt-in subscription import and a curated strategy catalog.
7. Build signed APK and run automated tests before device validation.
