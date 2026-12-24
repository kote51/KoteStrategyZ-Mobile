# PR #43 — Extended roadmap execution tracker

Target branch: `fix/dpi-probe-recovery-preserve-ui`  
Protected baseline: build 42 / `integration/ksz-premium-r8-off` remains unchanged.  
Scope requested: roadmap sections 4, 7, 8, and 13–25.

## Tracking rules

- `[ ]` Not implemented.
- `[~]` Existing foundation or implementation started; acceptance is incomplete.
- `[x]` Fully implemented and verified against the acceptance criteria.
- CI/source-contract checks do not prove real packet routing, leak prevention, device lifecycle behavior, security, or service availability.
- No MTProto relay redesign and no second Android VPN/TUN owner.
- Do not mark a feature complete without a commit, named test(s), CI run, and device/network evidence where applicable.

## Current baseline evidence

- PR #43 head at tracker creation: `ad35cfec1f9c9dac18b49a9e56185429979d8d83`.
- GitHub Actions run #1693 (`49107994947`): successful.
- Build job passed core/MTProto tests, native per-service routing classifier, QUIC classification, service failover wiring, DNS policy/IPv4-IPv6 diagnostic contracts, DPI startup contract, UI contracts, AWG DNS observer tests, APK build, per-ABI packaging, signing and alignment verification.
- Artifact: `KSZ-Android-0.7.1-ksz-alpha`, artifact ID `16674127588`.
- This CI run is evidence for the code at the above SHA only; it is not device acceptance.

## Per-section execution ledger

### 4. DNS/IP leak protection and fail-safe behavior — [~]
- [x] Portable fail-closed/fail-open route policy exists, with explicit block/forward/degraded actions and unit-test contract.
- [x] Audited the actual Android boundary: the official GoBackend owns the only AWG TUN; the current DoH transport is network-bound but not wired to DNS interception. Added `docs/PR43_AWG_DNS_ENFORCEMENT_BOUNDARY.md` documenting the safe integration boundary and why policy-only code is not active leak protection.
- [ ] Connect policy to the actual packet boundary in the existing AWG TUN path.
- [ ] Verify resolver bootstrap and DNS packets actually traverse AWG; prove no physical-network leakage.
- [ ] Verify IPv4 and IPv6 independently during startup, reconnect, tunnel loss, handover, and shutdown.
- [ ] Add packet-level leak tests and real-device evidence.
- Acceptance: captured route/interface evidence demonstrates expected AWG path and blocked leakage; policy-only tests are insufficient.

### 7. Engine reliability and application lifecycle — [~]
- [x] Independent worker launch/stop and bounded engine recovery foundations exist.
- [x] Add a shared 10-second elapsed-time SOCKS readiness watchdog for initial and duplicate starts: a live worker without a usable listener is stopped and enters the existing bounded recovery path; manual stop/profile replacement is guarded. Connect and handshake reads are bounded by the remaining deadline.
- [x] Add source-contract regression coverage for both readiness call sites, timeout guards, and the elapsed-time deadline (device/fault-injection acceptance remains pending).
- [ ] Add watchdog coverage for stalled/exited engines and deterministic cleanup of all worker/socket/listener resources.
- [ ] Verify idempotent rapid start/stop, cancellation, process death, sleep/wake, permission changes, and network handover.
- [ ] Prove no orphan workers, port conflicts, restart storms, or stale CONNECTED state.
- Acceptance: lifecycle/fault-injection suite plus device tests for repeated actions and process/network transitions.

### 8. Configuration, data safety, and diagnostics — [~]
- [x] Versioned preferences backup/restore exists and excludes sensitive-key classes.
- [x] Persistent event journal exists with allow-listed metadata, redaction, bounded 128 KiB retention, and atomic latest diagnostic snapshot.
- [ ] Add backup/restore compatibility, malformed-input, rollback, and migration tests; audit key filtering for false negatives.
- [ ] Verify event-log crash safety, concurrent writers, rotation boundaries, export/copy UX, and secret redaction.
- [ ] Add a redacted diagnostic bundle with build/network/device context and explicit limitations.
- Acceptance: adversarial backup tests, log rotation/redaction tests, and export inspection with synthetic secrets.

### 13. Visual identity and UX — [~]
- [~] Add KSZ Cyber Cat vector launcher icon for legacy and adaptive Android launchers (API 24+); CI contract verifies manifest/resource wiring.
- [x] Branded dashboard, motion, DPI visual shell, and corresponding CI contract checks exist.
- [ ] Audit all screens for consistent design tokens, dark/light contrast, accessibility, and reduced-motion behavior.
- [ ] Verify real dashboard states are sourced from observed component state, not decorative/inferred status.
- [ ] Add/verify Network Intelligence and route topology only where measured evidence exists.
- Acceptance: generated Android UI tests/screenshots plus state-source audit; conceptual topology must be labelled.

