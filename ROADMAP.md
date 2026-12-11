# KSZ Roadmap

Branch: `feature/telegram-multi-transport-engine`  
Status: planning baseline; implementation is not implied by this document.

## 0. Stabilize the current build (priority)

- Complete and verify GitHub Actions run #1151 for commit `a431f22ba72ef3676f21982bc00cc8b4b06f76e5`.
- Confirm the Android APK is built and uploaded; do not treat an in-progress or failed workflow as a release.
- Validate the AWG underlay-handover fix: invalidate stale upstream client sessions while preserving the local MTProto listener.
- Keep PR #3 open as a draft. Do not merge without explicit approval.

## 1. TUN integration in the existing AmneziaWG path

- Inspect and identify the actual packet-processing loop and native `hev-socks5-tunnel` integration point before changing code.
- Wire the existing `PacketClassificationPipeline` into real TUN packet processing; classification alone is not packet interception or forwarding.
- Intercept DNS traffic (UDP and TCP port 53) at the packet boundary and pass it to the internal DNS manager.
- Preserve the existing VPN ownership and traffic path. Do not create a second independent Android `VpnService` or TUN interface.
- Ensure resolver transport is routed through AmneziaWG, with explicit loop prevention and no unintended DNS leakage or physical-network bypass.
- Preserve non-DNS traffic behavior and existing app functionality.

## 2. Expandable DNS provider manager

Build a provider registry that can be extended without redesigning the app. Initial providers to investigate and support where technically compatible:

- Comss.one
- Zapret DNS (as a distinct targeted/selective DNS profile where applicable; do not assume it is a generic interchangeable resolver)
- Cloudflare
- Google Public DNS
- Quad9
- AdGuard DNS
- Mullvad DNS
- Control D
- NextDNS
- DNS4EU

Support appropriate secure transports (DoH first, then DoT and DoQ where compatible with the Android/AWG routing architecture). Provider endpoints, profiles, filtering behavior, and configuration requirements must be verified rather than guessed.

## 3. Resolver health and automatic failover

- Maintain a configurable resolver pool and health state per provider/endpoint.
- Measure latency and success; detect timeouts and repeated failures.
- Automatically switch to a healthy resolver, apply backoff to failed endpoints, and periodically retry recovery.
- Respect DNS TTL/cache semantics and invalidate stale state safely.
- Record active resolver, transport, latency, failure reason, and failover/recovery events without logging secrets.
- Avoid rapid resolver flapping with sensible thresholds and cooldowns.

## 4. IPv4/IPv6 and layered diagnostics

- Test DNS resolution separately over IPv4 and IPv6.
- Keep DNS, TCP, TLS, and WSS results as distinct diagnostic stages.
- Do not label a failure as DNS when DNS succeeded and a later TCP/TLS/WSS stage failed.
- Add controlled IPv4/IPv6 fallback and network-change recovery, with clear logs explaining each decision.
- Verify that DNS tests and resolver sockets actually use the intended AWG route.

## 5. UI, settings, and event logging

- Show active DNS provider/transport, health, latency, and automatic-switch reason.
- Allow provider selection and automatic mode without disrupting existing settings or stored data.
- Keep persistent event logging bounded, exportable, copyable, and free of secrets.
- Preserve the current database, settings compatibility, UI flows, and working functionality; use migrations only when genuinely required.

## 6. Validation and release gates

- Add tests for packet classification/interception, resolver selection, failover/backoff/recovery, IPv4/IPv6 behavior, AWG routing, and loop/leak prevention.
- Test on the primary Xiaomi 15T / Android 16 setup and available secondary Android/network combinations.
- Verify real end-to-end behavior; unit tests or a green build alone do not prove Telegram connectivity or DNS routing.
- Ship an APK only after the corresponding workflow succeeds and the artifact is verified.

## Non-goals and constraints

- Do not add TDLib.
- KSZ remains a local MTProto relay/proxy; the official Telegram app remains separate and uses the local proxy. Do not store or process Telegram account credentials, authorization, or messages.
- Do not replace the existing AmneziaWG VPN interface with a second VPN service.
- Do not break or silently replace the current database, settings, or core functionality.
- Keep PR #3 as a draft until the user explicitly authorizes merging.

## Current implementation status

This roadmap records agreed work, not completed implementation. The DNS provider pool and full TUN DNS interception are not yet implemented. The existing packet-classification pipeline must first be connected to the real TUN packet path after that path is inspected.
