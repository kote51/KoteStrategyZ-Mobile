# Telegram Multi-Transport Engine

Status: implementation plan / branch bootstrap  
Branch: `feature/telegram-multi-transport-engine`  
Base: `eab249775bd806ed5deda1e8796fc9d13f5472ab`  
Created: 2026-12-10

## Goal

Add four independently testable Telegram connectivity paths without changing the known-good 0.7.1 backup branch or the existing YouTube/Discord service routes:

1. **Native MTProto relay** — retain and repair the current KSZ loopback relay and its TCP upstream.
2. **TDLib backend** — evaluate and integrate TDLib as a complete Telegram client engine, not pretend it is a drop-in socket transport. This is a separate architecture path because TDLib owns Telegram authorization/session state and normally serves an application UI/API.
3. **MTProxy path** — support an explicitly configured, trusted upstream Telegram MTProxy endpoint/secret. Do not silently use public proxy lists or invent credentials. Confirm whether the intended product is (a) Telegram app configured to use a proxy, or (b) a KSZ-managed local relay chained to a remote MTProxy; these are different implementations.
4. **TLS WebSocket (WSS) path** — retain the existing connector, instrument TLS and HTTP Upgrade separately, and validate the actual binary MTProto stream after upgrade.

A single coordinator may select among compatible relay transports. TDLib remains a separate client backend unless a supported integration boundary is proven.

## Evidence from 2026-12-10 device log

Observed:
- DNS resolution succeeds for Telegram WebSocket hostnames.
- Outbound sockets bind to the AWG VPN and source verification reports `172.16.0.2`.
- TCP connect to DC fallback addresses succeeds.
- Some fallback sockets receive bytes (`stage=first_byte result=received`).
- WSS logs shown reach `stage=connect`, but do not show successful TLS completion or HTTP 101 Upgrade.
- Local health probes fail with `SocketTimeoutException` after 25 seconds.
- Some client sessions start and then close.

Not proven:
- That received bytes constitute a valid MTProto server response.
- That the relay's crypto/session transformation is correct.
- That TCP is a healthy Telegram transport merely because connect succeeds.
- That the race loser is closing the winner; this needs a deterministic test/review.

## Architecture constraints

- Keep the 0.7.1 baseline branch untouched.
- Do not change the default routes for YouTube, Discord, or other services.
- Keep Telegram transport experiments isolated behind a feature flag / explicit setting until device-tested.
- No parallel duplicate Telegram sessions for a single local client unless the protocol/session model explicitly supports it.
- Do not treat TCP connect, first byte, local listener bind, or SOCKS greeting as end-to-end Telegram health.
- Health must progress through named stages: DNS -> VPN socket bind/source verification -> TCP connect -> TLS (for WSS) -> HTTP Upgrade (for WSS) -> MTProto framing/handshake or authenticated TDLib connectivity.
- Every attempt must have a bounded deadline, one owner for socket closure, structured failure reason, and cancellation that closes blocking sockets.
- Keep per-transport backoff and last-known-good state; use hysteresis to avoid flapping.
- Never store private keys, MTProxy secrets, Telegram auth keys, or user configuration secrets in Git or CI logs.

## Proposed interfaces

The first implementation milestone should introduce small internal contracts, not a premature universal abstraction:

- `TelegramTransportId`: NATIVE_TCP, WSS, MTPROXY.
- `TelegramTransportAttempt`: transport id, DC/host, start time, stage, outcome, duration, failure category.
- `TelegramTransportHealth`: CONNECTED is not HEALTHY; only a validated protocol-level response can be HEALTHY.
- `TelegramTransportCoordinator`: serialized selection, cancellation, cooldown, last-known-good and rollback.
- TDLib integration is tracked separately as `TelegramClientBackend`, not `TelegramTransportId`.

The exact Kotlin package/module location must follow the actual Gradle module layout discovered during implementation. Do not assume `android-adapter` is a standalone Gradle module; current `settings.gradle.kts` only includes `:core`.

## Implementation progress

### Implemented on 2026-12-10
- Added a portable core model for Native TCP, WSS, and MTProxy transport identities; TDLib is explicitly modeled as a separate Telegram client backend.
- Added attempt stages/outcomes and a strict health rule: TCP connect and WebSocket Upgrade are not end-to-end healthy; only a validated MTProto response qualifies.
- Added deterministic configured/cooldown-aware fallback ordering with last-known-good preference.
- Added unit tests for candidate ordering and protocol-level health classification.
- Replaced the Native TCP vs WSS connection race with sequential WSS-first, Native-TCP-second attempts. The previous race could select TCP immediately after its connect completed, before WSS finished TLS/Upgrade, and cancellation did not guarantee that a blocking losing socket was closed.
- Centralized aggregate backoff in the coordinator path to avoid counting one failed attempt twice.

This is a first implementation slice, not a completed multi-transport release. The Android relay still treats a successful transport connection as a selectable candidate; protocol-level health must be tied into session/probe state before last-known-good persistence is enabled.

## Work plan

