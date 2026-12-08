# Telegram MTProto relay milestone

Status: experimental transport implementation; not exposed in the KSZ UI and not enabled by default.

## Implemented in Kotlin

- Obfuscated MTProto init inspection: 64-byte init, AES-CTR, secret-derived client key, transport tag, DC and media flag.
- Per-connection AES-CTR contexts for client and Telegram directions.
- Telegram DC endpoint map aligned with Flowseal/tg-ws-proxy, including media host ordering and DC 203 routing.
- Bounded packet splitter for abridged, intermediate and padded-intermediate transport.
- Bounded RFC 6455 binary WebSocket frame codec, including masking, extended lengths, fragmentation, ping/pong and close handling.
- TLS WebSocket connector with SNI/hostname verification, bounded handshake headers and DC-IP pinning.
- Optional loopback MTProto proxy server bound only to 127.0.0.1. Outbound relay sockets are passed through the VpnService protect callback to prevent a TUN loop.

## Explicitly not complete

- The relay is not wired into ByeDpiVpnService or MainActivity.
- The Telegram setup string resource is not a functional UI action.
- Proxy secret persistence, service start/stop lifecycle, user-facing status and one-tap Telegram import are not implemented.
- No live end-to-end Telegram handshake, login, messaging, media transfer, reconnect or network-switch test has been completed.
- The WebSocket/TCP fallback behavior is a minimal implementation, not a feature-complete port of tg-ws-proxy (no worker pools, Cloudflare fronting, fake TLS camouflage or H2 fallback).
- Android API 21 TLS/SNI behavior and real carrier behavior still require device testing.

## Safety and rollout rules

1. Keep the relay disabled and unreachable from UI until integration and device tests pass.
2. Do not change the existing working ByeDPI profile or VPN routing as part of this milestone.
3. Before enabling: test wrong-secret rejection, malformed frames, connection limits, stop/restart, VPN revoke, Wi-Fi/cellular switching and no-TUN-loop behavior.
4. Then test a real Telegram proxy import and verify login, messages and media on the Xiaomi 15T / Android 16 baseline.
5. Keep automatic strategy selection separate from Telegram relay health. A failed Telegram proxy must not change YouTube/Discord profiles.

## Attribution

Architecture and protocol behavior reviewed from [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy), MIT-licensed. KSZ's Kotlin implementation is independently authored; no upstream Python source is bundled. See `THIRD_PARTY_NOTICES.md` and `LICENSES/tg-ws-proxy-MIT.txt`.
