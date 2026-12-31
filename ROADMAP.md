# KSZ Roadmap

Branch: `work/ksz-45-mtproto-route-modes` (active development; `main` remains unchanged).  
Historical baseline: `9f844c71a4b0b6c642544a0d9d94339e7f3906ff` (KSZ 44 integration).  
Status: actively tracked roadmap. All unchecked items remain planned until verified. The previous `main` is preserved as `backup/main-before-ksz44-2026-12-14`.

## Work tracking rules

Use the checkboxes below to track implementation status:

- `[ ]` Planned / not started.
- `[~]` In progress; code or investigation has started, but acceptance criteria are not yet met.
- `[x]` Implemented and verified; the required tests and evidence are recorded.

Only mark an item `[x]` when its stated acceptance criteria pass. A code change, successful compilation, or green unit test alone is not enough for network, routing, security, privacy, or lifecycle claims. Record supporting commit/PR, CI run, relevant test results, and real-device/network verification where applicable. If a regression appears, return the item to `[~]` or `[ ]`. Mark sub-items independently; do not mark a whole section complete while required sub-items remain open.


## 0. Stabilize the current build (first priority)

- [x] Preserve the pre-integration main branch as `backup/main-before-ksz44-2026-12-14` before moving `main` to the KSZ 44 integration.
- [x] Set `main` to integration commit `9f844c71a4b0b6c642544a0d9d94339e7f3906ff`; verify that `main` and `work/ksz-44-next` point to the same commit at the time of integration.
- [x] Complete pre-merge Android engine CI and portable core tests for the integration candidate.
- [x] Complete post-switch portable core workflow for the new `main` (run `49391918318`).
- [x] Complete post-switch Android engine workflow for `main` (run #2119, `49394530018`); Android source compilation and all required CI steps succeeded. APK assembly, signing, and upload were skipped by design because `build_apk=true` was not selected.
- [ ] Run a manual APK build with `build_apk=true`; verify universal and ABI-specific artifacts, signing certificate, alignment, checksums, and source commit before calling the build a release candidate.
- [~] Validate AWG underlay handover and MTProto recovery on real devices; automated wiring tests do not replace Wi-Fi/mobile acceptance.
- [ ] Complete real-device installation, startup, service access, reconnect, and rollback acceptance on Android 9+ and current Android versions.

Historical note: an earlier APK artifact from commit `a431f22ba72ef3676f21982bc00cc8b4b06f76e5` is not an artifact of the current `main` commit and must not be presented as the current build. APK assembly in the current Android workflow is opt-in and does not run during ordinary CI.

## 1. TUN integration in the existing AmneziaWG path

- [x] Inspect and identify the actual packet-processing loop and native `hev-socks5-tunnel` integration point before changing code. Audit recorded in `docs/TUN_AWG_PACKET_PATH_AUDIT.md`: the pinned AWG Go loop reads outbound packets in `device/send.go:RoutineReadFromTUN()` and writes decrypted inbound packets in `device/receive.go`; the Android TUN FD is passed through `awgTurnOn()`. ByeDPI/hev owns a separate, mutually exclusive `VpnService`; it is not the AWG packet loop.
- [~] Integrate classification into real TUN packet processing. A native Go flow classifier is invoked in RoutineReadFromTUN() before AllowedIPs peer lookup; it parses IPv4/IPv6 TCP/UDP flows and consumes validated DoH A/AAAA answers into a bounded TTL cache. The versioned catalog decoder, atomic snapshot replacement, and generated Android GoBackend → JNI → active Device entry point are present. The Android controller now re-verifies the persisted publisher signature, serializes the canonical native envelope, and applies the last-known-good snapshot after tunnel connect and profile replacement; a static lifecycle regression guard covers both call sites. Catalog source/expiry metadata and device acceptance remain pending. The static guard proves source wiring only; it does not prove runtime signature handling, classifier decisions, or packet routing on Android. The decision remains observational (no DIRECT forwarding or route enforcement).
- [~] Add bounded asynchronous UDP DoH workers and a bounded gVisor TCP DNS stack inside the existing AWG packet path, with cancellation and AWG shutdown cleanup. General packet-classification integration, whole-path backpressure, and full restart-state acceptance remain pending.
- [~] Intercept UDP/TCP port 53 at the AWG packet boundary and forward DNS messages through the bounded DoH proxies. The AWG Go runtime uses a per-tunnel two-provider primary/backup selector with route-gated bootstrap, per-provider timeouts, failover, and bounded backoff. Manual provider pinning is outside the release scope; the portable Kotlin health classes are not wired into the live resolver.
- [x] Preserve the existing VPN ownership and traffic path: DNS interception is patched into the existing AmneziaWG userspace TUN loop; no second independent Android `VpnService` or TUN interface is introduced.
- [~] Require a matching DoH socket tuple whose opening SYN was observed at the AWG TUN reader, and fail closed when that TUN-entry proof is absent. Peer egress and physical-interface leak absence are not yet proven.
- [~] Exclude internal DoH resolver TCP/443 bootstrap flows from DIRECT classification in the AWG TUN hook; Cloudflare/Google bootstrap destinations are conservatively kept on the AWG peer path. Regression coverage rejects unrelated IPs and ports. This prevents classifier-induced recursion; physical packet-path acceptance remains pending.
- [~] Non-DNS packets continue through the existing AWG packet path in the patch; full device-level regression and traffic-preservation acceptance remain pending.
- [~] Implement bounded IPv4/IPv6 UDP and TCP DNS parsing/forwarding, selected fragment tracking, malformed-frame rejection, and MTU-aware response handling. Unsupported IPv6 extension/fragment cases and complete device-level acceptance remain pending.
- [~] Add a clear TUN state machine and watchdog for a stalled packet loop, without creating competing restart loops. Pinned-source audit (AmneziaWG Android / Go v3.1.20260814) confirms the Android TUN FD is transferred to CreateUnmonitoredTUNFromFD, set nonblocking, and read through Go's FD poller; an idle reader is therefore expected. RoutineReadFromTUN already closes the Device on terminal read errors (while treating tun.ErrTooManySegments as recoverable), and Device.Close closes the TUN before joining the reader. Added an Android CI regression guard for this ownership/error/shutdown ordering. No idle-time watchdog or automatic restart is added: a separate liveness signal/state machine and device fault-injection evidence are still required.

## 2. Minimal DNS-over-HTTPS provider pool (ADR-0009)

Release scope is deliberately limited to one primary resolver and one automatic backup. This is a reduction in provider choices, not a reduction in route or DNS safety requirements.

- [x] Keep Cloudflare DoH as primary and Google Public DNS DoH as the only automatic backup in mirrored Android and AWG Go catalogs; parity and deterministic primary/backup regression contracts are wired into Android Engine CI.
- [~] Verify both endpoints on target Wi-Fi and cellular networks, including literal bootstrap reachability, TLS hostname verification, TUN-observed route proof, and deterministic primary-to-backup failover. Source-level TLS, route-proof, response-validation and failover checks are in CI; physical Wi-Fi/cellular reachability and packet-capture acceptance remain open.
- [x] Defer Quad9, AdGuard, Comss.one, Zapret DNS, Control D, NextDNS, DNS4EU, and other provider additions from the current release scope.
- [x] Keep DoH as the only encrypted DNS transport in this release; DoT and DoQ are deferred.
- [x] Do not expose manual resolver pinning, provider-specific profiles, or a provider catalog manager in the release UI; selection is automatic.
- [~] Preserve bounded request timeouts, fail-closed behavior, route-consistent bootstrap, DNS response validation, and no plaintext/cross-route fallback. Runtime uses literal bootstrap addresses, TLS hostname verification, TUN-observed SYN proof, bounded attempts, strict DNS response validation, and fail-closed packet handling; physical-interface capture and unsupported-path boundary verification remain open.


## 3. Resolver health and automatic failover (minimal two-provider scope)

- [~] Maintain a configurable resolver pool and health state per provider/endpoint. The live AWG Go resolver has a per-tunnel provider manager with failure counts, bounded cooldown, and measured latency; the separate portable Kotlin health controller is not wired into the live resolver.
- [~] Accept measured latency and success/failure into provider health. Live AWG queries and the lifecycle-scoped AWG probe worker update Go provider health; each probe uses the AWG-bound, TUN-SYN-proven DoH transport with a bounded timeout. A persisted probe-history/timestamp surface and wiring of the separate Kotlin controller remain pending.
- [~] Implement AWG runtime healthy-provider selection, live query failover, bounded exponential cooldown, and retry admission. A lifecycle-scoped active probe now checks each routed provider after a 15-second initial delay and then every 60 seconds; underlay-generation changes fence stale results and successful probes do not steal active-provider selection. Persisted cross-session health, user-visible probe history, and physical handover/failover validation remain pending.
- [~] Respect DNS TTL/cache semantics; distinguish positive and negative caching and invalidate stale state safely. The shared AWG UDP/TCP DoH query path now has a bounded positive/negative response cache: positive answers use answer TTL, NXDOMAIN/NODATA require SOA and use min(SOA TTL, SOA MINIMUM), transient errors/zero TTL/negative responses without SOA are not cached, cache hits restore transaction IDs and decrement RR TTLs, and expired entries use monotonic time. Tests cover NXDOMAIN, NODATA, SOA MINIMUM versus RR TTL, zero TTL, transient errors, expiry, and bounded capacity. Underlay-generation invalidation and full device/RFC edge-case acceptance remain open.
- [~] Add failure/recovery sample thresholds and cooldowns to the portable policy; active-traffic hysteresis validation remains pending.
- [~] Record active resolver, transport, latency, failure reason, switch reason, and failover/recovery events without logging secrets. The AWG Go provider manager now retains a bounded 64-event in-memory history with timestamps, provider IDs, outcomes, reason codes, latency, cooldown deadline, active provider, and switch marker; snapshots are defensive copies and records contain no DNS names or payloads. Cross-session persistence and user-visible history UI remain open.
- [x] Defer manual provider pinning and provider-specific UI; release behavior is automatic primary/backup selection only (ADR-0009).
- [ ] Test provider failover during active traffic, network handover, and resolver recovery.

## 4. DNS/IP leak protection and fail-safe behavior

- [~] Patch the pinned Android AWG backend to route IPv6 through the existing TUN when no IPv6 default peer route exists; physical IPv6 fallback is disabled. Real-device and per-app exclusion verification remain pending.
- [~] Add host routes for configured Android system DNS servers into the AWG TUN; arbitrary hard-coded DNS and app-owned DoH/DoT remain outside this narrow guard.
- [ ] Verify actual packet routes for DNS and resolver transport; a successful DNS answer alone does not prove it went through AWG.
- [ ] Prevent DNS leakage to the physical network during startup, reconnect, tunnel loss, network handover, and shutdown.
- [~] The pinned AWG GoBackend VpnService owns lifecycle-scoped callbacks for the app default network and physical `NET_CAPABILITY_NOT_VPN` networks. It fingerprints the default network/capabilities/link properties plus validated physical underlays, then forwards changed snapshots through JNI into the existing AWG Go Device. The native handover hook advances a generation, clears one-shot DoH SYN proofs, cancels prior UDP/TCP DoH resolver contexts, and serializes final UDP DNS TUN writes against invalidation. The dual-callback implementation passed Go tests, static integration checks, and Android source compilation in run `49657363832`. Real Wi-Fi/mobile packet-capture acceptance remains pending, so this is not yet a leak-free guarantee.
- [ ] Audit IPv4 and IPv6 routing separately, including AAAA queries, IPv6 default routes, and cases where only one IP family is available.
- [~] Add a pure fail-closed/fail-open DNS route policy that blocks unknown/unverified routes when FAIL_CLOSED is selected; packet-boundary enforcement and user mode integration remain pending.
- [~] The route policy now returns explicit degraded reasons/actions; UI reporting and enforcement in the live TUN path remain pending.
- [~] UDP DNS interception rejects fragmented datagrams; TCP/53 has bounded fragment tracking and keeps out-of-order/overflow sets on the ordinary AWG path. Safe fail-closed handling for arbitrary DNS fragments and non-DNS regression coverage remain pending.
- [~] Prepare the physical-device DNS/IPv6 acceptance matrix in `docs/DNS_IPV6_DEVICE_ACCEPTANCE.md`; execution and packet-capture evidence remain pending.
## 5. IPv4/IPv6 and layered diagnostics

- [~] Existing Network Lab probes DNS separately on IPv4 and IPv6; explicit record-level A/AAAA reporting and real-device acceptance remain pending.
- [~] Existing Network Lab records DNS, TCP, and TLS/certificate stages independently and now tags the first failed stage; WSS/MTProto stage integration and real-device acceptance remain pending.
- [ ] Do not label a failure as DNS when DNS succeeded and a later TCP/TLS/WSS/MTProto stage failed.
- [ ] Add controlled IPv4/IPv6 fallback and network-change recovery, with clear logs explaining each decision.
- [ ] Verify that DNS tests and resolver sockets actually use the intended AWG route.
- [ ] Measure latency, time-to-first-byte/response, timeouts, and packet loss where measurable.
- [ ] Provide a privacy-safe diagnostic report that redacts keys, tokens, credentials, and personal data.


Implementation note (2026-12-15): the pinned AWG TUN path now intercepts UDP/53 and TCP/53 into a bounded local DNS-over-HTTPS path, and DoH bootstrap sockets require a matching outbound SYN observed at the AWG TUN boundary. UDP/TCP DNS worker shutdown is tied to AWG lifecycle, and configured system DNS resolvers receive explicit host routes. These are source/CI-verified mechanisms, not proof of leak freedom: arbitrary hard-coded DNS destinations, fragmented UDP DNS, unsupported IPv6 extension/fragment cases, app-owned DoH/DoT, per-app exclusions, and physical-network handover still require explicit handling and real packet-capture validation. `DnsLeakProtectionPolicy` remains a pure policy foundation rather than a user-integrated live packet gate. `NetworkDiagnostics` probes the selected physical Android Network, not the AWG tunnel; preserve that distinction until route evidence is available.

## 6. MTProto transport manager and recovery

- [~] Complete and validate Native TCP and WSS independently. The local listener, MTProto handshake path, WSS/TLS connector, physical-network binding, and route selection are present; independent transport acceptance, end-to-end Telegram use, and real-device validation remain open.
- [ ] For WSS, separately verify DNS, TCP, TLS handshake/certificate validation, WebSocket upgrade, and bidirectional data exchange.
- [ ] For Native TCP, verify socket connection and actual protocol response—not merely a connected socket.
- [ ] Use a valid end-to-end MTProto probe (including correct nonce/response validation) before marking a transport healthy.
- [ ] Select transports based on end-to-end health, latency, and stability rather than socket-open status alone.
- [ ] Implement bounded retries, circuit-breaker recovery, cooldowns, and controlled re-probing without permanent lockout.
- [ ] On Wi-Fi/mobile handover, invalidate stale sessions and reconnect without unnecessarily restarting the local listener.
- [ ] Track per-DC and per-transport outcomes and expose meaningful failure stages.
- [ ] Keep the official Telegram app separate; KSZ remains a local MTProto relay/proxy.

### Current MTProto recovery and no-AWG startup — in progress (2026-12-17)

- [~] AUTO runs bounded parallel TCP/443 probes over the exact validated physical Network and exact KSZ AWG Network, verifies each socket's source route, and selects the first successful candidate. Source-level regression coverage exists; latest Android Engine CI is running on commit `578fdcc564fef365b5b667bbaea5bedc68833e4a` (run `50146911444`), and real Wi-Fi/mobile acceptance remains pending.
- [~] Replace permissive half-open retry admission with a monotonic-clock breaker: one half-open attempt after the full wait, exponential reopening capped at 30 seconds, and a five-second half-open guard.
- [~] Make the default upstream path deterministic: sequential WSS endpoint probes followed by Native TCP, with negative address caching disabled in simple mode.
- [~] Reset circuit state, sticky transport decisions, and negative address cache after AWG connection, underlay changes, and AWG route recovery.
- [~] Emit dc_unreachable only after a real upstream attempt; report skipped work separately with a reason and remaining cooldown.
- [~] Verify virtual-clock 29s/31s, handover-reset, empty-candidate, and single-half-open behavior; retain the focused regression tests and require the latest Android Engine CI run to complete.
- [ ] Verify the acceptance log on Xiaomi 15T over one stable mobile underlay for at least 60 seconds.

### Local MTProto startup without mandatory AmneziaWG — in progress (ADR-0008)

- [~] Default a fresh install to `AUTO`: prefer a verified AWG route; otherwise use only a validated physical Android Network for WSS/TLS. Existing explicitly saved route modes remain unchanged.
- [~] Start the loopback MTProto foreground service directly from the Telegram card, without requiring the AWG tunnel to be active; wait for the listener-ready signal before opening the Telegram proxy deep link.
- [~] Keep native direct TCP fallback opt-in; `DIRECT_WSS` remains WSS-only and ambiguous/unvalidated physical networks fail closed.
- [ ] Verify Telegram import, authorization, messages/media, reconnect, Wi-Fi-only, mobile-only, and Wi-Fi/mobile handover on physical devices. CI/static checks do not prove Telegram service access.

## 7. Reliability of engines and application lifecycle

- [ ] Add a watchdog for stalled or unexpectedly exited engines, with bounded restart attempts and backoff.
- [ ] Implement crash recovery and deterministic cleanup of sockets, workers, listeners, and native processes.
- [ ] Make start/stop/restart operations idempotent and safe under rapid user actions or Android lifecycle changes.
- [ ] Recover cleanly after process death, device sleep/wake, permission changes, and network handover.
- [ ] Avoid restart storms, orphaned workers, port conflicts, and stale "connected" states.
- [ ] Monitor battery and resource use; use adaptive probe intervals and avoid unnecessary background polling.

## 8. Configuration, data safety, and diagnostics

- [ ] Preserve the current database, settings compatibility, UI flows, and working functionality; use migrations only when genuinely required.
- [ ] Add tested database migrations and rollback/recovery strategy before schema changes.
- [ ] Provide configuration backup/restore with validation and compatibility checks.
- [~] Store secrets using Android-appropriate secure storage; AWG profiles and MTProto shared secrets use app-private Android Keystore AES-GCM stores. Audit and migrate remaining sensitive settings; never write keys, tokens, credentials, or sensitive config values to logs or diagnostic exports.
- [~] Keep persistent event logging bounded, rotated, copyable, and exportable to TXT. The journal is capped at 128 KiB with a 96 KiB retained tail; latest diagnostic report is atomically replaced and bounded. Credential, bearer-token, URL-query-secret, and private IPv4 redaction is covered by source-level CI guards; runtime privacy testing remains pending.
- [ ] Add a redacted diagnostic bundle with app/build/device/network state and relevant event history.
- [ ] Make engine updates/version compatibility explicit and verify bundled binaries before use.
- [ ] Handle corrupt, missing, or incompatible configuration without destroying the last known-good settings.

## 9. Country-aware and service-aware split routing

Target behavior: **Russian apps and Russian destinations use the physical network directly; foreign apps/services and destinations restricted on the Russian network use AmneziaWG.** This is a routing policy, not a promise that an app cannot detect Android's system-level active VPN.

- [~] Define explicit route outcomes and precedence. `DestinationRoutePolicy` returns DIRECT, AMNEZIA_WG, or BLOCK with a reason; unknown destinations default to AMNEZIA_WG. Separate user-facing route classes and live route application remain pending.
- [ ] Add a package catalog for known Russian and foreign apps, keyed by Android package name and app-signature identity where available; do not classify by display name alone.
- [~] Add a separately versioned destination catalog for verified domains/CIDRs, with source, update time, expiry, integrity validation, and rollback to the last-known-good snapshot. Portable GeoIP/GeoSite matcher added for IPv4/IPv6 longest-prefix CIDRs and FULL/DOMAIN/KEYWORD domain rules; V2Fly/v2ray protobuf binary ingestion now decodes geoip.dat and geosite.dat, including FULL/DOMAIN/KEYWORD/REGEX rules and typed attributes; signed/versioned delivery, expiry/rollback, and TUN integration remain pending.
  - Native Go now has a version-1 JSON snapshot decoder with a 16 MiB bound, exact-payload SHA-256 integrity check, strict field validation, and atomic catalog+route-policy replacement. Go regression tests cover successful application, digest rejection, unsupported versions, size limits, and preservation of the active snapshot on invalid policy. The wire contract is documented in docs/GEO_CATALOG_NATIVE_WIRE.md. This is not publisher authentication: signed catalog verification, Android serialization/JNI delivery, production datasets, expiry/rollback, and live-device validation remain pending.
- [ ] Keep app classification and destination classification separate: a Russian app may contact foreign/restricted endpoints, and a foreign app may use Russian endpoints.
- [~] Implement deterministic precedence: user override > service override > GeoSite tag override > country override/default > unknown safe default. Portable `DestinationRoutePolicy` and tests are added; package/app-signature rules, rule IDs, privacy-safe event logging, and native enforcement remain pending.
- [~] Provide per-app DIRECT / VPN / AUTO controls. A first package-level AWG include/exclude picker is implemented; per-app route presentation, explicit AUTO state, and real-device validation remain. On Android, package-level allow/disallow rules apply to the whole app; document this limitation in the UI.
- [ ] For mixed apps, route individual connections by destination only after the existing AWG TUN packet path is integrated. Do not claim domain-level split routing from package exclusions alone.
- [~] Build destination classification with DNS/IP association and bounded TTL-aware caches; account for shared CDNs, IP reuse, IPv4/IPv6, DNS-over-HTTPS, encrypted ClientHello/ECH, QUIC, and applications with hard-coded IPs. Portable GeoIP/GeoSite matchers handle IPv4/IPv6 CIDR longest-prefix lookup and FULL/DOMAIN/KEYWORD/REGEX rules; bounded V2Fly protobuf decoders and binary fixtures are added. The portable packet pipeline associates DNS A/AAAA answers with later IP flows using bounded TTL/network-generation state and returns GeoIP/GeoSite results, including DNS-attributed QUIC flows. `DestinationRoutePolicy` adds deterministic user/service/GeoSite/country precedence and an unknown-to-AWG safe default. A native Go classifier is now invoked from the existing AWG outbound TUN reader and can produce country/GeoSite/service route candidates using DNS-derived IP attribution. Its validated, atomically replaced route-policy snapshot now matches the portable precedence (service override > GeoSite override > country policy > unknown safe default); tests exercise a DNS-attributed YouTube service override over an RU country result and reject invalid policy replacement atomically. The hook explicitly separates candidate from applied route: DIRECT and BLOCK candidates remain on the AWG path until their physical-network forwarder/block adapter exists; tests guard against accidental bypass. Still pending: Android runtime loading of signed production catalogs and user policy, physical-network DIRECT forwarding, BLOCK enforcement, route-consistent DNS, ECH/app-DoH uncertainty handling, and live route/leak acceptance. Unknown or ambiguous destinations must follow the configured safe default.
- [~] Build the per-socket physical Android Network binding foundation: `KszPhysicalNetworkSocketBinder` now accepts an exact validated physical `Network`, generation, and `FileDescriptor`, rejects VPN/unvalidated/stale/mismatched bindings, and verifies source addresses against LinkProperties. Static contract test is wired into Android engine CI. The AWG lifecycle now publishes one unambiguous validated Network and generation. The Kotlin JNI-facing adapter duplicates the native caller's FD with ParcelFileDescriptor.fromFd(), binds/closes only the duplicate, and leaves the original with Go; static tests enforce this boundary. The prepare-engine step places the public Kotlin binder in `:awg-tunnel` (not `:app`, avoiding a module cycle); the patched Go JNI facade registers it and exposes a Go entry point that calls bindSocketFd() through an attached JNI thread; Android publishes the selected Network identity/generation into a per-tunnel Go registry. Still pending: wiring this entry point into real DIRECT TCP/UDP flow creation, Go caller close-once enforcement, post-connect source-address proof, and real-device handover tests. DIRECT candidates remain on AWG.
- [~] Enforce DNS route consistency: design now specifies DIRECT_RU queries via the current validated physical Network's DNS (mobile operator DNS or Wi-Fi ISP/router DNS), with optional explicit Yandex DNS profile; VPN_FOREIGN/VPN_RESTRICTED queries stay inside AWG. Actual per-network binding, Yandex profile, IPv4/IPv6 parity, and leak tests remain pending.
- [ ] Add a visible per-app/per-flow route inspector showing DIRECT, AWG, UNKNOWN, and the decision reason; do not expose full browsing history by default.
- [ ] Add fail-safe modes: prefer privacy (unknown -> VPN) or prefer reachability (unknown -> DIRECT), clearly disclose the trade-off, and never silently change the user's choice.
- [ ] Add route conflict detection, bounded policy updates, offline operation using the last-known-good catalog, and rollback if a new ruleset causes connectivity regressions.
- [ ] Test representative Russian apps, foreign apps, restricted services, mixed-domain apps, IPv4/IPv6, Wi-Fi/mobile handover, tunnel loss, DNS leaks, and app restart. Unit tests and green CI are not real-device acceptance.
- [ ] Keep the distinction explicit: direct-routed apps may still detect the Android VPN transport/system state. Do not spoof Android APIs or claim VPN invisibility.
- [ ] Future compatibility investigation: SOCKS5, HTTP CONNECT, and additional MTProxy transport options over AmneziaWG.
- [ ] Keep any third-party service credentials isolated, securely stored, and out of logs.

## 10. UI and user controls

- [~] Show truthful VPN/TUN, DNS provider/transport, resolver health, latency, MTProto transport, and recovery state. Initial AmneziaWG screen summary now distinguishes tunnel/handshake, validated internet reachability, MTProto relay health, and configured MTProto route mode. DNS/DoH is explicitly shown as unverified because end-to-end resolver telemetry is not yet wired; actual transport/latency and recovery-reason telemetry remain pending.
- [~] Show automatic-switch and recovery reasons in understandable language. MTProto persists safe reasons for physical-network changes, AUTO route changes, and route-switch/reselection failures. AWG persists start/handshake/connect outcomes and physical-underlay changes. On a changed, Android-validated physical network, the pinned AWG engine invalidates stale DoH work and route proofs, calls the existing WireGuard `Device.BindUpdate()` to reopen UDP sockets without cycling the VPN/TUN service, and reports refreshed/failed/deferred outcomes separately in AmneziaWG diagnostics. If no validated physical network exists, UDP rebind is deferred until a later network callback. A bounded native retry policy (1/2/4 seconds, maximum three retries) serializes `BindUpdate()` and cancels work on underlay-generation changes or tunnel shutdown. After a successful bind refresh, Android records the prior peer handshake timestamp and checks for a newer handshake for up to 30 seconds; distinct recovered/timeout events are persisted to Diagnostics and the event log. CI and source-level contract checks pass in run `49791166140`. This confirms implementation wiring, not real-device handover acceptance: Wi-Fi → mobile → Wi-Fi, MTProto/DNS continuity, packet-route correctness, and leak checks remain pending.
- [ ] Provide Auto and manual modes, resolver selection/pinning, and clear controls without silently overriding user choices.
- [ ] Keep service-specific controls and diagnostics understandable; distinguish "socket connected" from "service verified".
- [ ] Preserve current UI flows and settings; make new options additive and backward-compatible.
- [ ] Provide a clear safe/degraded state when a component is unavailable instead of a misleading green connected indicator.

## 11. Validation, compatibility, and release gates

- [ ] Add unit, integration, regression, and packet-level tests for TUN processing, DNS parsing/interception, resolver selection, failover/backoff/recovery, bootstrap, IPv4/IPv6, AWG routing, loop/leak prevention, and MTProto end-to-end behavior.
- [ ] Add lifecycle tests for engine crashes, cancellation, repeated start/stop, network handover, and process recreation.
- [ ] Run regression checks before every APK build and keep CI failures visible; do not weaken tests just to obtain a green build.
- [ ] Test Android 9+ compatibility, including the primary Xiaomi 15T / Android 16 setup and available secondary Android/network combinations.
- [ ] Test on both Wi-Fi and mobile networks and during transitions between them.
- [ ] Verify real end-to-end behavior; unit tests or a green build alone do not prove Telegram connectivity, resolver routing, or leak protection.
- [ ] Ship an APK only after the corresponding workflow succeeds, the artifact is verified against the intended commit, and core regression checks pass.

## 12. Suggested implementation order

- [~] 1. Stabilize and verify the current build and AWG handover fix (build/artifact/PR gates verified; physical handover acceptance pending).
- [x] 2. Inspect the real TUN/native packet path and document its lifecycle and routing (Android TUN ownership, FD handoff, outbound Go read loop, inbound TUN write path, and separate ByeDPI/hev VPN ownership documented in `docs/TUN_AWG_PACKET_PATH_AUDIT.md`).
- [ ] 3. Integrate packet processing and DNS interception into the existing AWG path.
- [ ] 4. Implement DNS Manager with a small verified provider set and secure bootstrap.
- [ ] 5. Add resolver health, automatic failover, caching, and provider expansion.
- [ ] 6. Add DNS/IP leak protection and explicit fail-safe behavior.
- [ ] 7. Complete layered DNS → TCP → TLS → WSS → MTProto diagnostics.
- [~] 8. Complete MTProto end-to-end transport selection and recovery. AUTO fresh-install default, independent local relay startup, tap-to-start Telegram card, and physical WSS fallback are implemented with ADR-0008; CI and physical-device acceptance are still required.
- [ ] 9. Add watchdog, crash recovery, backup/restore, and lifecycle hardening.
- [ ] 10. Add service-aware/split routing and investigate SOCKS5, HTTP CONNECT, and extra MTProxy options.
- [~] 11. Finish UI polish, battery/resource optimization, and broader device validation. Cyber Cat dashboard/motion and several allocation/rendering optimizations are implemented and CI-checked; full-device performance measurements and broader device validation remain pending.

## Non-goals and constraints

- [ ] Do not add TDLib.
- [ ] KSZ remains a local MTProto relay/proxy; the official Telegram app remains separate and uses the local proxy. Do not store or process Telegram account credentials, authorization, or messages.
- [ ] Do not replace the existing AmneziaWG VPN interface with a second VPN service.
- [ ] Do not break or silently replace the current database, settings, or core functionality.
- [ ] Do not silently route traffic outside AWG as a fallback.
- [ ] Keep PR #3 as a draft until the user explicitly authorizes merging.

## Current implementation status

This roadmap records agreed work, not completed implementation. The DNS provider pool, full TUN DNS interception, DNS leak protection, and the reliability additions above are not yet implemented as a complete feature set. The existing packet-classification pipeline must first be connected to the real TUN packet path after that path is inspected. Native TCP/WSS and MTProto transport health must be judged by end-to-end protocol checks, not socket connection alone.


## 13. Visual identity, concept art, and UX design

Design direction: **KSZ Cyber Core / Cybernetic Network Intelligence**. Create an original visual identity for KSZ: a futuristic network-control center with a restrained cyberpunk atmosphere. The design must communicate real system state clearly and must not imitate Amnezia, WireGuard, or another product's interface.

- [~] Document the KSZ brand system and audit the existing generated UI in `docs/KSZ_VISUAL_IDENTITY_UX.md`; shared semantic color resources now cover the generated dashboard/DPI shell and are guarded by CI. Kotlin screen tokens, light-theme counterparts, and measured contrast verification remain pending.
- [~] Define the original **Cyber Cat** identity and state language in `docs/KSZ_VISUAL_IDENTITY_UX.md`; a generated vector launcher icon and adaptive/legacy resources already exist via `scripts/apply-cyber-cat-icon.py` and pass CI contract checks. Cinematic concept artwork is exploratory only; final reviewed artwork/export family and in-app state expressions remain pending.
- [~] A branded main dashboard exists via `scripts/apply-premium-ui.py` and passes its ViewBinding/click-handler contract test; compact truthful live indicators for AWG, DNS, MTProto, IP family, and physical underlay are still missing.
- [~] Main-screen local protection, AmneziaWG, and Network Lab/Diagnostics actions are wired and contract-tested. MTProto intentionally remains inside the AmneziaWG screen (no duplicate main-screen button), but its Telegram card can now start the standalone local relay without first connecting AWG; accessibility acceptance and live-state polish remain open.
- [ ] Create a **Network Intelligence** view that explains the actual device → AWG → resolver/transport path, with live state, latency, and errors. Any illustrative topology must be labelled as conceptual until backed by measured routing data.
- [ ] Add an interactive route/topology visualization only for paths and components that the app can verify; distinguish verified, unavailable, and inferred links.
- [~] A short dashboard entrance animation and full/light/off preference respecting Android system animation settings are implemented and contract-tested. Event-driven connection/reconnect/DNS-failover/diagnostics animations and battery-saving acceptance remain pending.
- [~] Reusable design rules are documented and shared typography helper exists; semantic theme-token extraction and consistent reusable components across XML and programmatic screens remain pending.
- [ ] Support dark and light themes with consistent semantic colors and contrast.
- [ ] Add optional personalization: accent-color choices, compact/comfortable density, animation controls, and dashboard widget visibility, while keeping safe defaults.
- [ ] Add a **Network Analytics** screen for history and trends such as latency, resolver switches, transport health, and failure stages; clearly label missing or unavailable measurements.
- [ ] Add a **Live Network Terminal** for readable event streaming, filtering, copy/export, and redaction. Keep it separate from raw secret-bearing configuration and enforce bounded log retention.
- [ ] Create a branded splash/boot sequence and consistent empty, loading, permission, offline, degraded, and error states.
- [ ] Ensure responsive layouts, touch-target sizing, screen-reader labels, scalable text, and accessible color contrast.
- [ ] Optimize illustrations, animations, and rendering for Android 9+ and lower-powered devices; avoid unnecessary battery, memory, or startup cost.
- [ ] Validate the visual system on real devices and multiple screen sizes before treating concept art as final UI specification.

Concept-art deliverables:
- [~] 1. KSZ vector Cyber Cat launcher icon and adaptive/legacy resource generation exist and pass CI; final logo lockup, reviewed artwork variants, and icon visual QA remain pending.
- [ ] 2. Main dashboard and connection-state mockups.
- [ ] 3. Network Intelligence/topology and diagnostics mockups.
- [ ] 4. DNS provider/failover and MTProto transport-state mockups.
- [ ] 5. Analytics and Live Network Terminal mockups.
- [ ] 6. Light/dark theme and accessibility/personalization examples.
- [ ] 7. Motion storyboard for connect, reconnect, resolver switch, and diagnostics.

UX acceptance criteria:
- [ ] Visual polish must never imply a connection, route, DNS validation, or service health that has not actually been verified.
- [ ] Status must be communicated with text and/or icons as well as color.
- [~] Existing dashboard click handlers, options-menu lifecycle, DPI settings host, and MTProto navigation have CI contract coverage; complete screen-by-screen regression and real-device acceptance remain pending.
- [ ] Animations can be reduced or disabled, and the interface remains usable without them.
- [ ] Concept art is a design reference, not evidence that the represented functionality has been implemented.


## 14. Security Center

- [ ] Add a dedicated Security Center that reports the integrity and operational state of critical components, bundled engines, and configuration.
- [ ] Verify downloaded or bundled binaries using trusted checksums/signatures where available; reject corrupted or unexpected files.
- [ ] Audit Android permissions and explain why each permission is required.
- [ ] Enforce TLS certificate and hostname validation for secure resolver and transport connections; never add insecure bypasses as a silent fallback.
- [ ] Protect keys, tokens, private configuration, and third-party service credentials with Android-appropriate secure storage.
- [ ] Redact secrets from logs, crash reports, exports, notifications, and support bundles.
- [ ] Show security warnings with a clear cause, impact, and safe remediation; do not present a cosmetic score as a security audit.

### Application hardening and trust boundaries

- [ ] Write a concise KSZ threat model covering assets, trust boundaries, local interfaces, native components, configuration import/export, and realistic attacker capabilities.
- [ ] Validate imported configurations and backups against strict schemas, size limits, allowed fields, and safe defaults; reject malformed or unexpected content without overwriting the last known-good configuration.
- [ ] Audit local listeners, ports, exported Android components, intents, deep links, and debug interfaces; expose only what is required and restrict access appropriately.
- [ ] Enforce HTTPS/TLS for remote control, update, and resolver endpoints wherever the protocol requires it; do not silently downgrade security.
- [ ] Ensure temporary secrets and sensitive buffers are cleared or released as safely as the platform permits during shutdown, logout, configuration replacement, and error handling.
- [ ] Define secure behavior for app backgrounding, process death, device reboot, and interrupted operations.

### Network and session security

- [ ] Verify TLS certificate chains, hostname matching, validity periods, and trust configuration for every secure transport; reject invalid certificates without a user-invisible bypass.
- [ ] Assess DNS spoofing and tampering resistance, including resolver identity, bootstrap integrity, cache poisoning defenses, and validation claims.
- [ ] Verify that protected DNS and MTProto flows use the intended AWG route; detect and report physical-network bypass rather than assuming the route from configuration.
- [ ] Bind session state to the active network generation and invalidate stale sockets/sessions after handover, tunnel restart, or route change.
- [ ] Test downgrade, replay, stale-session, malformed-response, and unexpected-peer scenarios where applicable to the implemented protocols.
- [ ] Ensure failures preserve the configured fail-safe policy and never silently fall back to an insecure or unintended route.

### Build and software-supply-chain security

- [ ] Add dependency vulnerability scanning for Android, native, Go, and build-tool dependencies; triage findings and document accepted exceptions.
- [ ] Generate a Software Bill of Materials (SBOM) for release builds and retain it with release artifacts.
- [ ] Add dependency/license auditing and flag incompatible, unmaintained, or unexpectedly introduced components.
- [ ] Harden GitHub Actions: pin third-party actions to immutable commit SHAs, grant least-privilege permissions, isolate untrusted pull-request execution, and avoid exposing signing secrets to untrusted workflows.
- [ ] Enable secret scanning and prevent credentials, keystores, tokens, and private configuration from entering Git history or build logs.
- [ ] Verify release APK signatures and publish SHA-256 checksums; connect each artifact to its source commit, workflow run, and build provenance.
- [ ] Document signing-key custody, backup, rotation/revocation procedure, and recovery without placing private keys in the repository.

### Code and parser security

- [ ] Fuzz DNS message parsing, compression pointers, EDNS handling, and malformed/truncated packet paths with strict memory and execution limits.
- [ ] Fuzz or property-test TUN packet parsing/classification and native packet boundaries, including malformed lengths, fragmentation, and unusual IPv4/IPv6 headers.
- [ ] Test resource-exhaustion resistance: bounded queues, packet sizes, concurrent sockets, retries, worker counts, cache sizes, and log growth.
- [ ] Add concurrency and lifecycle stress tests for cancellation, simultaneous start/stop, network handover, worker failure, and repeated recovery.
- [ ] Add regression tests for every confirmed security defect and preserve them in CI.
- [ ] Run static analysis and suitable Android/native dependency and binary scans as part of the release process.

### Privacy and local-data protection

- [ ] Maintain a user-readable inventory of data KSZ processes, stores, logs, and includes in diagnostic bundles, with purpose and retention period.
- [ ] Keep telemetry and network-learning data local by default; require explicit, granular opt-in before any future external sharing.
- [ ] Redact secrets, tokens, credentials, private addresses, and unnecessary device/network identifiers from logs and exports by default.
- [ ] Protect backups and sensitive local configuration using Android-appropriate storage protections; validate restore behavior and compatibility.
- [ ] Provide clear controls to inspect, export, and erase eligible local diagnostic/history data, with retention limits and log rotation.

### Security monitoring and incident response

- [ ] Add structured Security Events for integrity failures, invalid certificates, unexpected binary/configuration changes, suspicious local access, and security-relevant recovery events.
- [ ] Provide severity, evidence, impact, and actionable remediation for each security warning; avoid unsupported security scores or alarmist claims.
- [ ] Isolate a failed or tampered component where safe, without disabling unrelated protections or silently routing traffic around AWG.
- [ ] Support rollback to a verified last-known-good configuration/component version when technically and platform-permitted.
- [ ] Produce a redacted security/audit report showing checks performed, results, limitations, and unresolved findings.


## 15. Smart Network Intelligence

- [ ] Build an adaptive decision layer that coordinates DNS, transport selection, network profiles, and recovery while remaining inside the existing AmneziaWG architecture.
- [ ] Base decisions on measured DNS, TCP, TLS, WSS, MTProto, UDP, IPv4/IPv6, latency, timeout, and stability results.
- [ ] Distinguish observed facts from hypotheses; never infer that a route is healthy from a socket connection alone.
- [ ] Adapt resolver and transport choice to the current network conditions, with explainable reasons and bounded retries.
- [ ] Learn local network behavior from privacy-safe measurements; keep learning data local by default and provide reset/disable controls.
- [ ] Handle Wi-Fi/mobile transitions and changing network capabilities without creating restart storms or bypassing AWG.
- [ ] Provide deterministic manual override and a safe fallback policy.

## 16. Network Profiles

- [ ] Provide built-in Home Wi-Fi, Mobile data, Public Wi-Fi, and Custom profiles.
- [ ] Allow profile-specific resolver pools, DNS filtering options, transport preferences, probe policies, and fail-safe behavior.
- [ ] Detect network changes and switch profiles only when the selected policy allows it; explain every automatic switch.
- [ ] Support manual profile pinning and an explicit Auto mode.
- [ ] Avoid identifying networks using exposed passwords or collecting unnecessary network identifiers.
- [ ] Test profile changes during active connections, handovers, sleep/wake, and tunnel recovery.

## 17. Self-Diagnostics and Repair

- [ ] Add a self-check for TUN, AWG, DNS manager, resolver routes, MTProto listener, transport workers, and service engines.
- [ ] Identify stalled, crashed, misconfigured, or incompatible components using verifiable health signals.
- [ ] Offer safe repair actions such as restarting an isolated worker, refreshing a resolver, or rebuilding a stale session.
- [ ] Require confirmation for disruptive actions and preserve the last known-good configuration.
- [ ] Use bounded retries, cooldowns, and rollback; never repeatedly restart a failing component without limits.
- [ ] Produce a concise repair report with detected issue, action taken, result, and remaining limitations.
- [ ] Keep diagnostic checks separate from claims of successful end-to-end service access.

## 18. Update and Recovery Center

- [ ] Provide a clear view of app, native engine, and bundled component versions and their compatibility.
- [ ] Verify update integrity before installation using trusted signatures/checksums where available.
- [ ] Back up compatible settings/configuration before updates and validate restoration.
- [ ] Support safe recovery from failed or interrupted updates and preserve the last known-good state.
- [ ] Maintain a concise update and recovery history with version, result, and relevant non-sensitive details.
- [ ] Respect Android package/signing constraints; do not promise in-app APK replacement where the platform requires user confirmation or an external installer.

## 19. Performance Lab

- [x] Reduce avoidable allocations and repeated work in existing hot/UI paths: installed-app split-routing list now caches normalized search keys and recycles ListView rows; whitelist snapshot parsing/validation uses cached patterns, direct packed-buffer decryption, and single-pass duplicate checks; whitelist preview diff counts additions/removals without intermediate string/list/set-difference collections. Focused regression tests and Portable Core CI passed on `d070009652f197a884ac7f8750d84123f7cd6560` (run `49743543518`). This verifies code-level changes, not measured runtime speedups.
- [ ] Measure app and engine CPU, memory, battery impact, startup time, latency, throughput, and thermal/resource pressure where Android exposes reliable data.
- [ ] Track probe overhead and adapt probe frequency to network state, battery, and user-selected mode.
- [ ] Detect resource leaks, excessive retries, stalled workers, and sustained high resource use.
- [ ] Compare performance before/after changes using repeatable tests and clearly state measurement conditions.
- [ ] Keep performance telemetry local by default and avoid continuous high-cost benchmarking in normal operation.

## 20. Compatibility and Device Intelligence

- [ ] Maintain a tested compatibility matrix for Android 9+ and supported CPU ABIs.
- [ ] Validate behavior across vendor-specific Android restrictions, including Xiaomi, Samsung, Pixel, and other devices as test coverage becomes available.
- [ ] Detect relevant background-execution, battery-optimization, permission, and VPN lifecycle restrictions and explain their impact.
- [ ] Provide device-specific guidance without requesting unnecessary privileges or disabling system protections indiscriminately.
- [ ] Build and verify ABI-specific packages where they materially reduce size or improve compatibility; retain a suitable universal package when practical.
- [ ] Treat device detection as diagnostic context, not as proof that a feature works on that device.

## 21. Privacy Center

- [ ] Explain what KSZ processes locally, what is stored, and what may be included in diagnostic exports.
- [ ] Keep analytics and network-learning data local by default; do not add hidden telemetry.
- [ ] Provide controls to inspect, clear, and export diagnostic history.
- [ ] Redact secrets and personal identifiers from all shareable reports by default.
- [ ] Define bounded retention and rotation for logs and local measurements.
- [ ] Make any future optional data sharing explicit, granular, and opt-in.

## 22. Developer and Experimental Lab

- [ ] Provide an optional advanced mode for experimental DNS providers, transports, routing policies, and diagnostic probes.
- [ ] Clearly separate stable features from experimental or unsupported capabilities.
- [ ] Show compatibility requirements, known limitations, and risk before enabling an experiment.
- [ ] Capture structured, redacted diagnostics for experiments without exposing secrets.
- [ ] Automatically disable or roll back an experiment after repeated failures when safe to do so, and preserve the last known-good stable configuration.
- [ ] Keep experimental code isolated so it cannot destabilize the main connection path.

## 23. New KSZ concept features

### Network Radar

- [ ] Create a live, readable visualization of verified network components and measured paths, including device, existing AWG tunnel, resolver, selected transport, and service checks.
- [ ] Display latency, health, and failure points only when measured; label unavailable or inferred data clearly.
- [ ] Keep the radar useful as a diagnostic view, not merely an animated decoration.

### KSZ Adaptive Core

- [ ] Introduce one orchestration layer for coordinated DNS selection, transport choice, network profiles, and recovery.
- [ ] Integrate with the existing AWG/TUN architecture; this is not a second VPN service, parallel tunnel, or replacement for existing engines.
- [ ] Use explicit component contracts, observable decisions, bounded retries, and manual override.
- [ ] Roll out incrementally only after the underlying DNS, routing, and transport functions are independently verified.

### Connection Health Score

- [ ] Provide an explainable connection-quality indicator derived from measured DNS success, TCP/TLS/WSS stages, MTProto end-to-end checks, latency, packet loss where measurable, and stability over time.
- [ ] Show contributing factors and missing measurements so the score cannot hide a failing layer.
- [ ] Never equate a green score, open socket, or successful DNS lookup with verified access to a particular service.
- [ ] Keep thresholds documented and validate them against real-device/network test results.

## 24. Priority and delivery gates for the extended roadmap

- [ ] **Critical foundation:** complete the current build/release gate, stabilize AWG/TUN packet processing, implement verified DNS interception and routing, prevent leaks, and finish layered diagnostics.
- [ ] **Critical security:** implement secret handling, binary integrity checks, TLS validation, and privacy-safe diagnostics alongside the network foundation—not as a cosmetic final pass.
- [ ] **High priority:** resolver health/failover, MTProto end-to-end transport selection, lifecycle watchdog/recovery, and Smart Network Intelligence.
- [ ] **High priority after core stability:** Network Profiles, Self-Diagnostics and Repair, and Update and Recovery Center.
- [ ] **Medium priority:** Compatibility and Device Intelligence, Privacy Center controls, Performance Lab, and Network Analytics/Network Radar.
- [ ] **Later/opt-in:** Developer and Experimental Lab and additional transport/routing experiments.
- [ ] The order is dependency-aware, not a promise that every feature ships in one release. Each feature must pass unit, integration, real-device, network-handover, privacy, and regression checks appropriate to its risk.
- [ ] No visual indicator, score, automatic decision, or repair action may claim success without a verifiable underlying result.


## 25. Engineering guarantees and system-wide quality

This section defines cross-cutting guarantees for the entire application. It complements the feature sections above and must be applied to new code as well as existing components. These are engineering requirements, not optional UI features.

### 25.1. Architecture contracts and single ownership

- [ ] Document the canonical KSZ architecture and data flow: Android service lifecycle, existing AmneziaWG tunnel, TUN/native packet path, routing, DNS manager, MTProto relay, and UI/state reporting.
- [ ] Define explicit interfaces and lifecycle contracts for each component: owner, inputs/outputs, startup prerequisites, shutdown responsibilities, error propagation, and recovery behavior.
- [ ] Assign a single authoritative owner to shared resources such as listeners, sockets, routes, TUN descriptors, workers, and persistent state; prevent competing components from controlling the same resource.
- [ ] Define a unified, typed application/component state model, including at minimum STOPPED, STARTING, CONNECTED, DEGRADED, RECOVERING, and FAILED where applicable.
- [ ] Reconcile UI status with observed engine and network state; never let stale cached state present a failed or stopped component as connected.
- [ ] Protect state transitions against races during simultaneous start/stop, network handover, tunnel restart, permission changes, and process recreation.
- [ ] Add architecture decision records for changes that affect VPN ownership, packet flow, routing, security boundaries, or persistent data.
- [ ] Enforce the existing constraint: one Android VPN/TUN ownership path through AmneziaWG; no parallel independent VPN service.

### 25.2. Verified routing and packet-path evidence

- [ ] Distinguish configured routes from observed packet routes in code, diagnostics, and UI.
- [ ] Add a route-verification mechanism that can establish whether DNS, resolver bootstrap, MTProto, and other protected flows actually traverse the intended AWG path.
- [ ] Record verifiable route/interface evidence and the method used to obtain it; mark unavailable evidence explicitly instead of inferring success.
- [ ] Detect unintended physical-network bypass and DNS leakage, including during startup, reconnect, tunnel loss, handover, and shutdown.
- [ ] Test IPv4 and IPv6 independently, including partial-family availability and IPv6 routes that could bypass IPv4-only protections.
- [ ] Verify route behavior across Wi-Fi/mobile transitions and changing Android Network instances.
- [ ] Keep route verification bounded and privacy-safe; do not capture payload contents or expose credentials to prove routing.
- [ ] Add packet-level tests for expected path, blocked path, loop prevention, and fail-safe behavior.

### 25.3. Fault-injection and resilience laboratory

- [ ] Build a repeatable test harness for controlled DNS, UDP, TCP, TLS, WSS, MTProto, AWG, and TUN failures.
- [ ] Simulate packet loss, latency, jitter, timeouts, partial responses, connection resets, unreachable endpoints, and intermittent connectivity.
- [ ] Simulate Wi-Fi/mobile handover, network capability changes, airplane mode, sleep/wake, process death, and permission revocation.
- [ ] Test simultaneous and cascading failures across multiple components, including recovery while traffic is active.
- [ ] Verify bounded retries, circuit breakers, cooldowns, backoff, cancellation, and absence of restart storms.
- [ ] Preserve a redacted event trace and test configuration for each failure scenario so results are reproducible.
- [ ] Separate deterministic automated fault tests from real-device/network acceptance tests; record both where required.
- [ ] Add regression scenarios for every confirmed production failure.

### 25.4. Protocol conformance and interoperability

- [ ] Maintain protocol-level test vectors for DNS parsing, EDNS, TCP fallback, and supported resolver transports.
- [ ] Validate WebSocket handshake, negotiated headers, frame handling, and bidirectional data exchange independently of TCP/TLS connection success.
- [ ] Validate MTProto transport using correct protocol responses and nonce/session checks; do not treat a connected socket as a healthy proxy.
- [ ] Test malformed, truncated, oversized, unexpected, and out-of-order responses with safe rejection and bounded resource use.
- [ ] Verify protocol behavior against authoritative specifications and supported implementation versions; document deliberate deviations.
- [ ] Add interoperability tests for supported Android versions, ABIs, native engine versions, and relevant network types.
- [ ] Track upstream protocol/library changes and assess compatibility before dependency upgrades.
- [ ] Keep service-specific success claims tied to an actual end-to-end check appropriate to that service.

### 25.5. Safe Mode and recoverability

- [ ] Provide a Safe Mode that starts the app with experimental features and nonessential extensions disabled while retaining access to diagnostics and recovery controls.
- [ ] Isolate a repeatedly failing optional component without disabling unrelated core protections.
- [ ] Preserve and validate a last-known-good configuration before risky updates, migrations, or automatic repair actions.
- [ ] Provide a controlled rollback path for configuration and compatible component versions, subject to Android signing and package-installation rules.
- [ ] Add a recovery path for a failed native engine or unavailable main dashboard so users can still inspect errors and export redacted diagnostics.
- [ ] Provide a clearly confirmed reset of KSZ network settings that does not silently delete unrelated user data, credentials, or the database.
- [ ] Prevent recovery loops with retry limits, cooldowns, and a visible explanation of what was disabled or rolled back.
- [ ] Test recovery after interrupted updates, process death, corrupted configuration, and partial component failure.

### 25.6. Reproducible and verifiable release engineering

- [ ] Make release builds reproducible where the toolchain and dependencies permit; document unavoidable sources of nondeterminism.
- [ ] Attach each release artifact to its exact source commit, workflow run, build environment, signing identity, and dependency/SBOM records.
- [ ] Verify APK signing certificate identity and signature validity for every release artifact.
- [ ] Publish and verify SHA-256 checksums for universal and ABI-specific APKs.
- [ ] Confirm that every expected APK exists, is downloadable, installs, launches, and matches the intended commit before announcing a release.
- [ ] Gate releases on required unit, integration, security, compatibility, and regression checks; do not bypass a failed critical gate to obtain a green release.
- [ ] Keep signing secrets out of untrusted pull-request workflows and repository contents; document key backup, rotation, and incident response.
- [ ] Retain release evidence and artifact metadata so a future build can be compared with the exact shipped version.

### 25.7. Unified event timeline and diagnostic evidence

- [ ] Create a shared event model with monotonic timestamps, component identity, severity, operation/correlation ID, network generation, and structured reason codes.
- [ ] Correlate related events across AWG, TUN, DNS, MTProto, network handover, and recovery without conflating independent operations.
- [ ] Record the reason and evidence behind automatic decisions such as resolver changes, transport selection, session invalidation, and component restart.
- [ ] Preserve a bounded crash-safe recent event buffer so useful diagnostics survive unexpected process termination where platform constraints allow.
- [ ] Support filtering and comparison of two redacted diagnostic reports, such as before/after a code change or network transition.
- [ ] Redact secrets and minimize personal/network identifiers before persistence or export; document what cannot be safely redacted.
- [ ] Distinguish observed facts, inferred hypotheses, unavailable measurements, and user-reported symptoms in diagnostic output.
- [ ] Include timestamps, build/commit identity, test conditions, and relevant environment details in exported reports without exposing sensitive values.

### 25.8. Regression prevention and completion evidence

- [ ] For every confirmed bug fix, add a focused automated regression test where technically possible.
- [ ] Maintain a known-issues register with severity, affected versions/devices/networks, workaround, and verification status.
- [ ] Run the relevant existing test suite before and after changes that touch shared components or interfaces.
- [ ] Add compatibility tests for database/settings migrations and verify rollback or recovery before release.
- [ ] Require acceptance criteria for each substantial roadmap item before implementation begins.
- [ ] Record completion evidence for each checked item: commit/PR, CI run, test names/results, and real-device/network results where applicable.
- [ ] Keep partially implemented or partially verified work at [~]; mark sub-items separately rather than closing an entire section prematurely.
- [ ] Reopen completed items if a later change causes a regression or invalidates their supporting evidence.

### 25.9. System-wide acceptance principle

- [ ] Apply the following rule to every KSZ component: startup is not proof of health; a successful socket connection is not proof of protocol functionality; a configured route is not proof of packet routing; a green build is not proof of real-world operation.
- [ ] Require each component to expose an observable result, a failure reason, and a testable acceptance condition.
- [ ] Ensure the app reports UNKNOWN or DEGRADED when evidence is insufficient instead of manufacturing a positive status.
- [ ] Verify component behavior both independently and in the complete KSZ system before declaring the corresponding roadmap work complete.




DNS policy detail: Russian direct-route queries should use the DNS servers reported by the currently active validated physical Android Network (the mobile operator's resolver on cellular, or the ISP/router resolver on Wi-Fi). A Yandex DNS resolver may be offered as an optional explicit profile, not silently forced. Resolver selection must refresh on every network handover. Foreign/restricted queries remain on the AWG-side resolver. TTL-bound DNS/IP associations must be invalidated on network-generation changes; resolver selection is not itself proof of leak-free routing.

## 26. Country-aware and service-aware split routing

- [~] Stage A DIRECT socket bridge — Android AWG lifecycle publishes the validated physical Network and generation into the fail-closed binder; Android-to-Go identity/generation propagation, JNI callback wiring, and duplicate-FD ownership are implemented. The TCP dial primitive now snapshots one Network ID/generation before socket creation and uses that exact pair for pre-connect binding and post-connect source verification; a handover between bind and verification rejects/closes the socket instead of silently verifying against the new selection. Static and Go regression coverage added. The MTProto physical route revalidates the selected Network before and after DNS, before bind, after connect, and after source-address comparison against LinkProperties; privacy-safe journal events expose route selection and bind/verification outcomes. Actual DIRECT flow integration into the transparent TUN TCP path and Go caller close-once enforcement remain open. This does not enable country-aware DIRECT forwarding.

Target behavior: Russian apps and Russian destinations use the physical network directly; foreign apps/services and destinations restricted on the Russian network use AmneziaWG. This is a policy and design target, not a claim that split routing is already implemented.

Detailed route classes, package/destination catalog rules, precedence, DNS/IP association, IPv4/IPv6 behavior, safe defaults, route inspection, and acceptance tests are tracked in [docs/COUNTRY_AWARE_SPLIT_ROUTING.md](docs/COUNTRY_AWARE_SPLIT_ROUTING.md).

- [~] Implement per-app DIRECT / VPN / AUTO controls with explicit Android package-level semantics. Initial include-only / exclude-selected picker is wired into the existing AWG config; AUTO and device acceptance remain.
- [~] Integrate destination-aware classification into the existing AWG TUN path before claiming mixed-app domain routing. Portable GeoIP/GeoSite classifier and bounded V2Fly/v2ray `geoip.dat` / `geosite.dat` protobuf decoders (FULL/DOMAIN/KEYWORD/REGEX, typed attributes, SHA-256 digest, malformed-input bounds, binary fixtures) are implemented. Android dependency wiring for RE2J is fixed in `1d090d7`. The portable packet pipeline now joins DNS A/AAAA observations to later IP flows with bounded TTL/network-generation state and returns GeoIP/GeoSite classifications. `DestinationRoutePolicy` defines tested user/service/GeoSite/country precedence and unknown-to-AWG behavior; the portable `PacketClassificationPipeline` now optionally returns the decision alongside GeoIP/GeoSite metadata, but neither is connected to the native TUN loop. Signed catalog delivery, production-dataset validation, native TUN invocation, physical direct-route forwarding, and live route adapter remain open.
- [~] Preserve DNS route consistency: Russian direct flows use the current physical-network resolver by default (optional Yandex profile), while foreign/restricted flows resolve inside AWG; implementation and leak acceptance remain open.
- [~] Exclude KSZ-owned internal DoH transport from user-flow classification: exact configured bootstrap TCP/443 endpoints now return before the live classifier, with IPv4/IPv6 tests proving TCP/53, UDP/443, and unrelated TCP/443 remain classifiable. The separate TUN bootstrap route observation stays active; a future transparent TCP forwarder must consume the same exemption before admitting flows.
- [~] Validate Russian, foreign, restricted, and mixed-domain apps on real Wi-Fi and mobile networks. Acceptance matrix started in `docs/COUNTRY_AWARE_SPLIT_ROUTING.md`; execution, packet captures, and device evidence are pending.
- [~] Keep Android's system VPN visibility limitation explicit; do not spoof platform APIs. Platform limitation and non-spoofing rule are documented; user-visible per-app disclosure and acceptance checks remain pending.


## 27. Architecture Decision Records (ADR)

Establish a durable, reviewable record of significant KSZ architecture decisions. ADR documentation records the reasoning and constraints; it does not replace implementation, tests, CI, or real-device acceptance.

- [x] Add the ADR directory, index, lifecycle/status conventions, and reusable template in `docs/adr/`.
- [x] Record the accepted single Android VPN/TUN ownership decision as ADR-0001, grounded in `docs/TUN_AWG_PACKET_PATH_AUDIT.md`.
- [x] Accept ADR-0002: separate destination classification from route enforcement, including route-policy precedence, physical-network DIRECT forwarding, AWG enforcement, and DNS route consistency. This is an accepted architecture decision, not evidence that the runtime behavior is implemented.
- [x] Record ADR-0003 (route-consistent DNS/DoH), ADR-0004 (network-generation handover), ADR-0005 (bounded recovery/lifecycle), and ADR-0006 (privacy-safe diagnostics). These records define architecture and acceptance criteria; they do not claim the corresponding runtime work is complete.
- [x] Require new or materially changed architecture proposals to include an ADR reference in each architecture-sensitive commit; the `KSZ ADR change policy` workflow validates referenced ADR files and permits only documented exemptions. Unit tests and commit-range enforcement passed in Actions run `49839479677`.
- [x] Review ADRs against implementation and tests when architecture changes; `docs/adr/IMPLEMENTATION_REVIEW.md` records source/test evidence and explicit gaps for ADR-0001–0006, with a validator and unit tests. The ADR change-triggered workflow now runs validator tests, validates the register, tests the review-refresh policy, and enforces refreshed evidence when linked implementation files change. Verified in Actions run `49990471175` (all ADR policy, validator, register, and change-triggered review steps passed). The register remains a PARTIAL repository-evidence snapshot for ADR implementation status; this roadmap item tracks the review/automation mechanism, not completion of every ADR implementation.
- [x] Add automated documentation/link checks for the ADR index and template references; validator is wired into portable-core and Android CI. ADR documentation, implementation-review tests, and register validation passed in Core CI run `49841419269` and Android engine CI run `49841419048` (Android source compilation succeeded; APK assembly/signing/upload were skipped because `build_apk` was not selected).


## 28. Version history and update results

Portable core foundation, encrypted Android persistence, the update-history screen, and a read-only, channel-aware GitHub Releases listing are implemented in the current work branch. Artifact download, version/signing metadata publication, verification, and installer integration remain open.

Provide a user-visible release history and a persistent, privacy-safe record of update attempts. The detailed product behavior, state model, security constraints, and acceptance criteria are defined in [docs/UPDATE_HISTORY_AND_RESULTS.md](docs/UPDATE_HISTORY_AND_RESULTS.md).

- [~] Show installed app versionName and versionCode from Android PackageManager, display the selected update channel, persist Stable/Preview selection, and fetch published GitHub Releases over bounded HTTPS; read-only listing is implemented, while source/version/signing metadata and device validation remain pending.
- [~] Add the portable release-history model: channel filtering, immutable-tag deduplication, newest-first ordering, versionCode comparison, and release evidence fields are implemented in `KszUpdateHistory`; the Android screen now displays live GitHub release titles, tags, publication dates, APK asset names, and published SHA-256 digests; source-commit and versionCode mapping remain pending for legacy releases.
- [~] Add the portable update-attempt record and bounded journal helper (100 entries, deduplication by attempt ID, clear operation); encrypted Android Keystore + AtomicFile persistence in app-private no-backup storage now supports list/get/upsert/delete/clear with bounded decoding and stable reason-code validation. redacted JSON export, user-confirmed clear action, and a read-only timeline UI are implemented; end-to-end Android persistence and device validation remain pending.
- [~] Add a deterministic portable update state machine for lookup, download/verification failures, installer handoff, cancellation, pending, unknown outcome, and verified installation; Android lifecycle integration and durable persistence remain pending.
- [ ] Verify package identity, APK checksum, and trusted signing-certificate identity before installer handoff; retain Android's required user confirmation.
- [ ] Confirm installation by re-reading Android package metadata after installer completion; never mark success solely because the installer was launched.
- [~] Keep update history app-private, bounded, crash-safe, redacted, exportable, and clearable; encrypted persistence and local export/clear UI are implemented, but Android runtime/process-death validation remains pending. No update telemetry is uploaded.
- [ ] Unify version name/code metadata and enforce tag/build/package consistency in release CI.
- [~] Add portable unit coverage for release filtering/order/version comparison, state transitions, package/version confirmation, journal retention, and invalid metadata; static Android CI checks cover bounded HTTPS Releases lookup and channel UI, while runtime/process-death and Android 9+ device tests remain pending.
- [~] Keep APK update history separate from whitelist/catalog update results and the general diagnostic event log; it uses its own encrypted store and dedicated UI, with integration tests still pending.

## 29. Clear loading, connectivity, and error states

Define consistent user-facing states across KSZ. Detailed behavior and acceptance criteria are in [docs/UI_LOADING_CONNECTIVITY_ERROR_STATES.md](docs/UI_LOADING_CONNECTIVITY_ERROR_STATES.md). This is a specification until UI/state integration and tests are completed.

- [~] Add a shared typed operation-state model: portable core `OperationSnapshot` separates operation phase from `ComponentHealth`, classifies offline/service/timeout/validation/integrity failures, preserves last-known-good values as STALE, bounds retry attempts, and rejects callbacks from older generations. Core tests pass; initial Network Lab Android integration is now in place, while other screens remain open.
- [~] Keep operation progress separate from component health (CONNECTED, CONNECTING, DISCONNECTED, DEGRADED, FAILED, UNKNOWN). The Network Lab now drives its loading/completion/failure presentation from `OperationSnapshot`; subsystem health remains a separate indicator.
- [~] Show actionable plain-language loading and error messages. Network Lab now distinguishes no validated physical network, service-unavailable, timeout, permission/integrity, and internal failures; equivalent presentation across VPN, MTProto, DNS and updater screens remains open.
- [ ] Add bounded, deduplicated retry behavior with backoff; preserve user input and last-known-good configuration.
- [ ] Label cached results as stale with their last successful update time when refresh fails.
- [ ] Report AWG, physical underlay, TUN, DNS/DoH, MTProto, catalog updater, and APK updater independently; do not infer global VPN state from internet reachability.
- [ ] Prevent stale asynchronous callbacks from overwriting newer results after network handover, cancellation, or screen/process recreation.
- [ ] Add accessible state announcements and reduced-motion/low-memory behavior without relying on color or animation alone.
- [ ] Add unit, UI, lifecycle, fault-injection, and Android 9+ real-device tests for offline startup, mid-operation loss, remote outage while online, timeout, retry, and recovery.

## 30. Service-aware DPI Strategy Lab and automatic strategy testing

Build a controlled, per-service laboratory for defining, measuring, and safely selecting DPI/desynchronization strategies. The model is inspired by the documented Zapret2 profile system, but KSZ behavior must be implemented and verified against the actual engines and supported protocol versions. This work is separate from item 26: DPI strategy selection must never be treated as physical DIRECT routing, and a DPI `NO_ACTION` result must never imply a route change.

- [ ] Define a versioned Service Profile model with explicit profile identity, service scope, protocol/port/hostname/IP-set/app filters, priority, enabled state, compatibility, and fallback behavior.
- [ ] Define ordered profile selection semantics, including first-match precedence, explicit exception/pass profiles, deterministic fallback, and documented reclassification when hostname or Layer-7 information becomes available.
- [ ] Keep route policy and DPI policy as independent decisions: route action (AWG / DIRECT / BLOCK) is evaluated separately from DPI action (NO_ACTION / STRATEGY_CHAIN); unknown or insufficiently classified traffic must retain the existing safe route policy.
- [ ] Define in-profile strategy conditions for protocol phase, payload signature, packet direction/number, connection state, and supported packet/sequence ranges; reject unsupported or unavailable observations explicitly.
- [ ] Support ordered strategy chains with typed parameters and per-step conditions, rather than selecting a single strategy preset; preserve exact order and scope of each strategy invocation.
- [ ] Add managed binary blob resources for supported protocol templates (for example, approved fake ClientHello/HTTP/QUIC payload templates), with versioning, integrity checks, size bounds, provenance, and safe import/rejection behavior.
- [ ] Model TCP and QUIC/UDP separately: account for ClientHello/SNI availability, QUIC Initial parsing and fragmentation, hostname discovery, and any later profile reclassification; do not assume that TCP timing or filters apply to QUIC.
- [ ] Build an automatic tester that generates and evaluates candidate chains per service and protocol. Run candidates in isolated test sessions, change only the target service profile, and leave unrelated services on their last-known-good configuration.
- [ ] Define observable per-step outcomes: eligible, applied, skipped, cancelled, failed, or unsupported, with a bounded reason code and relevant measurements; distinguish a strategy being selected from it actually being applied to packets.
- [ ] Measure service-appropriate stages independently (for example DNS, TCP, TLS, QUIC, HTTP/WSS, and application-level response where safely testable); a socket connection or one successful protocol stage must not alone count as service success.
- [ ] Maintain per-service and per-network-condition last-known-good state, candidate history, cooldowns, retry limits, hysteresis, and automatic rollback; a failed or inconclusive candidate must never replace a verified working profile.
- [ ] Treat Wi-Fi and mobile networks as separate test conditions; record the network generation and non-sensitive test context so results are reproducible without storing credentials or payload contents.
- [ ] Verify list/filter edge cases, including empty and missing hostlists, inclusion/exclusion precedence, unavailable hostnames, malformed payloads, and deterministic fallback; do not infer empty-list semantics without tests against the selected engine version.
- [ ] Add deterministic unit, parser, chain-order, fault-injection, and regression tests, followed by controlled Android device/network acceptance for each supported service and protocol.
- [ ] Integrate the lab with the existing diagnostics and experimental-mode safeguards: clear stable/experimental labels, bounded resource use, explicit user control, privacy-safe exports, and isolation from the core AWG/MTProto path.
- [ ] Document supported engine versions, strategy compatibility, limitations, acceptance evidence, and upstream Zapret2 references; do not copy upstream behavior or configuration semantics without verifying compatibility with the actual KSZ implementation.

- [ ] Audit every real KSZ egress path (ByeDPI/SOCKS workers, MTProto relay, TLS clients, HTTP clients, and AWG/TUN) and record whether it forwards opaque bytes, terminates TCP, owns TLS, or can observe plaintext HTTP; base strategy eligibility on the actual path, not on a generic Android capability assumption.
- [ ] Maintain a strategy-to-transport applicability matrix that distinguishes TLS ClientHello transformation, TLS-record construction/fragmentation, HTTP plaintext transformation, ordinary socket writes, TCP segmentation controls, and raw TCP/IP packet manipulation; mark each strategy SUPPORTED, CONDITIONAL, or UNSUPPORTED with evidence and engine/version scope.
- [ ] Treat TLS-record fragmentation and TCP-segment splitting as different mechanisms. Do not claim that multiple socket writes create TCP segment boundaries, and do not equate creating multiple valid TLS records with Zapret2 TCP multisplit semantics.
- [ ] Permit ClientHello parsing or modification only on paths where KSZ owns or terminates the TLS handshake and can safely construct the handshake bytes; opaque TLS pass-through paths must remain byte-preserving.
- [ ] Permit HTTP header/case/EOL transformations only when the relevant HTTP message is visible in plaintext and KSZ owns the message boundary; do not apply these transformations to encrypted HTTPS payloads without an explicitly supported TLS-termination design.
- [ ] Mark raw-packet-dependent techniques (for example TTL/checksum/SEQ-ACK/window manipulation, IP fragmentation, SYN-data tricks, out-of-order/overlapping TCP segments, and UDP datagram rewriting) unsupported on ordinary Android socket paths unless a separately implemented and verified packet-level mechanism provides the required control.
- [ ] Treat QUIC-to-TCP fallback as client-dependent transport behavior, not as a guaranteed consequence of blocking or suppressing UDP/443; test each supported application and record whether it retries, falls back, or fails.
- [ ] Diagnose connection failures by observed protocol stage before choosing a strategy: distinguish DNS failure, TCP connect/SYN timeout, TLS ClientHello/handshake failure, HTTP/WSS failure, and application-protocol failure. Do not prescribe ClientHello transformations for failures proven to occur before ClientHello is sent; a timeout alone is not proof of DPI dropping SYN.


## 31. Battery, APK-size, and code-quality optimization

The initial static audit is recorded in [docs/PERFORMANCE_AUDIT.md](docs/PERFORMANCE_AUDIT.md). It identifies the MTProto relay's 2-second steady-state loop, 5-second AUTO route evaluation, 30-second sequential DC2/DC4 health probes, transient AWG handshake polling, and four-ABI packaging as review targets. R8 and resource shrinking are explicitly disabled in all KSZ Release builds; no production enablement is planned. No measured battery or APK-size improvement is claimed yet.

- [~] Complete static audit of persistent services, timers, probes, network callbacks, file I/O, dependency/build configuration, and large Android classes; initial source review is documented, while call-graph coverage and generated upstream project review remain open.
- [~] Add reproducible APK footprint reporting for ZIP integrity, SHA-256, DEX/resources/assets/native/manifest/signing categories, per-ABI native-library sizes, and largest entries; a synthetic ZIP regression test is wired into Android CI and release dependency-tree output is staged with APKs. Actual universal/per-ABI APK measurements and APK Analyzer/device evidence remain open.
- [~] Define a repeatable physical-device battery/CPU/network benchmark protocol in `docs/PERFORMANCE_BENCHMARK_PROTOCOL.md`, covering app/relay idle, active MTProto clients, AWG idle, TUN/DPI traffic, and Wi-Fi/mobile handover with ADB batterystats and Perfetto. Actual baseline/optimized device runs and traces remain pending.
- [~] Replace unnecessary steady-state MTProto polling with event-driven/adaptive scheduling; an adaptive core policy now backs idle checks off to a 5-second watchdog, 15-second AUTO route evaluation, and 120-second DC2/DC4 health probes, while active clients retain the prior 2/5/30-second cadence. Four portable tests cover the policy; callback-driven conversion, physical-device battery measurements, and full Android regression remain open.
- [~] Review AWG handshake polling, startup readiness loops, probe executor creation, diagnostics triggers, and background retries; AWG post-handover handshake polling now uses immediate observation plus 1/2/4/8-second bounded backoff without extending its 30-second deadline. Startup SOCKS readiness and diagnostics executor behavior remain unchanged pending profiling and device validation.
- [~] Add automated releaseRuntimeClasspath dependency-tree capture and richer per-ABI/native-library inventory. Manual duplicate dependency/class review, JNI/native consumer verification, unused-resource analysis, and ABI compatibility evidence remain open.
- [x] Keep R8 code minification and resource shrinking disabled in every KSZ Release build. The potential APK-size reduction does not justify added JNI/reflection/service compatibility risk without a demonstrated need.
- [ ] Refactor oversized classes by responsibility and remove dead/duplicate code only with call-graph evidence and focused regression tests; no behavior removal based only on text search.
- [ ] Compare before/after APK size, CPU wakeups, network probes/bytes, allocations/GC, and battery use under identical conditions; record measured deltas and test evidence before marking complete.


## 32. Adopt romanvht/ByeByeDPI as the KSZ DPI engine upstream

Implementation decision and immutable pins are recorded in [ADR-0007](docs/adr/0007-byebyedpi-upstream-migration.md). The v1.8.3 JNI/native engine is now the default for live and candidate workers; the legacy adapter remains as an explicit rollback. Remove the fallback only after Android-runtime/device acceptance and KSZ routing-extension forward-ports. Never import or start the upstream VPN/TUN owner.

- [x] Pin and stage romanvht/ByeByeDPI v1.8.3 (`0815998d9ed00b9a4e44fde3642a7110b166d8fe`) and its ByeDPI native submodule (`ba532298de7b28cfe854aea83d061369d13ca290`); source/JNI verifier passed in Android workflow run `50011142143`.
- [x] Decouple both `KSZServiceEngineHost` and `KSZStrategyTestService` through `KSZByeDpiProxy`; the factory now selects the v1.8.3 JNI adapter for both live and candidate workers, with an explicit `createLegacy()` rollback path. Adapter and argv assembly checks, NDK/Kotlin compilation passed in run `50027148663`; host-native two-cycle start/stop/restart passed in run `50029752552`. Android emulator JNI instrumentation and physical-device acceptance remain open.
- [~] Add a bounded parser for the upstream v1.8.3 strategy format and tests that preserve argument order/placeholders. The live worker now uses the v1.8.3 native parser, but the larger upstream strategy catalog remains separate from the conservative Android-safe default profiles until the Strategy Lab provides per-host testing, verified last-known-good adoption, and rollback.
- [x] Use the pinned upstream `proxytest_strategies.list` as the generated engine catalog and stage the upstream `proxytest_*.sites` test lists. The strategy catalog matches the existing KSZ parser fixture exactly (60 lines); engine preparation and asset checks passed in Android workflow run `50011142143`.
- [x] Stage and activate the KSZ-owned v1.8.3 JNI/Kotlin pair with restart-safe native worker lifecycle: dedicated Android process per service, mutex-protected listener publication, early-stop latch, shutdown signal, native cleanup/reset after `main()` returns, and repeat-start state reset. `libkszbyedpi.so` NDK compilation and generated Android source compilation passed in run `50027148663`; host-native two-cycle start/stop/restart passed in run `50029752552`. An x86_64 API 35 Android emulator instrumentation test now exercises the real JNI bridge; its CI result is pending. Physical-device acceptance remains open; explicit legacy rollback remains available.
- [x] Port the IPv4/IPv6 family policy into the v1.8.3 native `params.h`, CLI parser, and resolver (`--no-ipv6` / `--ipv6-only`) with fail-closed address-family checks; native patch contract and NDK build passed in workflow run `50027148663`.
- [ ] Forward-port the remaining KSZ native extensions (route dispatcher, DNS/TCP worker routing, structured diagnostics) to `ba532298`; remove old-struct patch assumptions only after compile-time and native tests pass.
- [ ] Integrate upstream strategy tester, per-host test lists, result ordering, and history into KSZ's service-isolated test workflow without replacing KSZ's service-health acceptance gates.
- [~] Preserve one dedicated Android process per service worker and the isolated strategy-test process; stage `libkszbyedpi.so` without importing upstream `ByeDpiVpnService` or HEV TUN ownership. The native process-local lifecycle is implemented and host-tested; generated Android compilation passed. Android emulator JNI instrumentation is pending, and physical-device acceptance remains open.
- [~] Extend the corresponding-source archive inputs with the v1.8.3 native patch/integration scripts and include GPL-3.0 provenance for the native core, JNI adaptation, strategy catalog, and domain lists. Archive generation/contents and full dependency-license verification still need CI/release validation.
- [~] Native patch tests, host-native start/stop/restart, Kotlin/Android source compilation, and static routing/TUN ownership checks pass (runs `50029752552` and `50027148663`). Android emulator JNI instrumentation is now wired into CI; Android 9+ device and full route/TUN regression acceptance remain open.
- [ ] Complete Android 9+ and Xiaomi Android 16 device acceptance for YouTube, Discord, Telegram, Wi-Fi/mobile handover, worker restart/rollback, AWG, and MTProto before removing the legacy fallback.


## 2026-12-17 implementation update — ADR-0008

- Fresh-install MTProto route preference now defaults to AUTO. A verified, ready AmneziaWG route is preferred; otherwise the relay uses a validated physical Android Network for WSS/TLS.
- The Telegram card starts the local MTProto foreground service independently, waits for the loopback listener to become ready, and only then opens the Telegram proxy deep link.
- Existing explicitly saved route modes are preserved. Native direct TCP fallback remains opt-in; the physical fallback described here is WSS/TLS, not an unrestricted direct-TCP bypass.
- Static navigation contract and portable core policy tests pass on the preceding baseline. Android Engine CI for commit `578fdcc564fef365b5b667bbaea5bedc68833e4a` is currently in progress (run `50146911444`). No APK build or physical-device acceptance is claimed.
- Still required: CI completion; Xiaomi 15T Wi-Fi-only and MegaFon mobile-only tests without AWG; Telegram proxy import and end-to-end use; Wi-Fi/mobile handover; regression test with AWG available to confirm AUTO still prefers AWG.

## 33. Network Combiner: AmneziaWG profiles, route catalogs, and WARP/MASQUE research

This is a planned roadmap area, not an implementation claim. It must follow the existing TUN/DNS/route-enforcement safety gates in sections 1–4 and ADR-0001 through ADR-0003. The native classifier remains observational for DIRECT until its physical-network forwarding adapter and packet-level acceptance are complete. No imported catalog or generated profile may bypass that boundary. Architectural guardrails are proposed in [ADR-0010](docs/adr/0010-untrusted-awg-profiles-route-catalogs-and-warp.md).

### 33.1 AmneziaWG configuration analyzer (read-only first)

- [ ] Define a versioned, bounded AWG/WireGuard config parser for supported 1.5/2.0/3.0/3.1 dialects; distinguish protocol/client compatibility from a successful handshake.
- [ ] Build a read-only analyzer for interface/peer structure, key presence (never key values), endpoint/port, AllowedIPs, DNS, MTU, keepalive, obfuscation parameters, duplicate/conflicting directives, and unsupported fields.
- [ ] Add risk findings for default-route changes, overly broad or unexpected prefixes, LAN/loopback/link-local/multicast/CGNAT overlap, IPv6 mismatch, DNS route mismatch, duplicate peers, invalid numeric bounds, and suspicious endpoint/DNS combinations.
- [ ] Add parser fuzzing, malformed/oversized input tests, round-trip fixtures with synthetic keys only, and compatibility fixtures for each supported AWG generation; never commit real user profiles or keys.
- [ ] Add a redacted report/export and explicit unknown/not-verifiable state. Static analysis must not claim to prove endpoint reachability, obfuscation effectiveness, or DPI resistance.
- [ ] Review [pumbax/awg-analyzer](https://pumbax.github.io/awg-analyzer/) again when reachable; on 2026-12-19 the site could not be fetched by the research browser, so its implementation, source provenance, and license are unverified. Do not copy its code or assert its feature set.

### 33.2 AWG configuration generator and safe profile lifecycle

- [ ] Specify a deterministic generator that creates a new draft from explicit user choices and a validated server/profile template; preserve the current known-good config and never overwrite it implicitly.
- [ ] Validate key encoding/length, address families, endpoint syntax, MTU, keepalive, AllowedIPs, DNS, and version-specific obfuscation ranges before export; reject unknown directives unless the user explicitly chooses a non-runnable inspection-only export.
- [ ] Separate generic AWG generation from WARP account/device registration. WARP registration credentials and private keys must remain local where technically possible and must never be logged or sent to analytics.
- [ ] Add import preview, diff, duplicate detection, backup, rollback, profile labels, and explicit confirmation before switching the active tunnel.
- [ ] Add deterministic generated-config tests and compatibility checks against the exact pinned Android/Go/Windows client implementations; verify with Android 9+ and Xiaomi 15T Android 16 before release.
- [ ] Research [awgconfig.com](https://awgconfig.com/) as a reference only: its public page describes AWG 1.5/2.0/3.0/3.1 generation and an AGPL-3.0 open-source project, but the live generator/API and WARP registration/endpoint status were unavailable when checked on 2026-12-19. Its privacy text discloses server access logs containing client IP/request metadata retained for about 15 days, Cloudflare registration, Yandex Metrica, and external route-list sources. Do not send KSZ/user profiles to it; review exact source, dependencies, license obligations, and privacy before reuse.

### 33.3 Split-tunneling catalog manager and safe list ingestion

- [ ] Define a catalog schema with source URL/identity, source revision, retrieval timestamp, generated timestamp, schema version, license/attribution, content hash, optional publisher signature, expiry, route count, address-family counts, and per-service/rule provenance.
- [ ] Add read-only preview and diff before activation; show additions/removals, service names, IPv4/IPv6 counts, broad-prefix warnings, source freshness, license status, and exact route policy (DIRECT vs AMNEZIA_WG).
- [ ] Implement bounded download and strict JSON/domain/CIDR parsing; reject private, loopback, link-local, multicast, unspecified, reserved, local-zone, default-route, and unexpectedly broad prefixes unless an explicitly scoped and tested LAN policy requires them.
- [ ] Validate overlap/containment, route-count limits, duplicate normalization, DNS-derived IP provenance, ASN/country consistency where available, foreign CDN/cloud contamination, and unexpected DNS/public-resolver endpoints. A claimed country or ASN is not cryptographic proof.
- [ ] Stage snapshots separately, validate the entire candidate, then atomically activate; retain a last-known-good snapshot and roll back on parse, signature, freshness, route-count, or device-acceptance failure. Never partially apply a list.
- [ ] Add signature/trust-anchor provisioning, expiry/rollback protection, and documented publisher-key rotation before any remote catalog can affect runtime policy. Until then, downloaded catalogs remain preview-only.
- [ ] Keep source catalogs and generated output reproducible and pinned by revision/hash. Record source licenses and attribution; do not mirror or redistribute a source dataset until its own license is checked.
- [ ] Add route-budget profiles (mobile compact / desktop expanded) and test Android route-table limits. Avoid importing thousands of prefixes onto phones; expose per-service app-based alternatives where Android supports them, without pretending package-wide exclusions are per-domain rules.
- [ ] Ensure DNS answers and resolver sockets remain in the same route class as the destination under ADR-0003; catalog changes must invalidate affected DNS attribution/cache state safely and be generation-fenced across Wi-Fi/mobile handover.
- [ ] Test rollback, corrupted/truncated downloads, stale snapshots, key rotation, overlapping/broad prefixes, malicious JSON, DNS poisoning, CDN contamination, IPv4-only and dual-stack behavior, and active-tunnel update deferral.
- [ ] Do not enable catalog-driven DIRECT forwarding until ADR-0002's physical TCP/UDP forwarders, loop prevention, source verification, DNS consistency, handover cancellation, leak tests, and real-device packet captures pass.

### 33.4 External split-routing source research (no blind adoption)

Research snapshot checked 2026-12-19; upstream counts and update schedules are claims made by the respective projects and can change.

- [ ] Evaluate [lib4u/amnezia-tunneling-ru](https://github.com/lib4u/amnezia-tunneling-ru): README describes daily extraction from v2fly/domain-list-community, ~1,900+ domains/80 categories, full RU IPv4 and a compact ~650-prefix list. Its latest observed commit updates lists on 2026-12-19. The repository root did not expose a LICENSE file in the inspected listing; treat the repository's own license as unverified, and separately review the upstream v2fly data license before redistribution. Its full-country IP list is not a mobile default.
- [ ] Evaluate [w1zardz/amnezia-vpn-russia-split-tunneling](https://github.com/w1zardz/amnezia-vpn-russia-split-tunneling): README advertises daily builds, 71 services, 1,570+ domains, ~1,050 IPv4 routes, manifest/checksums, ASN/country checks, mobile JSON and Windows/macOS updater. README declares MIT and the repository contains LICENSE/NOTICE. Latest observed list commit was 2026-12-18. Review updater scripts and NOTICE before any reuse; do not adopt its desktop installer behavior (including application shutdown/SMB changes) into KSZ.
- [ ] Evaluate [pincetgore/amnezia-app-ru-list](https://github.com/pincetgore/amnezia-app-ru-list): README declares MIT; it builds IPv4 routes from RIPE ASN prefixes, DNS/ECS, fallback sources and static ranges, with tests and daily publishing. Latest observed commit was 2026-11-28, so freshness is behind the two daily-updated alternatives at this snapshot. Inspect config.yaml and generator tests for local/private ranges and DNS/CDN exclusions before using output; the project explicitly warns that excessive route counts can overflow Android routing tables.
- [ ] Compare candidate catalogs against a KSZ-owned validation corpus and live observations before selecting a default. Keep each source as an optional input, not a trusted authority; do not merge overlapping catalogs by union without provenance and conflict resolution.
- [ ] Publish a source/attribution inventory with exact commit IDs, file hashes, license conclusions, refresh timestamps, and a rejection reason for every source not selected.

### 33.5 Cloudflare WARP and MASQUE as isolated experimental transports

- [ ] Create a transport capability matrix for official WireGuard/WARP, AWG-wrapped WARP, MASQUE/HTTP CONNECT-UDP, HTTP/2 vs HTTP/3, DNS behavior, IPv4/IPv6, Android socket binding, authentication/registration, and fallback semantics.
- [ ] Prototype only behind an explicit experimental flag and a separate transport adapter; do not alter current AWG-first behavior, MTProto route policy, ByeDPI worker, or single-VpnService/TUN ownership.
- [ ] Define transport lifecycle, cancellation, bounded retries, network-generation binding, MTU/fragmentation behavior, DNS route class, keepalive, endpoint validation, and clean fallback/rollback before implementation.
- [ ] Test WARP registration and device limits, key/token secrecy, endpoint trust, server-side availability, Cloudflare terms, and failure behavior; no third-party generator or mirror may be a runtime dependency.
- [ ] Benchmark on Rostelecom Wi-Fi and MegaFon mobile separately, including IPv4-only/dual-stack, DNS, TLS, Telegram, YouTube, Discord, packet loss, latency, throughput, battery, and Wi-Fi/mobile handover. Record results; do not infer carrier compatibility from a clean-IP label.
- [ ] Research [warp-mirrors.vercel.app](https://warp-mirrors.vercel.app/) as a mirror directory only. The inspected page lists alternate hosting endpoints and a Telegram bot/channel; it is not evidence of a trusted WARP registration service, protocol implementation, or stable endpoint. No license or security guarantee was established.
- [ ] Research [warp-gen.cyb-portal.org](https://warp-gen.cyb-portal.org/) as an unverified third-party generator. Its public page advertises WARP/WireGuard profile generation and MASQUE/HTTP2 plus hybrid AWG+H2 modes, but source code, license, privacy/data handling, endpoint ownership, and reproducible build provenance were not established. Do not submit KSZ secrets or import its output without local validation.
- [ ] Research [warp-generation-config.github.io](https://warp-generation-config.github.io/) (additional link from the 2026-12-18 collection): page exposes AWG, Clash, WireSock, Xray, split-routing, DNS, IPv6, AWG 3.x, and MASQUE-related controls and attributes its base to llimonix and sageptr resources; some server choices require Telegram-bot registration. A clear license, source repository, key-handling/privacy statement, and endpoint trust model were not verified. Treat as a UI/feature reference only, not a trusted configuration source.
- [ ] Keep [Cloudflare's official MASQUE/WARP documentation](https://developers.cloudflare.com/warp-client/) and official protocol/client source as the authority for protocol semantics; third-party generator labels such as MASQUE or hybrid are not proof of standards compliance.

### 33.6 Network Combiner acceptance gates and priority

- [ ] Gate A — documentation/source inventory complete: pinned revisions, licenses, attribution, privacy and limitations reviewed; no code imported.
- [ ] Gate B — offline analyzer complete: bounded parser, fuzz/regression tests, secret redaction, and compatibility fixtures pass.
- [ ] Gate C — catalog manager preview-only: schema, signature/hash policy, staged atomic update, diff, rollback, and malicious-input tests pass.
- [ ] Gate D — profile generator isolated: deterministic output, import preview, backup/rollback, exact client compatibility, and no secret leakage pass.
- [ ] Gate E — route enforcement: ADR-0002/0003 packet, DNS, loop, handover, IPv4/IPv6 and real-device acceptance pass before DIRECT catalogs can be activated.
- [ ] Gate F — WARP/MASQUE remains experimental until independent security/privacy review, transport conformance, device/carrier measurements, and regression acceptance pass.
- [ ] Preserve current delivery order: stabilize and validate APK/known-good AWG+MTProto first; complete TUN/DNS/DoH and route-enforcement foundations next; only then implement catalog activation and experimental transports. This section does not supersede sections 0–12 or authorize broad refactors of the working AWG/MTProto/DPI path.

Research limitations (2026-12-19): [pumbax/awg-analyzer](https://pumbax.github.io/awg-analyzer/) was inaccessible to the research browser; its functionality and license remain unverified. The public [awgconfig.com](https://awgconfig.com/) page states AGPL-3.0 and disclosed privacy behavior, but its generator backend was unavailable during inspection. The lib4u repository listing did not show a repository LICENSE. The two WARP generator pages did not expose a verifiable license/source/privacy model during this review. These limitations are intentional roadmap constraints, not assumptions of maliciousness or proof that the projects are unsafe.

## 2026-12-19 research update — Network Combiner / ADR-0010

- Reviewed the current roadmap and ADR-0001 through ADR-0009 against the branch source state. The key existing boundaries remain: one Android VPN/TUN owner, classification separated from route enforcement, DNS kept within the selected route class, generation-aware handover, bounded recovery, privacy-safe diagnostics, and a deliberately minimal two-provider DoH pool.
- Added ADR-0010 as Proposed and linked it from the ADR index and implementation-review register. It governs no runtime behavior yet; it records untrusted-input, secret-handling, provenance, staged-update, license, and WARP/MASQUE isolation requirements.
- No imported config, route catalog, endpoint, or third-party generator was added to the app. No checklist item in this section is marked complete.

## 34. Prizrak-Core: Android integration as the third connection method

**Current status (2026-12-24): NOT AVAILABLE IN THE APP.** The pinned Core source audit, lifecycle patches, Go supervisor contract tests, and Kotlin physical-socket helper are preparation only. There is no Prizrak Android service, JNI/Core runtime bridge, active UI entry, or device-tested packet path. Do not describe Prizrak as an implemented or selectable method.

The implementation must follow ADR-0001 and ADR-0012: one VPN/TUN owner at a time; a dedicated normal app process `:prizrak`; the service creates the TUN descriptor and hosts JNI/Core in that same process; Core owns the accepted descriptor; shutdown and process death must be confirmed before another VPN owner starts. Existing AWG and ByeDPI paths remain unchanged.

### 34.1 Source and lifecycle preparation

- [x] Pin the audited Prizrak-Core source at `38cb06d3a5ee8205f00d638e7387525636ba0007`; record the Go/module and licensing provenance.
- [x] Audit the supplied TUN FD handoff and identify Core's cached-TUN restart and swallowed-startup-error hazards.
- [x] Add pinned-source lifecycle patches for cache invalidation, synchronous TUN startup error propagation, and shutdown serialization; upstream listener/hub tests are run by the dedicated CI workflow.
- [x] Add the Go lifecycle supervisor contract and fake-engine tests for duplicate start, failed start, exactly-once close contract, stop cleanup error, and same-FD/same-config restart. These tests do not call Prizrak-Core.
- [x] Add the Kotlin physical-network binder helper with fail-closed `VpnService.protect(fd)` then `Network.bindSocket(fd)` behavior and generation/network/source validation; connect it to Core socket hooks through the JNI callback. Host/static contracts exist, but Android runtime behavior remains unproven.
- [~] Validate lifecycle and socket-helper contracts in CI. Current evidence is source/host CI only; it does not prove JNI, Android service lifecycle, real Core packet I/O, or device behavior.

### 34.2 Native runtime and Android service — PARTIALLY IMPLEMENTED

- [~] Add and wire a dedicated Android `PrizrakVpnService` in process `:prizrak`; source, generated manifest registration, VPN permission flow, TUN creation, and service lifecycle handling exist. Android instrumentation and full runtime acceptance remain open.
- [~] Build the pinned and patched Prizrak-Core as Android shared libraries. The reproducible Go/NDK arm64-v8a build and generated-app packaging step pass in CI; additional ABIs are not yet built or supported claims.
- [~] Implement the JNI/Go bridge around Core configuration/start/stop with bounded config input, readiness/error reporting, serialized lifecycle, and shutdown. Host/static contracts and arm64 compilation exist; Android JNI execution and failure-path instrumentation remain open.
- [~] Connect Core TCP and UDP outbound socket hooks to Android callbacks. `VpnService.protect()` precedes `Network.bindSocket()` and connected sockets receive source-address verification; runtime packet-path and handover proof remain open.
- [~] Prove descriptor ownership on every path: rejected start leaves FD with caller; accepted start transfers ownership to Core; startup failure and shutdown close exactly once; no raw FD crosses process boundaries. Host lifecycle contracts exist, but Android FD instrumentation is still required.
- [~] Implement service-death handling and bounded stop handshake. Source-level cleanup and mutual-exclusion guards exist; process-death, TUN-revocation, and cross-engine handoff need Android instrumentation.
- [ ] Add Android instrumentation for start/duplicate-start/stop/duplicate-stop/startup-failure/same-config restart/recycled-FD/process-death and socket-protection failures.
- [ ] Add deterministic TCP, UDP, DNS, IPv4, IPv6, MTU, app-exclusion, Wi-Fi/mobile handover, and tunnel-loop tests against the actual pinned Core runtime.

### 34.2.1 Device-independent Android compatibility matrix

- [ ] Keep the implementation vendor-neutral: no Xiaomi/Pixel/Samsung-specific runtime branches, private APIs, or model-name checks. Use public Android `VpnService`, `ConnectivityManager`, `Network`, and NDK interfaces.
- [ ] Set Android API 28 (Android 9) as the minimum compatibility target; compile and run instrumentation on API 28 and at least one current Android API level.
- [ ] Require arm64-v8a as the initial production ABI. Add armeabi-v7a, x86_64, or x86 to the supported list only after the Core library, JNI bridge, generated APK packaging, and instrumentation pass for that ABI; emulator-only success does not imply physical-device support.
- [ ] Run emulator lifecycle/packet tests across the API/ABI matrix, then real traffic tests on representative physical devices from at least two OEM families. Record exact API, ABI, OEM, build fingerprint, and network conditions.
- [ ] Treat OEM background restrictions, process reclamation, battery optimization, VPN permission revocation, IPv6 availability, and Wi-Fi/mobile handover as test dimensions. Do not add manufacturer-specific workarounds without a reproduced defect and a portable fallback.
- [ ] Define support claims by the tested matrix, not by a single successful phone run. A device outside the matrix is not automatically certified, and no named phone is a hard product dependency.

### 34.3 Configuration, UI, and rollout

- [ ] Add explicit user-initiated Prizrak subscription/profile refresh: show last successful update and result, validate the full downloaded profile before activation, preserve the last-known-good profile on failure, and never silently replace an active profile. No automatic background subscription refresh; refresh must be cancellable, bounded, and must not interrupt an active tunnel.
- [ ] Translate a saved AWG profile into the pinned Core AmneziaWG outbound schema; validate every supported directive and reject unsupported directives instead of silently dropping them. Never log keys or secrets.
- [ ] Add a single main-screen **Методы подключения** entry with AmneziaWG, Prizrak-Core, and ByeDPI choices. Prizrak must be visibly marked experimental until all acceptance gates pass; do not add a button that cannot start a real engine.
- [ ] Enforce mutual exclusion and confirmed teardown across the three VPN methods. Keep MTProto Relay as a separate Telegram feature, not a fourth VPN method.
- [ ] Add Prizrak diagnostics for Core readiness, selected underlay/generation, socket protect/bind failures, TUN lifecycle, and redacted route status. Never include secrets.
- [ ] Run regression tests proving current AWG + MTProto behavior and existing ByeDPI behavior are unchanged.
- [ ] Validate on a device-independent Android matrix: API 28 (minimum) and a current Android API; arm64-v8a physical devices from at least two OEM families; emulator coverage for supported API/ABI combinations; Wi-Fi/mobile handover, packet captures, DNS/leak checks, stop/restart, and battery/thermal behavior. A named phone may be used as one sample, never as the product's target platform.
- [ ] Only after every build, lifecycle, packet, routing, regression, and device gate passes, expose Prizrak as a supported selectable method. Production-default changes require explicit user approval.

### 34.4 Current implementation boundary

The repository has no standalone Android application module in its Gradle settings: the root build includes only `:core`. The distributable app is generated by `scripts/prepare-engine.sh` from the pinned ByeDPIAndroid checkout. The generated-engine workflow now copies the Prizrak Android adapter, registers the dedicated service, integrates the profile UI, builds the pinned Core as an arm64-v8a shared library, and packages it into the generated app. This proves a reproducible arm64 build/package path, not a fully validated VPN: Android instrumentation, real packet flow, multi-ABI support, and device-independent acceptance remain open.


### 34.5 Performance, stability, and battery acceptance

**Priority: mandatory before Prizrak can leave experimental status.** Optimize for low idle cost, predictable resource use, and stable long-running sessions; do not trade routing correctness, leak protection, or recovery safety for lower benchmark numbers.

- [ ] Keep the Core fully stopped when Prizrak is disconnected; verify no orphan process, worker, timer, socket, foreground notification, or wake lock remains after stop, startup failure, and process death.
- [ ] Use event-driven Android network callbacks and lifecycle signals. Prohibit continuous network polling, permanent server ping loops, and unbounded retry/probe loops.
- [ ] Run server latency checks only on explicit user request, connection setup, or a bounded recovery decision; cap concurrency, apply timeouts/backoff, and cancel stale probes on underlay-generation changes.
- [ ] Keep subscription refresh user-initiated by default; bound download, parsing, and temporary memory, and never refresh while it can disrupt an active tunnel.
- [ ] Bound Core goroutines/workers, queues, buffers, DNS caches, logs, and retry state. Verify cancellation and resource release on every stop/restart/error path.
- [ ] Avoid unnecessary keepalives and wakeups; select protocol keepalive values based on measured NAT/session requirements, not aggressive fixed polling.
- [ ] Measure idle, light browsing, sustained download/upload, screen-off, overnight idle, Wi-Fi/mobile handover, reconnect loops, and thermal behavior across representative Android 9+ devices from multiple OEM families and a current Android release.
- [ ] Record reproducible CPU time, peak/steady RAM, wakeups, wake-lock duration, network bytes, battery-stat delta, temperature/throttling, startup/recovery latency, and tunnel throughput/packet loss. Compare against the same device/network baseline with Prizrak disconnected and against AWG where relevant.
- [ ] Set provisional engineering budgets for review after baseline measurement: near-zero Core CPU while idle with no traffic; no periodic probes while idle; target steady-state additional RAM at or below 100 MiB on representative arm64 hardware; no persistent wake lock; no unbounded growth during a long-duration soak. Record device, OEM, Android API, ABI, and workload with every measurement. These are targets, not measured guarantees, and must be revised only with recorded evidence.
- [ ] Run a minimum 8-hour mixed-use soak and a screen-off idle test; verify no crash, ANR, memory/FD/thread leak, stale connected state, unexpected wakeup loop, or material unexplained battery drain.
- [ ] Verify that performance optimizations preserve TCP, UDP, DNS, IPv4/IPv6, MTU, leak protection, physical-network binding, handover, and AWG/ByeDPI mutual exclusion.
- [ ] Publish before/after measurements and device/build/network conditions. Do not mark this section complete from compilation or host tests alone; require Android device measurements and regression evidence.

## 35. Gradual Rust adoption for the KSZ network control plane

**Status: PLANNED — architecture decision only.** This is not authorization for a full rewrite and does not change the current runtime or release scope.

Target approach: retain the existing Kotlin Android UI/service layer and the proven engine implementations (AmneziaWG, MTProto Relay, ByeByeDPI, and the pinned Prizrak-Core integration) while evaluating Rust for new shared networking/control-plane logic. Introduce Rust incrementally through a narrow, versioned JNI or UniFFI boundary only where it provides measurable safety or maintainability benefits.

- [ ] Write an ADR comparing Rust JNI/UniFFI, Kotlin, and the existing Go/native boundaries; document ABI, lifecycle, cancellation, panic/error propagation, build reproducibility, licensing, debugging, and Android 9+ compatibility.
- [ ] Define a narrow Rust module boundary for shared route decisions; Kotlin remains responsible for Android UI, permissions, foreground services, and Android lifecycle APIs.
- [ ] Prototype a pure, deterministic Rust RouteManager with no socket ownership initially: route state, explicit DIRECT/AWG/Prizrak/BLOCK outcomes, reason codes, and generation-fenced underlay changes.
- [ ] Add property-based and fuzz tests for route transitions, stale network generations, IPv4/IPv6 candidate filtering, error-stage classification, and fail-closed behavior; compare outputs against the existing Kotlin/Go policy before adoption.
- [ ] If the prototype demonstrates a concrete benefit, add the smallest JNI/UniFFI adapter with explicit ownership, bounded inputs, cancellation, panic containment, and versioned data contracts.
- [ ] Integrate only after Android 9+ build and lifecycle tests pass; verify Wi-Fi/mobile handover, socket binding, VPN mutual exclusion, process death, and no regression to existing AWG/MTProto/DPI/Prizrak paths.
- [ ] Measure binary size, startup latency, CPU, memory, battery, and debugging/build complexity against the current implementation; retain Rust only where results justify the added toolchain.
- [ ] Keep existing Go/C engines and working DPI/AWG production paths unchanged during the initial Rust rollout. Do not rewrite Prizrak-Core, ByeByeDPI, or the MTProto transport stack as part of the first phase.
- [ ] Require explicit review and a separate migration plan before any engine rewrite or expansion of Rust ownership into live sockets/TUN packet processing.

**Prototype status (2026-12-24):** an isolated, dependency-free Rust crate now exists at `rust-route-core/`. Its first slice mirrors the current Kotlin AWG/physical MTProto route decision, sticky physical-network selection, the 3-second invalid-network grace window, exact-route identity retention, and monotonic generation fencing. The next slice now mirrors the Kotlin IPv6 global-unicast admission rule (2000::/3), rejecting ULA, link-local, loopback, unspecified, multicast, and deprecated site-local ranges. It owns no sockets, Android objects, TUN descriptors, or runtime lifecycle. A dedicated `Rust Route Core` Actions workflow runs `cargo test --locked`. This remains a parity prototype only: Kotlin remains authoritative; IPv4 candidate classification, structured error-stage classification, property/fuzz coverage, and any JNI/UniFFI integration remain pending. Do not treat the prototype as production routing or as a completed migration.

**Ordering constraint:** stabilize and validate the current three VPN methods and MTProto routing first. Rust evaluation is a later, isolated engineering track; it must not delay Prizrak integration or destabilize current networking behavior.
Follow-up (2026-12-27, ADR-0009): DoH probe completion is now fenced in both directions. A stale failed probe cannot quarantine a provider after a newer live DNS success, and a stale successful probe cannot clear cooldown after a newer live DNS failure. Probe results are applied only when no newer live observation supersedes their start time; accepted/ignored outcomes are recorded in the bounded in-memory history. Regression tests cover stale failure, stale success, and current probe recovery. Android Engine CI and physical Wi-Fi/cellular validation remain required; no APK assembled, DPI and version unchanged.
Follow-up (2026-12-27, ADR-0009): DoH probe completion is fenced in both directions. A stale failed probe cannot quarantine a provider after a newer live DNS success, and a stale successful probe cannot clear cooldown after a newer live DNS failure. Probe results are applied only when no newer live observation supersedes their start time; accepted/ignored outcomes are recorded in the bounded in-memory history. Regression tests cover stale failure, stale success, and current probe recovery. Android Engine CI and physical Wi-Fi/cellular validation remain required; no APK assembled, DPI and version unchanged.

## 12. Amnezia Premium `vpn://` import for AWG (ADR-0013)

- [~] Add paste-from-clipboard input and strict bounded decoding for Amnezia `vpn://` envelopes. **Done for the Premium V2 AWG envelope:** the manager accepts pasted text, validates the official fixed Premium signature, bounded zlib payload, and service metadata (legacy qCompress length is checked separately), and does not start a tunnel. Static/security contract is covered by `scripts/test_amnezia_vpn_uri_import.py`; decoder edge cases are covered by core tests.
- [~] Pin and integrate official `libagw v1.0.8` inside the existing AmneziaWG Go 1.25 runtime. **Transport/JNI bridge patch is implemented** by `scripts/patch-awg-premium-gateway.py`; it does not add a second Go runtime or modify Prizrak's Go 1.22 build. Generated Android ABI compilation and runtime tests are still pending. `v1.0.9` requires Go 1.27 and is not selected.
- [ ] Provision the Gateway endpoint and public key from a reviewed, versioned source with a rotation strategy; never infer or hard-code them from the user key. Upstream Amnezia injects production public-key and S3 storage values at build time; KSZ still needs a reviewed source.
- [ ] Wire the transport bridge into the Android flow; provision the reviewed Gateway endpoint/public key/S3 endpoints; implement the `v1/config` payload, generate a local WireGuard key pair, send only the public key, decode the returned config, substitute the private key locally, and validate all AWG parameters.
- [~] Add encrypted subscription credential storage, deletion, backup exclusion/redaction. **Credential storage and deletion are implemented** in an Android Keystore AES-GCM `AtomicFile` under `noBackupFilesDir`; refresh/update semantics and last-known-good rollback remain pending.
- [~] Add tests for malformed/oversized URI, wrong service/protocol, missing API key, compressed-length mismatch, and secret-free diagnostics. Gateway error codes, response validation, key substitution, AWG 3 preservation, and cancellation tests remain pending.
- [ ] Add Android ABI CI and generated-app compile/lifecycle coverage. Verify Gateway import, connect, refresh, delete, and rollback on a real Android device before marking complete.
- [ ] Do not claim Premium `vpn://` import is supported until the Gateway request and resulting AWG tunnel are both verified. Existing `.conf` import remains unchanged.
Follow-up (2026-12-30, ADR-0013): corrected the UI navigation regression contract after adding the Premium `vpn://` item to the AWG configuration manager. The test now checks the actual action order (conf import, Premium subscription, saved profiles, whitelist, server builder) instead of stale pre-Premium indices. This does not complete Gateway retrieval or tunnel import; trusted Gateway environment and the full response-to-AWG path remain blocked/pending.


## 27. Rust networking core — approved direction, initial primitives implemented

The selected direction is a gradual Rust migration, beginning with a standalone portable MTProto core. This is an architectural roadmap decision only: no Rust runtime, JNI bridge, or production traffic path is claimed to exist in the Android app yet. Existing Kotlin UI/service lifecycle, AmneziaWG engine, Prizrak/Go components, and ByeDPI/DPI path remain in place during the migration.

- [ ] Create a dedicated Rust crate for the portable KSZ networking core with explicit typed configuration, result/error model, bounded resource ownership, cancellation, and deterministic shutdown.
- [ ] Define a narrow, versioned Kotlin/JNI ↔ Rust C ABI; validate all lengths, ownership, thread attachment, error propagation, and close-once behavior.
- [~] Port MTProto transport/recovery primitives first: typed failure stages, bounded circuit-breaker admission, IPv4/IPv6 candidate policy, and per-DC probe coordination are implemented as portable Rust primitives. The Rust probe coordinator now shares one completed result with same-DC waiters, bounds waiter duration, wakes waiters when an owner abandons a flight, and keeps different DCs independent. It is not wired into Android production traffic; JNI and runtime integration remain pending.
- [x] Initial Rust slice (2026-12-31): add a typed `FailureStage` / `TransportErrorKind` model, Android-parity stage ranking, and explicit circuit-breaker admission classification for DNS, candidate-policy, route-binding, cooldown/cache skips, TCP, TLS, WebSocket, MTProto EOF/handshake, and established-socket I/O. Rust CI: [run 52950014892](https://github.com/kote51/KoteStrategyZ-Mobile/actions/runs/52950014892); passed.
- [x] Rust circuit-breaker parity slice (2026-12-31): port the bounded CLOSED/OPEN/HALF_OPEN admission state machine with atomic concurrent admission, exponential capped backoff, skipped-probe handling, success reset, and deterministic virtual-clock tests. Rust CI: [run 52958258029](https://github.com/kote51/KoteStrategyZ-Mobile/actions/runs/52958258029); passed.
- [x] Rust per-DC single-flight admission slice (2026-12-31): keyed DC ownership and synchronized contention tests. Rust CI: [run 52958429357](https://github.com/kote51/KoteStrategyZ-Mobile/actions/runs/52958429357); passed.
- [~] Rust bounded probe-coordination slice (2026-12-31): shared result delivery, bounded waiter timeout, owner-abandonment wake-up, replacement of completed/abandoned flights, cross-DC independence, and external completion on underlay invalidation are implemented. Rust CI passed on commit `7295516130760e98195238fe339093e25785eac2`: [run 52981963292](https://github.com/kote51/KoteStrategyZ-Mobile/actions/runs/52981963292), including `cargo test --locked`. This remains a portable primitive; Kotlin production still uses CompletableFuture and lifecycle invalidation, with no Rust JNI/runtime wiring.
- [ ] Add Rust unit/property/fuzz tests and cross-check behavior against the existing Kotlin implementation before enabling the Rust path.
- [ ] Build and test Android ABIs through the pinned NDK toolchain; verify Debug/Release native linking without changing app version or producing release APKs as part of ordinary CI.
- [ ] Add an explicit feature flag and shadow/compare mode; do not send production traffic through Rust until parity and failure-injection criteria pass.
- [ ] Validate startup, cancellation, network handover, process death, resource bounds, and real Telegram end-to-end behavior on physical Android devices before switching the default.
- [ ] Evaluate any later AWG/Prizrak migration separately; do not introduce a second Go runtime or rewrite a working engine merely for language uniformity.
- [x] Preserve current engine boundaries during the migration plan: Kotlin remains Android UI and lifecycle owner; existing AWG, Prizrak/Go, and ByeDPI/DPI engines are not replaced by this roadmap item.


Follow-up (2026-12-31): Rust probe flights now expose `complete_active(dc_id, result)` for an external lifecycle fence such as underlay invalidation. The regression proves waiters receive the superseding error, a late owner completion is rejected, and a fresh generation can start a replacement flight. Rust CI run `52981963292` passed on `7295516130760e98195238fe339093e25785eac2`. This is not Kotlin/Rust production parity: Kotlin still owns the Android runtime and no JNI bridge or live traffic migration exists. No APK assembled; `main`, DPI, and app version unchanged.
