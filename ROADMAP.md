# KSZ Roadmap

Branch: `feature/telegram-multi-transport-engine`  
Status: actively tracked roadmap. All unchecked items remain planned until verified.

## Work tracking rules

Use the checkboxes below to track implementation status:

- `[ ]` Planned / not started.
- `[~]` In progress; code or investigation has started, but acceptance criteria are not yet met.
- `[x]` Implemented and verified; the required tests and evidence are recorded.

Only mark an item `[x]` when its stated acceptance criteria pass. A code change, successful compilation, or green unit test alone is not enough for network, routing, security, privacy, or lifecycle claims. Record supporting commit/PR, CI run, relevant test results, and real-device/network verification where applicable. If a regression appears, return the item to `[~]` or `[ ]`. Mark sub-items independently; do not mark a whole section complete while required sub-items remain open.


## 0. Stabilize the current build (first priority)

- [x] Complete and verify GitHub Actions run #1151 for commit `a431f22ba72ef3676f21982bc00cc8b4b06f76e5`; run succeeded (build-engine job and all required steps).
- [x] Confirm the Android APK is built, uploaded, available as artifact `KSZ-Android-0.7.1-ksz-alpha` (artifact `16498983789`, 61,711,564 bytes), and matches the intended code commit `a431f22`; subsequent branch commits through `e33a60e` changed documentation only. SHA-256: `f41ec3a9d15f5baeb8566fe84a58376d1ff0ba3a3f8c1d72e4391ba156c50a66`. Never present an in-progress or failed workflow as a release.
- [~] Validate the AWG underlay-handover fix: CI regression wiring passes and the code invalidates stale upstream client sessions while preserving the local MTProto listener; real-device Wi-Fi/mobile handover acceptance is still pending.
- [~] Re-run the full portable-core and Android APK workflows after the DNS/TUN foundation changes; the new source and native-engine hook must pass CI before the current branch build can be called stable.
- [x] Keep PR #3 open as a draft. Verified open, draft=true, not merged. Do not merge without explicit approval.

## 1. TUN integration in the existing AmneziaWG path

- [x] Inspect and identify the actual packet-processing loop and native `hev-socks5-tunnel` integration point before changing code. Audit recorded in `docs/TUN_AWG_PACKET_PATH_AUDIT.md`: the pinned AWG Go loop reads outbound packets in `device/send.go:RoutineReadFromTUN()` and writes decrypted inbound packets in `device/receive.go`; the Android TUN FD is passed through `awgTurnOn()`. ByeDPI/hev owns a separate, mutually exclusive `VpnService`; it is not the AWG packet loop.
- [ ] Wire the existing `PacketClassificationPipeline` into real TUN packet processing; classification alone is not packet interception or forwarding.
- [~] Add and harden a read-only DNS observer at the existing AWG TUN packet boundary; it is an observation/test foundation only and does not intercept, reroute, or block DNS.
- [ ] Implement packet handling with clear ownership, bounded queues/buffers, cancellation, backpressure, and safe shutdown/restart behavior.
- [ ] Intercept DNS traffic (UDP and TCP port 53) at the packet boundary and pass it to the internal DNS manager.
- [ ] Preserve the existing VPN ownership and traffic path. Do not create a second independent Android `VpnService` or TUN interface.
- [ ] Ensure resolver transport is routed through AmneziaWG, with explicit loop prevention and no unintended DNS leakage or physical-network bypass.
- [ ] Explicitly exclude/mark internal resolver transport flows so they cannot be intercepted recursively.
- [ ] Preserve non-DNS traffic behavior and existing app functionality.
- [ ] Handle IPv4 and IPv6 packets, TCP fallback, fragmentation/MTU constraints, malformed packets, and resource limits safely.
- [ ] Add a clear TUN state machine and watchdog for a stalled packet loop, without creating competing restart loops.

## 2. Expandable DNS provider manager

Build a provider registry that can be extended without redesigning the app. Initial providers to investigate and support where technically compatible:

- [~] Add a portable provider catalog and resolver-selection policy with manual pinning, latency EWMA, bounded exponential backoff, and automatic failover selection. The initial catalog contains four public DoH providers (Cloudflare, Google Public DNS, Quad9, AdGuard); CI verification is pending. This is policy/catalog code only, not active network I/O.
- [~] Add a bounded DoH transport primitive that uses an explicitly supplied Android `Network`, numeric bootstrap IPs, TLS hostname verification, DNS transaction-ID checks, and response-size limits. It is not yet invoked by TUN interception or verified against the live AWG network.
- [ ] Comss.one
- [ ] Zapret DNS (as a distinct targeted/selective DNS profile where applicable; do not assume it is a generic interchangeable resolver)
- [ ] Cloudflare
- [ ] Google Public DNS
- [ ] Quad9
- [ ] AdGuard DNS
- [ ] Mullvad DNS (public encrypted DNS service discontinued 2026-11-02; do not activate unless a replacement service is verified)
- [ ] Control D
- [ ] NextDNS
- [ ] DNS4EU

Provider support must be based on verified endpoints, protocols, profile requirements, and terms—not guessed URLs or copied configurations.

- [ ] Implement DoH first; add DoT and DoQ where compatible with the Android/AWG routing architecture and justified by tests.
- [ ] Support DNS UDP and TCP semantics at the interception boundary, including TCP fallback for large/truncated responses.
- [ ] Handle EDNS options and response codes correctly; preserve relevant query metadata.
- [ ] Handle DNSSEC-related records and validation status accurately. Do not claim validation unless a trusted validation path is actually implemented and tested.
- [ ] Implement secure bootstrap for resolver endpoints without creating a DNS recursion loop or leaking bootstrap queries outside the intended route.
- [ ] Keep provider-specific filtering/profile behavior explicit and user-visible.

## 3. Resolver health and automatic failover

- [~] Maintain a configurable resolver pool and health state per provider/endpoint. Portable per-provider health state is implemented; Android endpoint probing is not wired yet.
- [~] Accept measured latency, success/failure, and probe timestamps into the health controller; actual AWG-bound probe execution and timeout sampling remain pending.
- [~] Implement policy-level healthy-provider selection, failover, bounded exponential cooldown, and retry admission; live resolver switching and periodic network probes remain pending.
- [ ] Respect DNS TTL/cache semantics; distinguish positive and negative caching and invalidate stale state safely.
- [~] Add failure/recovery sample thresholds and cooldowns to the portable policy; active-traffic hysteresis validation remains pending.
- [ ] Record active resolver, transport, latency, failure reason, switch reason, and failover/recovery events without logging secrets.
- [~] Add manual pinning without silent fallback and automatic selection; the safe fallback profile and UI controls remain pending.
- [ ] Test provider failover during active traffic, network handover, and resolver recovery.

## 4. DNS/IP leak protection and fail-safe behavior

- [ ] Verify actual packet routes for DNS and resolver transport; a successful DNS answer alone does not prove it went through AWG.
- [ ] Prevent DNS leakage to the physical network during startup, reconnect, tunnel loss, network handover, and shutdown.
- [ ] Audit IPv4 and IPv6 routing separately, including AAAA queries, IPv6 default routes, and cases where only one IP family is available.
- [~] Add a pure fail-closed/fail-open DNS route policy that blocks unknown/unverified routes when FAIL_CLOSED is selected; packet-boundary enforcement and user mode integration remain pending.
- [~] The route policy now returns explicit degraded reasons/actions; UI reporting and enforcement in the live TUN path remain pending.
- [ ] Add automated leak/route tests and packet-level verification on real devices.

## 5. IPv4/IPv6 and layered diagnostics

- [~] Existing Network Lab probes DNS separately on IPv4 and IPv6; explicit record-level A/AAAA reporting and real-device acceptance remain pending.
- [~] Existing Network Lab records DNS, TCP, and TLS/certificate stages independently and now tags the first failed stage; WSS/MTProto stage integration and real-device acceptance remain pending.
- [ ] Do not label a failure as DNS when DNS succeeded and a later TCP/TLS/WSS/MTProto stage failed.
- [ ] Add controlled IPv4/IPv6 fallback and network-change recovery, with clear logs explaining each decision.
- [ ] Verify that DNS tests and resolver sockets actually use the intended AWG route.
- [ ] Measure latency, time-to-first-byte/response, timeouts, and packet loss where measurable.
- [ ] Provide a privacy-safe diagnostic report that redacts keys, tokens, credentials, and personal data.
- [~] Preserve cumulative TCP connection time and address-attempt count when IPv4/IPv6 probes fail; expose both in Network Lab output and event records. This improves failure evidence but does not change physical-underlay routing.