### 14. Security Center — [ ]
- [ ] Threat model and security boundaries for configs, keys, logs, backups, binaries, and local IPC.
- [ ] Verify Android secure storage for secrets and prevent secrets in logs/backups/diagnostic exports.
- [ ] Add component/binary integrity and TLS/certificate validation reporting.
- [ ] Add structured security events and safe rollback/reporting.
- Acceptance: security-focused tests with synthetic credentials, tampered artifacts/configs, and documented limitations.

### 15. Smart Network Intelligence — [ ]
- [ ] Build explainable orchestration over measured DNS, TCP, TLS, WSS, MTProto, UDP, IPv4/IPv6 and stability.
- [ ] Add bounded adaptive selection/recovery and deterministic manual override.
- [ ] Keep learning local and provide reset/disable controls.
- Acceptance: deterministic policy tests and network-transition device tests; no decisions from unverified socket state.

### 16. Network Profiles — [~]
- [x] Pure network-kind selector and regression coverage for Wi-Fi/Cellular, identity changes, profile changes, and disabled-profile fallback.
- [x] Versioned Android SharedPreferences store for Home Wi-Fi, Mobile, Public Wi-Fi, and Custom slots; malformed/unknown data is rejected without overwriting the stored value.
- [x] Observe validated non-VPN physical networks and resolve the active default network without guessing when multiple candidates are ambiguous.
- [x] Store Wi-Fi link identity only as an opaque SHA-256 digest; never persist SSID/BSSID/raw network names. Matching is conservative and may not survive DHCP/DNS/link changes.
- [x] UI controls for automatic selection, manual profile pinning/unpinning, and per-profile IP-family mode.
- [x] Selection decisions and profile changes are recorded as safe metadata only; no automatic route change or VPN reconnect.
- [ ] Select strategy IDs from a validated engine-supported catalogue; current saved strategy IDs are metadata and are not translated into engine arguments.
- [ ] Apply selected strategy/IP-family policy to the DPI engine behind explicit opt-in, confirmation, and bounded recovery; do not touch AWG or create a second TUN.
- [ ] Per-profile resolver/transport/probe/fail-safe policies and Android preference migration/round-trip tests.
- [ ] Device validation for Wi-Fi/mobile handover, profile pinning, DHCP changes, and ambiguous/missing network identity.
- Acceptance: persistence/migration tests and active-session handover tests.

### 17. Self-Diagnostics and Repair — [ ]
- [ ] Self-check for TUN, AWG, DNS, resolver routes, MTProto listener and service engines.
- [ ] Safe isolated repair actions, confirmation for disruptive actions, and last-known-good preservation.
- [ ] Structured repair report with action/result/limitations.
- Acceptance: fault-injection matrix proving detection and bounded repair without collateral restart.

### 18. Update and Recovery Center — [ ]
- [ ] Component/app version and compatibility inventory.
- [ ] Update integrity verification, settings backup, restore validation and recovery history.
- [ ] Safe recovery from interrupted/failed updates within Android signing/package constraints.
- Acceptance: interrupted-update and rollback tests; verify signing identity and settings compatibility.

### 19. Performance Lab — [~]
- [x] Performance-aware animation policy and CI contract exist.
- [ ] Measure startup, CPU, memory, battery, latency, throughput and probe overhead under documented conditions.
- [ ] Detect resource leaks, retry storms and sustained pressure; adapt probes safely.
- Acceptance: repeatable before/after measurements on device; no unmeasured performance claims.

### 20. Compatibility and Device Intelligence — [~]
- [x] Build preparation enforces minSdk 24 (Android 7.0) and builds ABI-specific APKs.
- [ ] Maintain verified Android/API/ABI/device compatibility matrix.
- [ ] Test Xiaomi 15T/Android 16 and available secondary devices, background restrictions and VPN lifecycle.
- Acceptance: install/launch/upgrade and network tests on each claimed device/API/ABI combination.

### 21. Privacy Center — [~]
- [x] Event journal uses allow-listed fields and redaction foundations; backup excludes sensitive-key patterns.
- [ ] Add user-visible data inventory, inspect/export/erase controls, retention settings and clear local-only policy.
- [ ] Audit all exports and identifiers for minimization/redaction.
- Acceptance: export/privacy review using synthetic personal identifiers and secrets.

### 22. Developer and Experimental Lab — [ ]
- [ ] Add opt-in isolated experimental settings for DNS/transports/routes/probes.
- [ ] Clearly label stable/experimental/unsupported capabilities and prerequisites.
- [ ] Add automatic safe disable/rollback after bounded failures.
- Acceptance: experiments cannot alter stable path unless explicitly enabled; fault tests prove isolation.

