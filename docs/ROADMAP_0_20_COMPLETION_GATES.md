# KSZ Roadmap 0–20: Full Completion Gates

This document is the acceptance contract for the dedicated `integration/roadmap-0-20-full` workstream. It does not mark features complete. Existing code is a starting point and must be audited against these gates.

## Global completion rule

An item is complete only when its required behavior is implemented in the production path, regression tests pass, the Android build succeeds, and the evidence appropriate to its risk is recorded. Network routing, leak protection, lifecycle recovery, and security cannot be accepted from source guards or compilation alone. Unknown evidence must be reported as UNKNOWN/DEGRADED.

## Work packages and acceptance gates

| # | Work package | Required completion evidence |
|---|---|---|
| 1 | AWG TUN and packet path | Single TUN owner; bounded/cancellable packet processing; IPv4/IPv6 parsing; safe shutdown/backpressure; integration tests against the actual AWG read/write path. |
| 2 | DNS Provider Manager | Verified provider registry, endpoint/bootstrap configuration, TLS validation, DoH request/response validation, explicit provider capabilities and user selection. |
| 3 | DNS Health and Failover | Active AWG-bound probes, measured latency/success, cache/TTL behavior, bounded failover and recovery hysteresis, manual pinning, event evidence. |
| 4 | DNS/IP Leak Protection | Enforced fail-closed/fail-open policy at packet boundary; startup/reconnect/tunnel-loss/handover handling; IPv4 and IPv6 independently verified. |
| 5 | IPv4/IPv6 Diagnostics | Separate DNS/TCP/TLS/WSS stages and address-family results; distinguish physical underlay from AWG route; truthful first-failure evidence. |
| 6 | MTProto | Valid protocol-level probes and bidirectional traffic; WSS/TCP stage validation; bounded retry/circuit recovery; network-generation-aware session invalidation. |
| 7 | Lifecycle/Recovery | Idempotent serialized start/stop/replace; cancellation and cleanup; process-death, permission-revocation, sleep/wake and handover fault tests; no restart storms. |
| 8 | Settings/Data/Logs | Backward-compatible persistence; tested backup/restore and migrations; Android Keystore for secrets; bounded crash-safe redacted event log and export. |
| 9 | Live Service Routing | Real per-service classification and route selection in the supported live data path; worker health verified by service-level probes; no misleading route state. |
| 10 | Split Routing | Explicit per-app/per-domain/per-service policy, deterministic precedence/conflict rules, enforcement in AWG routing, visible bypass policy, leak regression tests. |
| 11 | DNS through AWG TUN | UDP and TCP DNS interception; resolver transport bound to selected AWG network; response reinjection; TCP fallback/stream handling; loop prevention; bounded queue and cancellation. |
| 12 | Proven DNS Leak Protection | Packet captures on physical Wi-Fi and cellular interfaces showing no plaintext DNS escape in normal, startup, reconnect, failure and handover cases; fail-closed behavior verified. |
| 13 | Visual Style/UX | Original KSZ visual system and Cyber Cat identity; complete responsive screens and states; accessible controls; every status bound to real application state. |
| 14 | Security Center | Threat-model-backed checks for binary integrity, TLS, permissions, local listeners, config import, secrets/logging, supply chain and actionable remediation. |
| 15 | Smart Network Intelligence | Decisions based on measured DNS/TCP/TLS/WSS/MTProto/network evidence; explainable reasons, bounded retries, manual override and local privacy-safe learning. |
| 16 | Network Profiles | Home Wi-Fi/Mobile/Public Wi-Fi/Custom profiles; profile-specific policies; safe automatic/manual switching and handover tests. |
| 17 | Self-Diagnostics/Repair | Checks for actual TUN/AWG/DNS/MTProto/workers; isolated safe repairs, confirmation for disruptive actions, rollback and repair report. |
| 18 | Update/Recovery Center | Version/compatibility inventory; verified update integrity; backup/restore; interrupted-update recovery and last-known-good rollback. |
| 19 | Performance Lab | Repeatable CPU/memory/battery/startup/latency/throughput measurements; overhead/resource leak detection; local-only measurements and documented conditions. |
| 20 | Compatibility/Device Intelligence | Android 7+ and ABI matrix; vendor lifecycle restrictions; permission/battery diagnostics; ABI APK validation and device-specific acceptance tests. |

## Dependency order

1. Stabilize and audit the current integration branch and build.
2. Finish the AWG TUN ownership boundary and packet processing (1).
3. Complete DNS provider transport, resolver health, and failover (2–3).
4. Enforce DNS/IP fail-safe behavior and collect packet-level evidence (4, 11, 12).
5. Complete layered diagnostics and MTProto end-to-end recovery (5–6).
6. Complete lifecycle and secure persistence/backup (7–8).
7. Implement service routing and AWG split routing only on the verified packet path (9–10).
8. Deliver UX and Security Center against real state and threat model (13–14).
9. Add measured intelligence, profiles, diagnostics/repair, update recovery, performance, and compatibility (15–20).
10. Run full regression, ABI packaging, real-device and network acceptance; publish the evidence matrix.

## Non-negotiable architecture constraints

- Keep one Android VPN/TUN ownership path through AmneziaWG. Do not create a second competing VPN service.
- Do not silently route protected traffic outside AWG.
- Do not treat a socket-open event, DNS answer, worker process start, source-level guard, or green APK build as proof of end-to-end functionality.
- Do not log keys, tokens, private configuration, DNS payloads, or unnecessary personal/network identifiers.
- Preserve existing working functionality and settings compatibility; use explicit migrations and rollback when required.
- Keep each roadmap item partial until all of its acceptance gates pass. Record commit, CI run, test names/results, device, network, and capture evidence.

## Initial known gaps carried forward

The starting integration branch contains partial foundations for lifecycle/recovery, diagnostics/retry policy, MTProto relay recovery, native ByeDPI/hev service routing, DNS policy/provider primitives, a read-only AWG DNS observer, and an isolated UDP DNS packet-adapter core. The adapter is not yet a live TUN forwarder: concrete AWG-bound resolver bridging, scheduling from the TUN loop, reinjection, TCP DNS, and packet-capture leak proof remain required. AWG split routing is not complete. Items 13–20 are primarily planned and must be implemented rather than represented by placeholder screens or status labels.