### Network diagnostics, retry, and ByeDPI strategy implementation notes (2026-12-12)

- [~] Network Lab now distinguishes a resolver failure from a successful DNS lookup with no A/AAAA record for the requested family; the latter is reported as `ADDRESS_FAMILY`, not a DNS outage.
- [~] Network Lab reports the resolved addresses for each family and the first failed stage; physical-underlay evidence remains explicitly separate from AWG/VPN route verification.
- [~] Service-engine retry policy now uses Android monotonic elapsed time for retry deadlines; bounded exponential backoff and safe-mode limits remain in place. CI verification is pending.
- [~] ByeDPI candidate testing now passes an argv array directly to the native preferences constructor, matching the live engine path and avoiding shell-style argument reparsing.
- [~] Candidate startup failures now preserve native result categories (`NATIVE_ARGS_REJECTED`, `NATIVE_LISTENER_FAILED`, and other exits) in redacted events, without recording strategy arguments or secrets.
- [~] The default ByeDPI strategy catalog limit is raised from 24 to 64 profiles per service so the bundled catalog is not silently truncated; each candidate still requires isolated native testing and guarded confirmation before live promotion.
- [ ] Verify native argument acceptance across the full catalog, CI on the final branch head, and real-device IPv4/IPv6 plus ByeDPI strategy trials on Xiaomi 15T and a second device. Source guards do not prove successful native startup or traffic routing.

Implementation note (2026-12-11): `DnsResolverHealthController` and `DnsLeakProtectionPolicy` provide portable policy foundations only. They do not perform DNS network I/O, bind resolver sockets to AWG, intercept/rewrite DNS packets, or enforce leak blocking yet. `NetworkDiagnostics` currently probes the selected physical Android Network, not the AWG tunnel; that distinction must remain explicit until route evidence is available.

## 6. MTProto transport manager and recovery

- [ ] Complete and validate Native TCP and WSS independently.
- [ ] For WSS, separately verify DNS, TCP, TLS handshake/certificate validation, WebSocket upgrade, and bidirectional data exchange.
- [ ] For Native TCP, verify socket connection and actual protocol response—not merely a connected socket.
- [ ] Use a valid end-to-end MTProto probe (including correct nonce/response validation) before marking a transport healthy.
- [ ] Select transports based on end-to-end health, latency, and stability rather than socket-open status alone.
- [ ] Implement bounded retries, circuit-breaker recovery, cooldowns, and controlled re-probing without permanent lockout.
- [ ] On Wi-Fi/mobile handover, invalidate stale sessions and reconnect without unnecessarily restarting the local listener.
- [ ] Track per-DC and per-transport outcomes and expose meaningful failure stages.
- [ ] Keep the official Telegram app separate; KSZ remains a local MTProto relay/proxy.
- [~] Add a CI regression gate for the nonce-matched MTProto resPQ health probe and correlated one-time client-session cleanup; full bidirectional client traffic and device acceptance remain pending.

### Current MTProto recovery correction — in progress

- [~] Replace permissive half-open retry admission with a monotonic-clock breaker: one half-open attempt after the full wait, exponential reopening capped at 30 seconds, and a five-second half-open guard.
- [~] Make the default upstream path deterministic: sequential WSS endpoint probes followed by Native TCP, with negative address caching disabled in simple mode.
- [~] Reset circuit state, sticky transport decisions, and negative address cache after AWG connection, underlay changes, and AWG route recovery.
- [~] Emit dc_unreachable only after a real upstream attempt; report skipped work separately with a reason and remaining cooldown.
- [ ] Verify virtual-clock 29s/31s, handover-reset, empty-candidate, and single-half-open tests in CI.
- [ ] Verify the acceptance log on Xiaomi 15T over one stable mobile underlay for at least 60 seconds.

## 7. Reliability of engines and application lifecycle

- [~] Add a watchdog for stalled or unexpectedly exited engines, with bounded restart attempts and backoff. Service-engine recovery is bounded; MTProto listener watchdog exists. Full cross-component stall detection and device acceptance remain pending.
- [~] Implement crash recovery and deterministic cleanup of sockets, workers, listeners, and native processes. MTProto relay startup is now single-flight per Service instance and cancels its owner job on destruction; deterministic recovery after OS process death and complete native-resource cleanup still require device verification.
- [~] Make start/stop/restart operations idempotent and safe under rapid user actions or Android lifecycle changes. Service-engine START/STOP/REPLACE and recovery are serialized through a lifecycle mutex; duplicate MTProto relay starts are ignored while the owner job is active. Rapid-action race tests, process-death tests, and real-device validation remain pending.