### 23. Network Radar / Adaptive Core / Health Score — [ ]
- [ ] Network Radar displays only verified measured paths and clearly labels unknown/inferred links.
- [ ] Adaptive Core coordinates independently verified subsystems without becoming a second VPN.
- [ ] Health Score exposes measured factors and missing evidence; never treats socket-open as service success.
- Acceptance: UI data provenance tests and scenarios with intentionally missing/failed measurements.

### 24. Priority and delivery gates — [~]
- [x] Dependency-aware roadmap and CI release workflow exist.
- [ ] Define mandatory feature-specific test gates and real-device evidence for routing/security/lifecycle changes.
- [ ] Publish release evidence with source SHA, workflow, signing identity, artifact hashes and compatibility results.
- Acceptance: release checklist blocks incomplete critical gates and links every claim to evidence.

### 25. Engineering guarantees — [~]
- [x] TUN ownership audit, regression scripts, bounded event journal, and APK signing/alignment checks exist.
- [ ] Document canonical architecture and single-owner contracts for TUN, routes, sockets, workers, listeners and state.
- [ ] Add observed-route evidence, packet-level fault injection, protocol conformance and Safe Mode.
- [ ] Add reproducible release metadata/SBOM where feasible and complete artifact verification.
- [ ] Add correlated event timeline and known-issues register.
- Acceptance: architecture review, fault-injection suite, protocol tests, recovery tests and release evidence; green CI alone is not sufficient.

## Immediate execution order in PR #43

1. Section 4 boundary audit is documented. Next, identify a supported packet hook in the upstream AWG backend; do not create another VPN service or claim active DNS enforcement before packet/device evidence.
2. Extend section 7 lifecycle/fault tests around existing worker recovery.
3. Harden section 8 backup/logging with adversarial tests and export inspection.
4. Audit section 13 state binding/accessibility and retain current AndroidX preference implementation.
5. Implement sections 14, 16–18 and 21 as isolated, testable foundations; do not claim end-to-end security/recovery until device evidence exists.
6. Add measurement harness for section 19 and compatibility matrix for section 20.
7. Keep sections 15, 22, 23 behind verified foundations; do not introduce an unverified central orchestrator.
8. Complete section 24/25 gates and publish evidence before any release claim.

## Protected boundaries

- Build 42 and its branch are not modified by this work.
- Do not rewrite or restructure the MTProto relay as part of DPI work.
- Do not create a parallel Android VPN/TUN service.
- Do not silently bypass AmneziaWG.
- Do not mark sections complete solely because a source-contract test or APK build passes.

## Update 2026-12-13 — MTProto client-init diagnostics and continued execution

