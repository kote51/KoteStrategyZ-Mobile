# KSZ Roadmap

Branch: `feature/telegram-multi-transport-engine`  
Status: agreed roadmap; items below are planned unless explicitly marked implemented. A green build or unit test is not proof of real network functionality.

## 0. Stabilize the current build (first priority)

- Complete and verify GitHub Actions run #1151 for commit `a431f22ba72ef3676f21982bc00cc8b4b06f76e5`; if superseded, verify the latest replacement run instead.
- Confirm the Android APK is built, uploaded, downloadable, and matches the intended commit. Never present an in-progress or failed workflow as a release.
- Validate the AWG underlay-handover fix: invalidate stale upstream client sessions while preserving the local MTProto listener.
- Keep PR #3 open as a draft. Do not merge without explicit approval.

## 1. TUN integration in the existing AmneziaWG path

- Inspect and identify the actual packet-processing loop and native `hev-socks5-tunnel` integration point before changing code.
- Wire the existing `PacketClassificationPipeline` into real TUN packet processing; classification alone is not packet interception or forwarding.
- Implement packet handling with clear ownership, bounded queues/buffers, cancellation, backpressure, and safe shutdown/restart behavior.
- Intercept DNS traffic (UDP and TCP port 53) at the packet boundary and pass it to the internal DNS manager.
- Preserve the existing VPN ownership and traffic path. Do not create a second independent Android `VpnService` or TUN interface.
- Ensure resolver transport is routed through AmneziaWG, with explicit loop prevention and no unintended DNS leakage or physical-network bypass.
- Explicitly exclude/mark internal resolver transport flows so they cannot be intercepted recursively.
- Preserve non-DNS traffic behavior and existing app functionality.
- Handle IPv4 and IPv6 packets, TCP fallback, fragmentation/MTU constraints, malformed packets, and resource limits safely.
- Add a clear TUN state machine and watchdog for a stalled packet loop, without creating competing restart loops.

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

Provider support must be based on verified endpoints, protocols, profile requirements, and terms—not guessed URLs or copied configurations.

- Implement DoH first; add DoT and DoQ where compatible with the Android/AWG routing architecture and justified by tests.
- Support DNS UDP and TCP semantics at the interception boundary, including TCP fallback for large/truncated responses.
- Handle EDNS options and response codes correctly; preserve relevant query metadata.
- Handle DNSSEC-related records and validation status accurately. Do not claim validation unless a trusted validation path is actually implemented and tested.
- Implement secure bootstrap for resolver endpoints without creating a DNS recursion loop or leaking bootstrap queries outside the intended route.
- Keep provider-specific filtering/profile behavior explicit and user-visible.

## 3. Resolver health and automatic failover

- Maintain a configurable resolver pool and health state per provider/endpoint.
- Measure latency, success rate, timeout rate, and availability using appropriate probes.
- Automatically switch to a healthy resolver, apply exponential or bounded backoff to failed endpoints, and periodically retry recovery.
- Respect DNS TTL/cache semantics; distinguish positive and negative caching and invalidate stale state safely.
- Avoid rapid resolver flapping with thresholds, hysteresis, and cooldowns.
- Record active resolver, transport, latency, failure reason, switch reason, and failover/recovery events without logging secrets.
- Support manual pinning, automatic selection, and a safe fallback profile.
- Test provider failover during active traffic, network handover, and resolver recovery.

## 4. DNS/IP leak protection and fail-safe behavior

- Verify actual packet routes for DNS and resolver transport; a successful DNS answer alone does not prove it went through AWG.
- Prevent DNS leakage to the physical network during startup, reconnect, tunnel loss, network handover, and shutdown.
- Audit IPv4 and IPv6 routing separately, including AAAA queries, IPv6 default routes, and cases where only one IP family is available.
- Define explicit fail-closed/fail-open behavior for each mode. Do not silently bypass AWG or change the user's network route.
- When secure routing cannot be guaranteed, show a truthful degraded/error state and follow the configured safe policy.
- Add automated leak/route tests and packet-level verification on real devices.

## 5. IPv4/IPv6 and layered diagnostics

- Test DNS resolution separately over IPv4 and IPv6, and report A/AAAA outcomes independently.
- Keep DNS, TCP connect, TLS handshake/certificate, WSS upgrade/data exchange, and MTProto end-to-end results as distinct diagnostic stages.
- Do not label a failure as DNS when DNS succeeded and a later TCP/TLS/WSS/MTProto stage failed.
- Add controlled IPv4/IPv6 fallback and network-change recovery, with clear logs explaining each decision.
- Verify that DNS tests and resolver sockets actually use the intended AWG route.
- Measure latency, time-to-first-byte/response, timeouts, and packet loss where measurable.
- Provide a privacy-safe diagnostic report that redacts keys, tokens, credentials, and personal data.

## 6. MTProto transport manager and recovery

- Complete and validate Native TCP and WSS independently.
- For WSS, separately verify DNS, TCP, TLS handshake/certificate validation, WebSocket upgrade, and bidirectional data exchange.
- For Native TCP, verify socket connection and actual protocol response—not merely a connected socket.
- Use a valid end-to-end MTProto probe (including correct nonce/response validation) before marking a transport healthy.
- Select transports based on end-to-end health, latency, and stability rather than socket-open status alone.
- Implement bounded retries, circuit-breaker recovery, cooldowns, and controlled re-probing without permanent lockout.
- On Wi-Fi/mobile handover, invalidate stale sessions and reconnect without unnecessarily restarting the local listener.
- Track per-DC and per-transport outcomes and expose meaningful failure stages.
- Keep the official Telegram app separate; KSZ remains a local MTProto relay/proxy.