### Network handover recovery implementation notes (2026-12-11)

- [x] Compare physical-underlay snapshots on Android `onAvailable`, `onCapabilitiesChanged`, `onLinkPropertiesChanged`, and `onLost` callbacks instead of reacting only to first discovery.
- [x] Include validation state, IPv4/IPv6 presence and addresses, and DNS servers in the snapshot fingerprint so link changes on an existing Network trigger recovery.
- [x] Wait for at least one validated physical underlay before running MTProto recovery probes; expose `WAITING_FOR_NETWORK` instead of repeatedly probing without internet.
- [ ] Add automated Android callback/fault-injection tests and verify Wi-Fi/mobile handover, DNS changes, IPv4/IPv6 transitions, and loss of all underlays on physical devices.
- [~] Extend coordinated recovery to AWG tunnel reconnection: MTProto relay now observes the selected AWG VPN Network and keeps its listener/watchdog alive while the AWG route is temporarily unavailable; service-engine route revalidation and device acceptance remain pending.

### MTProto relay / AWG route recovery implementation notes (2026-12-11)

- [~] Observe the selected `kszawg` VPN Network independently from physical Wi-Fi/cellular networks: available, lost, capability, and link-property changes; CI and device validation are pending.
- [~] Keep the MTProto relay owner loop alive while AWG temporarily reports DOWN; expose `WAITING_FOR_AWG` rather than exiting the Service watchdog; CI and device validation are pending.
- [~] On AWG route loss/change, reset upstream circuit state and invalidate stale client/upstream sessions without replacing the loopback listener; CI and device validation are pending.
- [~] When the AWG route and peer handshake return, re-probe the local MTProto relay up to three times and publish READY/DEGRADED state; CI and device validation are pending.
- [ ] Add Android callback/fault-injection tests for AWG VPN loss/return and verify real WSS/TCP traffic source addresses on Xiaomi 15T and a second device; CI source guards do not prove packet routing.
- [ ] Confirm stop/disconnect semantics, service teardown, and no restart loops during intentional AWG shutdown.

### Lifecycle implementation notes (2026-12-11)

- [x] Add single-flight startup ownership to AmneziaMtProtoRelayService; reject duplicate START while its startup/watchdog job is active.
- [x] Use stopSelfResult(startId) so completion of an older relay start cannot stop a newer service start.
- [x] Serialize service-engine START, STOP, REPLACE, profile replacement, and scheduled recovery through one lifecycle mutex.
- [ ] Add automated concurrency tests for duplicate START, START/STOP, repeated REPLACE, recovery-vs-STOP, and process recreation.
- [ ] Verify on Xiaomi 15T and a second Android device: rapid start/stop, screen-off, Wi-Fi/mobile handover, force-stop/process death, and VPN permission revocation.
- [ ] Confirm no duplicate listeners/native workers remain after each scenario and that all retries remain bounded.
- [~] Recover after physical network handover: MTProto relay now detects validated-state, IPv4/IPv6 address, DNS, and link-property changes; stale upstream sessions are invalidated and health is re-probed only after a validated underlay and AWG route are available. Process-death, sleep/wake, VPN-permission revocation, and full engine/AWG reconnection remain pending.
- [ ] Avoid restart storms, orphaned workers, port conflicts, and stale "connected" states.
- [ ] Monitor battery and resource use; use adaptive probe intervals and avoid unnecessary background polling.
- [~] Add source-level CI guards for the relay listener watchdog, periodic upstream health checks, bounded service-worker recovery, manual-stop cancellation, and native worker cleanup. Process-death, sleep/wake, and real-device recovery acceptance remain pending.

## 8. Configuration, data safety, and diagnostics

