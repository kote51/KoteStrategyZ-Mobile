# External transport research: Cyberportal patterns and KSZ integration

Research date: 2026-12-09
Reference reviewed: https://warp-gen.cyb-portal.org/

## What the reference project exposes

The public portal presents several distinct subsystems:
- WARP / WireGuard-style key and endpoint generation.
- MASQUE over HTTP/2 (TCP + TLS 1.2) and HTTP/3 (QUIC + TLS 1.3), including a hybrid AmneziaWG + H2 mode with automatic fallback.
- AmneziaWG profile generation for multiple protocol generations and output formats.
- DNS-over-HTTPS endpoint testing, latency checks, server categories, and user-defined resolvers.
- Mihomo/Clash configuration composition, rule routing, DNS policy, proxy chains, and config linting.
- Public Telegram MTProxy / FakeTLS / SOCKS5 aggregation.

These are useful architectural references, not dependencies to copy wholesale. The portal's UI claims do not prove endpoint quality, protocol interoperability, privacy, or production reliability.

## Security and trust boundaries

- Never upload a user's WireGuard/Amnezia private key to a third-party generator. Key generation and configuration assembly should happen locally whenever possible.
- Treat public MTProxy and SOCKS5 endpoints as untrusted. Do not use them for sensitive traffic or silently enable them as a fallback. The portal itself warns that public Telegram proxies are third-party services without privacy or stability guarantees.
- Do not download and execute third-party APK/EXE binaries as part of the build pipeline. Prefer source-reviewed, pinned dependencies and reproducible builds.
- A remote endpoint list is untrusted input: validate scheme, host, port, address family, and size; reject malformed or private/link-local destinations where inappropriate; apply timeouts and rate limits.
- Do not report a tunnel as healthy merely because a local listener or SOCKS greeting responds. Require service-specific end-to-end probes.

## Proposed KSZ architecture

### 1. Transport backends (separate from DPI strategy)

Model tunnel transport independently from per-service ByeDPI strategies:
- AMNEZIA_WG: existing native AmneziaWG backend.
- MASQUE_H2: future HTTP/2 CONNECT-UDP or CONNECT-IP backend, only after selecting and validating a maintained implementation.
- MASQUE_H3: future HTTP/3 / QUIC backend; requires UDP reachability and must not be assumed available on every mobile network.
- DIRECT_OR_EXISTING: compatibility path used by the current stable route.

The transport selector should use measured reachability and end-to-end health, not a hard-coded preference. Keep the existing route active until a replacement has passed multiple health samples. On degradation, switch back to the last-known-good transport and verify it before retiring the failed path.

A hybrid mode is a state machine, not simply two tunnels started at once: ACTIVE_AWG -> SUSPECT -> PROBE_H2 -> ACTIVE_H2, with symmetric recovery and cooldown to avoid flapping. Persist the last-known-good choice and record every transition.

### 2. DNS diagnostics

Build on KSZ's existing DNS/TCP/TLS diagnostics rather than importing a web-only DNS tester.
- Test resolver reachability separately from DNS answer correctness.
- Support system DNS and explicitly configured DoH endpoints.
- Record latency, timeout, response code, and resolved address family.
- Use a small, curated resolver catalog; custom resolver URLs must be validated.
- Do not silently change the system resolver when merely running diagnostics.
- Keep DNS result cache TTLs and source attribution so a result cannot be mistaken for a permanent route.

### 3. Per-service routing and domain attribution

The PR branch now patches the pinned hev-socks5-tunnel TCP session path to dispatch confidently classified flows to three isolated loopback SOCKS workers. The portable route table remains a tested model, while UDP/QUIC and unknown traffic retain the shared proxy.