### Phase 0 — baseline and source audit
- Keep the 0.7.1 backup branch unchanged.
- Audit current `MtProtoProxyServer`, `MtProtoTlsWebSocketConnector`, `MtProtoCryptoSession`, `MtProtoProxyHealthProbe`, and relay service lifecycle.
- Trace who closes the client session and both transport-race candidates.
- Add deterministic unit tests for winner/loser ownership, cancellation, EOF, half-close, and session teardown.
- Fix probe semantics so it validates a protocol-level response, not merely a local port or TCP connect.

### Phase 1 — Native TCP and WSS correctness
- Add explicit stage events: DNS, bind, connect, TLS handshake, HTTP Upgrade, first frame, MTProto response.
- Validate WebSocket Upgrade response (HTTP 101 and required headers) and binary framing.
- Validate MTProto transport framing and crypto/session response using test vectors or a controlled test harness.
- Ensure exactly one transport is transferred to the session; losing attempts close only their own resources.
- Add end-to-end timeout and socket-close cancellation.

### Phase 2 — MTProxy
- Define a secure user import flow for server, port, and secret; redact secret from UI, logs, crash reports, and exports.
- Determine whether to configure the Telegram app directly or implement a local-to-remote MTProxy chain. Do not conflate these.
- Add endpoint validation, timeouts, explicit trust warning, and protocol-level health checks.
- No public proxy aggregation or silent fallback.

### Phase 3 — TDLib feasibility and integration
- Review current official TDLib Android distribution, ABI coverage, minimum Android/API requirements, licensing, native library size, and maintenance status.
- Prototype in an isolated module/branch or sample app first.
- Keep TDLib authorization/session data separate and encrypted; do not copy existing app secrets.
- Integrate only if the product requirement is to provide Telegram client functionality. TDLib is not a transparent replacement for the current local MTProto proxy server.

### Phase 4 — coordinator and device acceptance
- Add user-visible transport mode: Auto / Native TCP / WSS / MTProxy (TDLib only if its separate client backend is adopted).
- In Auto mode, try only configured and eligible paths, sequentially by default; do not race stateful protocol sessions.
- Test on Xiaomi 15T Android 16 and Redmi Note 12, MegaFon and T2; then Rostelecom Wi-Fi.
- Acceptance: Telegram login/connectivity and message exchange work; 30-minute stability; reconnect after network handover; no regressions in YouTube/Discord; no physical-network leakage around AWG.
- Keep the 0.7.1 artifact and branch as rollback baseline.

## Initial success criteria

The first code change is not considered a fix until:
1. Native TCP/WSS ownership and shutdown are deterministic.
2. The health probe distinguishes TCP reachability from actual MTProto protocol success.
3. Tests prove the race winner remains open and the loser cannot close it.
4. Existing core and Android CI checks pass.
5. The known-good backup branch and non-Telegram service routing remain unchanged.


## Implementation update — 2026-12-11

### Added after the initial branch bootstrap
- Native TCP and WSS candidates now run a disposable end-to-end req_pq probe and must return a matching resPQ nonce before they can become last-known-good. A TCP connect, TLS handshake, WebSocket 101, or 64-byte obfuscated2 handshake alone is not enough.
- The probe connection is closed after validation; the selected transport is opened again with fresh local/upstream cipher state for the real Telegram client. This avoids leaking the probe's AES-CTR counters or nonce into the user's session.
- The end-to-end probe has an 8-second bounded response wait. A failed candidate is closed before the next configured candidate is tried.
- Last-known-good transport is updated only after the disposable resPQ check and a fresh session's obfuscated2 handshake. It is currently in-memory for the lifetime of the relay service, not persisted across process restarts.
- Added an MTProxy upstream crypto session with independent AES-CTR state and MTProxy-specific obfuscated initialization. Supports 16-byte secrets and the dd padded-intermediate prefix. The upstream secret is never written to event logs.
- Added user-entered MTProxy host/port/secret configuration, validated before saving and encrypted with AES-GCM under a separate Android Keystore key. The relay uses the configured MTProxy only as an explicit candidate; no public proxy list or default endpoint is bundled.
- The relay routes MTProxy upstream sockets through the active AmneziaWG network and verifies the VPN source address, like the direct Telegram candidates.
- The MTProxy dd mode is accepted only when the local Telegram client uses padded-intermediate framing; framing translation is not implemented. Fake-TLS (ee-prefixed) secrets are not supported yet.

### Remaining gates
- MTProxy has not yet been tested against a real user-supplied server on the Xiaomi device. Do not mark it production-ready until resPQ, login, message exchange, media, reconnect and handover tests pass.
- Native TCP and WSS end-to-end selection are implemented but still require physical-device acceptance on both Rostelecom Wi-Fi and mobile networks.
- TDLib remains a separate TelegramClientBackend, not a relay transport. Integrating it means embedding a full Telegram client with its own UI, authorization and encrypted local database; it is not required for the existing external Telegram app to use KSZ routing. Do not add its native libraries to the VPN APK until that product choice is explicit.
