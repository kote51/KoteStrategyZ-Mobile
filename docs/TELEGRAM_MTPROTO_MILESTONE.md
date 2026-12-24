# Telegram MTProto relay milestone

Status: experimental transport implementation, wired into the generated Android app but not verified end-to-end on a physical device.

## Implemented in Kotlin

- Obfuscated MTProto init inspection: 64-byte init, AES-CTR, secret-derived client key, transport tag, DC and media flag.
- Per-connection AES-CTR contexts for client and Telegram directions.
- Telegram DC endpoint map aligned with Flowseal/tg-ws-proxy, including media host ordering and DC 203 routing.
- Bounded packet splitter for abridged, intermediate and padded-intermediate transport.
- Bounded RFC 6455 binary WebSocket frame codec, including masking, extended lengths, fragmentation, ping/pong and close handling.
- TLS WebSocket connector with SNI/hostname verification, bounded handshake headers and DC-IP pinning.
- Loopback MTProto proxy server bound only to 127.0.0.1. Outbound relay sockets are passed through the VpnService protect callback to prevent a TUN loop.
- Build script wires server start/stop into ByeDpiVpnService. It starts with VPN activation and stops on VPN stop/revoke/service destruction; a failed proxy start is logged without failing the VPN.
- A random 16-byte secret is encrypted with AES-GCM using an Android Keystore key; legacy plaintext preference values are migrated and removed. The MainActivity button is enabled only while KSZ VPN and the local MTProto listener are both running; it opens the generated tg://proxy setup link in Telegram (or offers to share it).

## Recovery hardening added in the current branch

- Listener health now checks the bound loopback socket and live accept thread, not only an in-memory running flag.
- A service watchdog checks both listener liveness and an end-to-end local relay probe: it sends an obfuscated2 init through 127.0.0.1 and requires a decrypted 64-byte Telegram server handshake. A failed upstream probe or dead listener triggers listener/session restart while the KSZ VPN is connected.
- A detected underlay/network change closes stale relay sessions and rebinds the local listener so Telegram can establish fresh MTProto sessions.
- This is listener/session recovery, not transparent continuation of an interrupted MTProto session. Existing client connections are closed; Telegram must reconnect and begin a new obfuscated handshake.
- The TUN dispatcher now keeps all three service ports in its native configuration while marking unverified workers unavailable. A worker that failed initial startup can therefore be verified and re-enabled later without rebuilding the TUN configuration.
- The Telegram service probe generates an ephemeral obfuscated2 init, routes it through the selected SOCKS worker to Telegram DCs, and requires a 64-byte encrypted server handshake response. The separate local-relay probe exercises the configured WebSocket/TCP relay path. These confirm transport-level MTProto reachability, not account authorization, messaging or media delivery.

## Explicitly not complete

- The UI currently exposes only a one-tap Telegram proxy import action; it does not yet show relay health, active client count, or a dedicated on/off switch.
- The proxy listener starts automatically with the KSZ VPN service. Traffic uses it only after the user imports/activates the local proxy in Telegram.
- The new live MTProto probe has not yet been executed on the Xiaomi 15T. No on-device login, messaging, media transfer, reconnect or Wi-Fi/cellular handover test has been completed.
- The WebSocket/TCP fallback behavior is a minimal implementation, not a feature-complete port of tg-ws-proxy (no worker pools, Cloudflare fronting, fake TLS camouflage or H2 fallback).
- Android API 21 TLS/SNI behavior and real carrier behavior still require device testing.

## Safety and rollout rules

1. Keep the relay explicitly experimental; do not claim Telegram works until physical-device end-to-end tests pass.
2. Do not change the existing working ByeDPI profile or VPN routing as part of this milestone.
3. Before wider rollout: test wrong-secret rejection, malformed frames, connection limits, stop/restart, VPN revoke, Wi-Fi/cellular switching and no-TUN-loop behavior.
4. Test a real Telegram proxy import and verify login, messages and media on the Xiaomi 15T / Android 16 baseline.
5. Keep Telegram's optional local MTProto relay health separate from the Telegram DPI worker's HTTPS/DC reachability probes. A failed local relay must not change YouTube/Discord profiles.

## Attribution

Architecture and protocol behavior reviewed from [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy), MIT-licensed. KSZ's Kotlin implementation is independently authored; no upstream Python source is bundled. See `THIRD_PARTY_NOTICES.md` and `LICENSES/tg-ws-proxy-MIT.txt`.