For correct service attribution:
1. Capture UDP DNS answers used by the VPN and maintain a bounded IP-to-domain map with TTL and CNAME attribution; clear the cache when the observed physical-network/IP/DNS fingerprint changes.
2. Handle CNAME chains, multiple A/AAAA answers, cache replacement, expiry, and address reuse.
3. Classify TCP flows from the mapped destination plus the existing domain rules.
4. Send confidently classified YouTube/Discord/Telegram TCP flows to their isolated loopback SOCKS endpoints (18101/18102/18103); retain sticky routing for each TCP session.
5. Unknown, stale, ambiguous, IP-literal, UDP/QUIC, and unsupported flows must stay on the existing shared safe-default route.
6. Never silently retry a failed per-service route through a different service engine. Fall back only to the explicitly configured shared safe-default endpoint and log the reason.
7. Keep flow-to-engine selection sticky for the lifetime of a TCP connection.

SNI inspection can be a secondary signal, not the primary source of truth: TLS 1.3 ECH can hide SNI, and QUIC/UDP needs a separate design. Do not claim all-traffic classification from TCP-only support.

### 4. Telegram

Distinguish two features:
- Telegram application traffic through KSZ's VPN/DPI route (the main goal).
- Telegram's own in-app MTProto proxy setting (optional, user-configured).

A public MTProxy/FakeTLS aggregator is not a substitute for implementing Telegram traffic through the VPN. Never silently insert public proxy credentials. First finish and validate the normal TCP route; treat UDP/QUIC separately.

### 5. Configuration import/export

A future profile importer may support AmneziaWG .conf and Mihomo YAML as explicit formats. It must:
- parse locally;
- show a redacted preview before saving;
- keep private keys in Android Keystore/encrypted app storage;
- reject unsupported proxy chains or rule actions rather than silently dropping them;
- never auto-start an imported profile without user confirmation;
- preserve the known-good profile and provide rollback.

## Implementation order

1. Preserve the current shared TUN route as the safe default.
2. Add and test the DNS answer-to-IP attribution layer with TTL and network-generation isolation.
3. Add a deterministic TCP flow router and tests for mapped, expired, ambiguous, IP-literal, and unknown destinations.
4. Add a SOCKS5 relay adapter for the three isolated engine ports; verify full CONNECT and target reachability, not only greeting.
5. Keep UDP/QUIC on the safe default until its own routing and lifecycle tests exist.
6. Add a transport abstraction and evaluate maintained MASQUE H2/H3 implementations separately. Do not bundle an unverified protocol implementation.
7. Service-specific active HTTPS/DC probes, latency-aware hysteresis, isolated candidate trials and last-known-good rollback are implemented in the PR branch; a durable transition journal and passive user-traffic monitoring remain future work.
8. Only after automated tests and signed APK build pass, perform device validation.

## Current implementation truth

As of the current PR branch:
- Three isolated ByeDPI Android service processes are started and verified before the TUN route is published.
- The pinned hev-socks5-tunnel TCP session path is patched to dispatch classified YouTube, Discord and Telegram flows to loopback ports 18101/18102/18103.
- UDP DNS answers on port 53 feed a bounded CNAME/A/AAAA attribution cache. Unknown, expired and ambiguous addresses remain on the shared safe-default route.
- Physical-network/IP/DNS fingerprint changes clear the native DNS cache. Explicit worker liveness broadcasts disable dead workers; SOCKS handshake failures trigger a cooldown.
- UDP/QUIC, DoH/DoT, DNS-over-TCP, IP-literal and unknown traffic remain on the shared route.
- Active per-service HTTPS/DC probes, latency-aware hysteresis, isolated candidate tests, two-round promotion, post-apply verification and last-known-good rollback are wired in the generated Android VPN service.
- Telegram's probe is HTTPS to telegram.org plus TCP reachability to a known DC. It is not a full MTProto handshake test.
- The local MTProto relay is experimental; it has not passed physical-device end-to-end testing.
- MASQUE H2/H3 is not implemented in KSZ.
- The branch has not yet been merged; keep the existing main branch and known-good device baseline untouched until final CI and device validation.