- Current PR head before this note: `ad59616835b1092f07f579734aa3c14ca1dc60b2`.
- Added `MtProtoHandshakeInspector.failureReason()` to classify rejected local client init without recording handshake bytes or secret material.
- `MtProtoProxyServer.handleClient()` now reports a bounded diagnostic category for `INVALID_MTPROTO_HANDSHAKE`; it does not change upstream routing, WSS, probe, crypto-session, or AWG socket behavior.
- Added portable regression coverage for invalid length, invalid secret length, secret/header mismatch, and unsupported DC.
- Validation in progress at note creation:
  - Portable core run `49125230847` (#801).
  - Android engine/APK run `49125228700` (#1718).
- User-provided device logs prove AWG DNS resolution, VPN source address verification, TCP, TLS, WebSocket HTTP 101, and upstream `resPQ_nonce_matched`. They do not prove the incoming Telegram-to-local-KSZ handshake succeeds.
- Source audit located `INVALID_MTPROTO_HANDSHAKE` at the local 64-byte client-init parser (`MtProtoHandshakeInspector.inspect`), before `connectRelay()`. The new diagnostic separates invalid length, invalid secret/header, and unsupported DC without exposing secrets.
- No claim of end-to-end Telegram connectivity is made until the next device log shows `mtproto_client_connected` / `mtproto_client_session_started` and sustained bidirectional data.

### Remaining execution sequence

1. Continue section 4 only through a supported existing-AWG packet boundary; no second TUN and no physical-network DNS fallback.
2. Extend section 7 with lifecycle/fault-injection tests and verify cleanup under cancellation/repeated start-stop.
3. Extend section 8/21 with adversarial backup, log-redaction, bounded rotation, export and privacy checks.
4. Finish section 16 by validating strategy IDs, adding an explicit DPI-only apply/confirmation path, and testing network handovers; keep AWG routing untouched.
5. Audit sections 13/14/17/18 for measured UI state, security boundaries, repair isolation, update integrity and rollback.
6. Build sections 15/19/20/22/23 only on measured signals, with bounded policies, device measurements, compatibility evidence and opt-in experimental isolation.
7. Finish sections 24/25 with required test gates, architecture/ownership contracts, reproducible artifact hashes and known-issues evidence.

All unverified packet routing, device lifecycle, performance, compatibility and UI acceptance items remain `[~]` or `[ ]`; no checkbox is promoted based only on CI.

## Update 2026-12-13 — Settings backup UI and build #1722

- Android workflow #1722 (run `49125488804`) completed successfully for commit `585093e7501c15029e8cb4f302db4f9d386eb1a0`; portable core #804 (run `49125491345`) also succeeded.
- Artifact `16681960692` downloaded. All five APK ZIP payloads passed local `unzip -t`; APK SHA-256 values match the artifact's `SHA256SUMS.txt`. CI's `Verify every APK signature and alignment` step passed.
- Added user-visible Settings Backup controls to Network Lab:
  - Export uses Android Storage Access Framework and JSON MIME type.
  - Import uses Android Storage Access Framework and bounded read (1 MiB maximum).
  - Restore is gated by a confirmation dialog and uses the existing versioned/sensitive-key-filtered `KszSettingsBackup.restore`.
  - Import/export failures are reported without writing raw file contents to the event log.
- Extended `scripts/test_backup_event_log_privacy.py` to enforce the UI controls, bounded input, and explicit restore confirmation.
- These changes are under validation in Android workflow #1724 (run `49129015498`). Do not call them build-verified until that run passes.
- Backup export covers the existing default shared-preferences contract only; it does not yet include every adapter-owned preference namespace or the separate network-profile store. Do not describe this as a full-device/config backup.


## Update 2026-12-13 — Section 16 physical-network profile selection

- Android workflow #1725 (run `49129059064`) completed successfully for the settings-backup UI revision; the Android build job conclusion is `success`.
- Added `NetworkProfileRuntime`: loads versioned profiles from the dedicated `ksz_network_profiles` preferences namespace and resolves a validated physical network through `NetworkProfileSelector`.
- Wi-Fi Home/Public/Custom slots require an exact SHA-256 opaque identity match. Raw SSID/BSSID/network names are neither read nor persisted. An unrecognized Wi-Fi safely uses the default profile rather than being guessed as Home or Public.
- Cellular selects the Mobile slot; Ethernet/Other can use Custom. Explicit pinning takes precedence; disabling automatic switching falls back to the default profile.
- Network Lab now observes validated physical networks through `KoteNetworkMonitor`, resolves only Android's active physical network (or a sole unambiguous candidate), displays the selected profile, and records only safe decision metadata.
- Added an explicit “Сохранить профиль текущей сети” action. It stores the current default strategy in the selected Home Wi-Fi/Public Wi-Fi/Mobile/Custom slot; Wi-Fi identity is stored only as an opaque SHA-256 digest.
- This is selection and persistence only. It does **not** apply engine arguments, reconnect DPI/AWG, alter routes, or start a VPN. A future step must add a validated strategy-ID catalogue and explicit apply/confirmation flow before any engine change.
- Extended `scripts/test_network_profile_store.py` to enforce persistence, privacy, validated-network gating, active-network resolution, and no-route-change integration.
- Pending: run the updated portable and Android CI workflows; add Android SharedPreferences migration/round-trip tests and device handover tests. No real-device acceptance is claimed.


### Section 16 implementation refinement — 2026-12-13

- Added a safe default-profile decision even before any named network slot is saved; malformed stored JSON still falls back in memory and is never overwritten automatically.
- Added explicit profile enrollment for the currently validated network. Wi-Fi enrollment is refused when Android has not supplied a usable link fingerprint; no shared empty-hash identity is generated.
- Saving a slot preserves an existing manual pin. Runtime resolves Android's active physical network when identifiable; if VPN ownership or multiple physical candidates make it ambiguous, it does not guess.
- The profile runtime is intentionally selection-only. It does not interpret opaque strategy IDs as validated engine arguments; applying an engine strategy remains a separate gated task.


### Section 16 implementation refinement — 2026-12-13 (profile controls)

- Added explicit Auto/manual selection controls in Network Lab. Auto mode clears a manual pin; pinning is allowed only for a saved, enabled profile; “Снять закрепление · включить Авто” restores automatic selection.
- Added per-profile IP-family mode editing. Existing strategy ID and opaque network identity are preserved when the IP mode changes.
- Runtime APIs reject pinning missing/disabled profiles and clear a pin if its profile is disabled.
- Added portable source-contract assertions for all new runtime methods and visible controls.
- This remains selection-only: controls do not reconnect a VPN or change routes. Per-profile DNS/transport/probe/fail-safe, validated strategy selection, and DPI-only apply remain outstanding.