- [ ] Preserve the current database, settings compatibility, UI flows, and working functionality; use migrations only when genuinely required.
- [ ] Add tested database migrations and rollback/recovery strategy before schema changes.
- [ ] Provide configuration backup/restore with validation and compatibility checks.
- [~] Store secrets using Android-appropriate secure storage; AWG config and MTProto shared secret use Android Keystore AES-GCM stores. Audit and migrate any remaining sensitive settings; never write keys, tokens, credentials, or sensitive config values to logs or diagnostic exports.
- [~] Keep persistent event logging bounded, rotated, copyable, and exportable to TXT. Existing journal is capped at 128 KiB with a 96 KiB retained tail and supports copy/TXT export; credential, bearer-token, URL-query-secret, and private IPv4 redaction has been hardened with a CI source guard. Runtime redaction tests and broader privacy review remain pending.
- [ ] Add a redacted diagnostic bundle with app/build/device/network state and relevant event history.
- [ ] Make engine updates/version compatibility explicit and verify bundled binaries before use.
- [ ] Handle corrupt, missing, or incompatible configuration without destroying the last known-good settings.

Implementation note (2026-12-11): the first point-8 change hardens KszEventLog.safeToken() and adds scripts/test_event_log_privacy.py to the Android CI workflow. This is a source-level regression guard, not a substitute for runtime tests. No configuration backup/restore or database migration has been implemented yet.

## User roadmap items 9–12: live routing, split routing, DNS through AWG, DNS leak protection

Status is intentionally conservative and maps to the user's numbered list:

- [~] **9. Live service routing — partial.** Native per-service DNS/IP classification and worker-port dispatch exist in the ByeDPI/hev VPN path; isolated service workers are verified before publication. This is not yet a service-aware router inside the AmneziaWG TUN path.
- [ ] **10. Split routing — not complete.** No verified AWG per-app/per-domain/per-service split policy is active. Do not silently bypass AWG or infer that the ByeDPI route dispatcher provides AWG split tunneling.
- [~] **11. DNS through AWG TUN — packet-adapter core started.** In addition to the read-only TUN observer and network-bound DoH primitive, a separate Draft branch now adds an injected-resolver Go adapter core for complete IPv4/IPv6 UDP/53 packets, DNS transaction/question validation, response packet construction/checksums, a 1232-byte UDP response cap with TC fallback, and Go regression cases. It is not yet wired into RoutineReadFromTUN, has no concrete AWG-bound resolver bridge, does not reinject via tun.Device.Write, and does not implement TCP/53. End-to-end DNS forwarding is still incomplete.
- [~] **12. DNS leak protection — policy only.** A fail-closed/fail-open policy exists, but it is not enforced at the AWG packet boundary. No packet capture has yet verified absence of DNS leakage on physical Wi-Fi/mobile interfaces.

Implementation boundary and acceptance sequence: `docs/LIVE_ROUTING_DNS_AWG_PLAN.md`. CI guard: `scripts/test_routing_dns_awg_milestones.py`. These checks prevent overclaiming; they do not prove live packet routing or leak protection.

## 9. Routing and future transport extensions

- [ ] Plan service-aware routing rules for YouTube, Discord, Telegram, Instagram, and other supported services, with clear precedence and conflict handling.
- [ ] Explore split routing only after core TUN routing and leak protection are stable.
- [ ] Future compatibility investigation: SOCKS5, HTTP CONNECT, and additional MTProxy transport options over AmneziaWG.
- [ ] Treat these as a later phase; do not destabilize the current MTProto relay, DNS manager, or existing engines to add them.
- [ ] Keep any third-party service credentials isolated, securely stored, and out of logs.

## 10. UI and user controls

- [ ] Show truthful VPN/TUN, DNS provider/transport, resolver health, latency, MTProto transport, and recovery state.
- [ ] Show automatic-switch and recovery reasons in understandable language.
- [ ] Provide Auto and manual modes, resolver selection/pinning, and clear controls without silently overriding user choices.
- [ ] Keep service-specific controls and diagnostics understandable; distinguish "socket connected" from "service verified".
- [ ] Preserve current UI flows and settings; make new options additive and backward-compatible.
- [ ] Provide a clear safe/degraded state when a component is unavailable instead of a misleading green connected indicator.

## 11. Validation, compatibility, and release gates

- [ ] Add unit, integration, regression, and packet-level tests for TUN processing, DNS parsing/interception, resolver selection, failover/backoff/recovery, bootstrap, IPv4/IPv6, AWG routing, loop/leak prevention, and MTProto end-to-end behavior.
- [ ] Add lifecycle tests for engine crashes, cancellation, repeated start/stop, network handover, and process recreation.
- [ ] Run regression checks before every APK build and keep CI failures visible; do not weaken tests just to obtain a green build.
- [ ] Test Android 7+ compatibility, including the primary Xiaomi 15T / Android 16 setup and available secondary Android/network combinations.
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
- [ ] 8. Complete MTProto end-to-end transport selection and recovery.
- [ ] 9. Add watchdog, crash recovery, backup/restore, and lifecycle hardening.
- [ ] 10. Add service-aware/split routing and investigate SOCKS5, HTTP CONNECT, and extra MTProxy options.
- [ ] 11. Finish UI polish, battery/resource optimization, and broader device validation.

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

