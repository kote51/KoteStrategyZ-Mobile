# Native per-service routing milestone

Status: implementation added to PR #2; CI and physical-device validation are required before treating it as release-ready.

## Active path

- Three isolated ByeDPI workers run in dedicated Android processes:
  - YouTube: loopback SOCKS5 127.0.0.1:18101
  - Discord: loopback SOCKS5 127.0.0.1:18102
  - Telegram: loopback SOCKS5 127.0.0.1:18103
- The VPN service starts workers before creating the TUN route.
- A worker is published only after SOCKS5 greeting succeeds and a service-specific TLS/HTTP probe passes.
- The generated upstream hev-socks5-tunnel source is patched at TCP session creation. Each accepted TCP flow receives one upstream port and keeps it for that flow's lifetime.
- UDP DNS replies from source port 53 are inspected. The bounded DNS cache follows validated CNAME chains and associates A/AAAA answers with the queried service domain. Unknown-domain answers are retained as ambiguity guards so a shared IP is not assigned to a service engine.
- Recognized YouTube, Discord and Telegram destinations route to their corresponding loopback worker.
- Unknown domains, IP literals, expired mappings and shared/ambiguous CDN addresses use the existing shared SOCKS endpoint. Exact Telegram DC IPv4 addresses from the MTProto route catalog are also recognized on TCP when no DNS ambiguity record exists.
- All UDP/QUIC flows use the existing shared SOCKS endpoint.
- If a selected worker's loopback TCP connect fails, the native dispatcher marks that worker unavailable for a short cooldown and retries the same flow through the shared SOCKS endpoint. If the SOCKS handshake fails after TCP connect, that flow is closed, the worker is cooled down, and new flows use the shared route.

## Health and rollback

- Startup checks are per-service; a failed worker does not prevent other verified workers from being routed.
- Periodic HTTPS/DC reachability probes follow the route currently used by that service. Two consecutive failures or sustained latency regression degrade health; two good samples recover it.
- A degraded service can trigger isolated candidate testing in a separate native process. The candidate must pass two complete endpoint-probe rounds before it is applied to that service's worker.
- The live worker replacement is followed by another service-specific TLS/HTTP probe.
- If applying a candidate fails, KSZ restores the last-known-good profile. If restoration fails or no candidate is healthy, that service is stopped and new TCP connections fall back to the shared SOCKS route.
- Other service workers are not restarted when one service changes strategy.

## Deliberate limitations

- DNS attribution currently covers ordinary UDP DNS responses on port 53 and A/AAAA answers. DoH, DoT, DNS-over-TCP, IP-literal destinations and encrypted DNS cannot be classified by this observer and use the shared route.
- The native cache is bounded to 4096 entries and caps DNS TTL at 600 seconds. It is cleared when the TUN tunnel starts/stops and when the observed physical-network, IP-address or DNS-resolver fingerprint changes. Pending late DNS replies from a previous network are not yet correlated to their original query generation.
- UDP and QUIC are deliberately not split across service workers. Voice, HTTP/3 and other UDP flows remain on the shared route.
- A service-specific HTTPS probe is active endpoint traffic, not passive inspection of the user's application traffic.
- Telegram's current probe performs HTTPS to telegram.org and tries up to two known DC IPv4 addresses over TCP through the worker. A successful DC TCP connect is required, but this is not an MTProto handshake or proof of Telegram app login/messaging.
- The MTProto relay remains experimental and has not passed physical-device end-to-end testing.
- No physical-device test has yet verified this new native dispatcher on Xiaomi 15T / Android 16. Keep the existing shared route as the fallback until those tests pass.

## Validation checklist

1. Confirm the C route classifier unit tests pass for IPv4/IPv6, domain boundaries, shared CDN ambiguity, cooldown and fallback.
2. Build the generated Android app against the pinned hev-socks5-tunnel source.
3. Confirm each worker binds only to loopback and no service route is published before its HTTPS probe succeeds.
4. Verify TCP routing for each domain family and confirm unknown/IP-literal traffic stays on the shared port.
5. Verify UDP/QUIC remains on the shared port.
6. Force one worker to stop and confirm new connections fall back without affecting other services.
7. Test Wi-Fi/cellular handover, DNS cache expiry, profile replacement, rollback and VPN stop/restart on a physical device.