## 7. Reliability of engines and application lifecycle

- Add a watchdog for stalled or unexpectedly exited engines, with bounded restart attempts and backoff.
- Implement crash recovery and deterministic cleanup of sockets, workers, listeners, and native processes.
- Make start/stop/restart operations idempotent and safe under rapid user actions or Android lifecycle changes.
- Recover cleanly after process death, device sleep/wake, permission changes, and network handover.
- Avoid restart storms, orphaned workers, port conflicts, and stale "connected" states.
- Monitor battery and resource use; use adaptive probe intervals and avoid unnecessary background polling.

## 8. Configuration, data safety, and diagnostics

- Preserve the current database, settings compatibility, UI flows, and working functionality; use migrations only when genuinely required.
- Add tested database migrations and rollback/recovery strategy before schema changes.
- Provide configuration backup/restore with validation and compatibility checks.
- Store secrets using Android-appropriate secure storage; never write keys, tokens, credentials, or sensitive config values to logs or diagnostic exports.
- Keep persistent event logging bounded, rotated, copyable, and exportable to TXT.
- Add a redacted diagnostic bundle with app/build/device/network state and relevant event history.
- Make engine updates/version compatibility explicit and verify bundled binaries before use.
- Handle corrupt, missing, or incompatible configuration without destroying the last known-good settings.

## 9. Routing and future transport extensions

- Plan service-aware routing rules for YouTube, Discord, Telegram, Instagram, and other supported services, with clear precedence and conflict handling.
- Explore split routing only after core TUN routing and leak protection are stable.
- Future compatibility investigation: SOCKS5, HTTP CONNECT, and additional MTProxy transport options over AmneziaWG.
- Treat these as a later phase; do not destabilize the current MTProto relay, DNS manager, or existing engines to add them.
- Keep any third-party service credentials isolated, securely stored, and out of logs.

## 10. UI and user controls

- Show truthful VPN/TUN, DNS provider/transport, resolver health, latency, MTProto transport, and recovery state.
- Show automatic-switch and recovery reasons in understandable language.
- Provide Auto and manual modes, resolver selection/pinning, and clear controls without silently overriding user choices.
- Keep service-specific controls and diagnostics understandable; distinguish "socket connected" from "service verified".
- Preserve current UI flows and settings; make new options additive and backward-compatible.
- Provide a clear safe/degraded state when a component is unavailable instead of a misleading green connected indicator.

## 11. Validation, compatibility, and release gates

- Add unit, integration, regression, and packet-level tests for TUN processing, DNS parsing/interception, resolver selection, failover/backoff/recovery, bootstrap, IPv4/IPv6, AWG routing, loop/leak prevention, and MTProto end-to-end behavior.
- Add lifecycle tests for engine crashes, cancellation, repeated start/stop, network handover, and process recreation.
- Run regression checks before every APK build and keep CI failures visible; do not weaken tests just to obtain a green build.
- Test Android 7+ compatibility, including the primary Xiaomi 15T / Android 16 setup and available secondary Android/network combinations.
- Test on both Wi-Fi and mobile networks and during transitions between them.
- Verify real end-to-end behavior; unit tests or a green build alone do not prove Telegram connectivity, resolver routing, or leak protection.
- Ship an APK only after the corresponding workflow succeeds, the artifact is verified against the intended commit, and core regression checks pass.

## 12. Suggested implementation order

1. Stabilize and verify the current build and AWG handover fix.
2. Inspect the real TUN/native packet path and document its lifecycle and routing.
3. Integrate packet processing and DNS interception into the existing AWG path.
4. Implement DNS Manager with a small verified provider set and secure bootstrap.
5. Add resolver health, automatic failover, caching, and provider expansion.
6. Add DNS/IP leak protection and explicit fail-safe behavior.
7. Complete layered DNS → TCP → TLS → WSS → MTProto diagnostics.
8. Complete MTProto end-to-end transport selection and recovery.
9. Add watchdog, crash recovery, backup/restore, and lifecycle hardening.
10. Add service-aware/split routing and investigate SOCKS5, HTTP CONNECT, and extra MTProxy options.
11. Finish UI polish, battery/resource optimization, and broader device validation.

## Non-goals and constraints

- Do not add TDLib.
- KSZ remains a local MTProto relay/proxy; the official Telegram app remains separate and uses the local proxy. Do not store or process Telegram account credentials, authorization, or messages.
- Do not replace the existing AmneziaWG VPN interface with a second VPN service.
- Do not break or silently replace the current database, settings, or core functionality.
- Do not silently route traffic outside AWG as a fallback.
- Keep PR #3 as a draft until the user explicitly authorizes merging.

## Current implementation status

This roadmap records agreed work, not completed implementation. The DNS provider pool, full TUN DNS interception, DNS leak protection, and the reliability additions above are not yet implemented as a complete feature set. The existing packet-classification pipeline must first be connected to the real TUN packet path after that path is inspected. Native TCP/WSS and MTProto transport health must be judged by end-to-end protocol checks, not socket connection alone.