- [ ] Establish a consistent KSZ brand system: graphite/dark surfaces, controlled electric-cyan active states, violet automation accents, turquoise DNS accents, orange warnings, and red critical states. Avoid excessive neon and preserve readable contrast.
- [ ] Develop an original **Cyber Cat** mascot and app-icon family. Define consistent idle, active, warning, and error expressions/states; do not copy an existing character or brand.
- [ ] Redesign the main dashboard around a clear connection/core status, with compact indicators for AmneziaWG, DNS, MTProto, IPv4/IPv6, and the current network (Wi-Fi/mobile).
- [ ] Keep the primary AmneziaWG, MTProto, and Diagnostics actions prominent, accessible, and connected to real application handlers and truthful state.
- [ ] Create a **Network Intelligence** view that explains the actual device → AWG → resolver/transport path, with live state, latency, and errors. Any illustrative topology must be labelled as conceptual until backed by measured routing data.
- [ ] Add an interactive route/topology visualization only for paths and components that the app can verify; distinguish verified, unavailable, and inferred links.
- [ ] Design branded connection, reconnection, DNS failover, and diagnostics-progress animations. Keep them short, informative, and non-blocking; provide reduced-motion and battery-saving behavior.
- [ ] Define a reusable design system: spacing, typography, color tokens, surfaces/cards, buttons, fields, status indicators, charts, iconography, and interaction states.
- [ ] Support dark and light themes with consistent semantic colors and contrast.
- [ ] Add optional personalization: accent-color choices, compact/comfortable density, animation controls, and dashboard widget visibility, while keeping safe defaults.
- [ ] Add a **Network Analytics** screen for history and trends such as latency, resolver switches, transport health, and failure stages; clearly label missing or unavailable measurements.
- [ ] Add a **Live Network Terminal** for readable event streaming, filtering, copy/export, and redaction. Keep it separate from raw secret-bearing configuration and enforce bounded log retention.
- [ ] Create a branded splash/boot sequence and consistent empty, loading, permission, offline, degraded, and error states.
- [ ] Ensure responsive layouts, touch-target sizing, screen-reader labels, scalable text, and accessible color contrast.
- [ ] Optimize illustrations, animations, and rendering for Android 7+ and lower-powered devices; avoid unnecessary battery, memory, or startup cost.
- [ ] Validate the visual system on real devices and multiple screen sizes before treating concept art as final UI specification.

Concept-art deliverables:
- [ ] 1. KSZ logo and app-icon explorations, including the original Cyber Cat.
- [ ] 2. Main dashboard and connection-state mockups.
- [ ] 3. Network Intelligence/topology and diagnostics mockups.
- [ ] 4. DNS provider/failover and MTProto transport-state mockups.
- [ ] 5. Analytics and Live Network Terminal mockups.
- [ ] 6. Light/dark theme and accessibility/personalization examples.
- [ ] 7. Motion storyboard for connect, reconnect, resolver switch, and diagnostics.

UX acceptance criteria:
- [ ] Visual polish must never imply a connection, route, DNS validation, or service health that has not actually been verified.
- [ ] Status must be communicated with text and/or icons as well as color.
- [ ] Existing core actions and settings remain available; new design work is additive and regression-tested.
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

- [ ] Measure app and engine CPU, memory, battery impact, startup time, latency, throughput, and thermal/resource pressure where Android exposes reliable data.
- [ ] Track probe overhead and adapt probe frequency to network state, battery, and user-selected mode.
- [ ] Detect resource leaks, excessive retries, stalled workers, and sustained high resource use.
- [ ] Compare performance before/after changes using repeatable tests and clearly state measurement conditions.
- [ ] Keep performance telemetry local by default and avoid continuous high-cost benchmarking in normal operation.

## 20. Compatibility and Device Intelligence

- [ ] Maintain a tested compatibility matrix for Android 7+ and supported CPU ABIs.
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

