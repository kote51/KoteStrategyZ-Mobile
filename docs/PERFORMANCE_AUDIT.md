# KSZ performance, battery, APK-size, and code-quality audit

**Status:** Static audit and first scheduling optimizations — PARTIAL. No generated APK, release dependency report, or physical-device benchmark has been collected.
**Reviewed branch:** `work/ksz-45-mtproto-route-modes`
**Reviewed baseline:** `e009c9ee88e2009c8d33b671d23878ffb00d719c`
**Scope:** Repository source, Android adapter, engine-generation/build scripts, and Android CI workflow.

## Executive summary

The most concrete battery candidate is the MTProto relay service's steady-state watchdog loop. While the relay is running it wakes every 2 seconds, reevaluates route-mode state, reevaluates AUTO routing every 5 seconds, and runs a two-datacenter upstream health probe every 30 seconds. Each health probe may wait for AWG readiness and then performs DC2 and DC4 upstream probes sequentially. This is useful recovery/health behavior, but the cadence should be justified by measurements and likely made event-driven/adaptive.

There is also a bounded one-second AWG peer-handshake poll for up to 30 seconds after an underlay refresh. It is not a permanent loop, but can be replaced or relaxed if the backend exposes a reliable handshake-change event.

APK size cannot yet be quantified from repository source alone. The Android app project is generated from a pinned upstream checkout by `scripts/prepare-engine.sh`; the repository itself does not contain the generated app module, Android manifest, resource tree, or binary dependencies. The build currently targets four ABIs and deliberately disables R8 and resource shrinking. Per the project decision, minification/shrinking are not production optimization targets; package size should be addressed through ABI packaging and dependency/native-library measurement instead.

No source files were deleted or behavior changed as part of this initial audit.

## Findings

### P1 — MTProto relay steady-state polling and health probes

**Evidence:** `AmneziaMtProtoRelayService.kt`, steady-state loop around lines 285–450; `runHealthProbe()` around lines 978–1000.

- Main loop wakes every 2 seconds while relay service is active.
- Route-mode preference evaluation is gated at 2 seconds.
- AUTO route selection is reevaluated every 5 seconds.
- A full health probe runs every 30 seconds.
- Each full health probe calls DC2 and DC4 sequentially; each can consume up to half of the configured timeout (default total 25 seconds), and the probe first checks upstream readiness.
- The loop also checks listener state and active client count.

**Risk:** unnecessary wakeups and periodic network traffic while idle; potentially significant radio wakeups on mobile networks. The 30-second probe cadence is the higher-value battery target because it can generate network activity even when no Telegram client is using the relay.

**Recommended change:** move route-mode and underlay changes to existing preference/network events where possible; use a slower adaptive watchdog while idle; probe immediately on startup/route change/recovery, then use a substantially longer idle interval and/or probe only when clients are active or a prior failure requires verification. Keep a low-frequency safety check and fail-closed recovery. Add fake-clock tests for cadence, cancellation, cooldown, and route-generation supersession.

**Do not:** remove health checks, rely only on a connected socket, or weaken AWG readiness/source-route verification.

### P2 — AWG post-handover handshake polling (backoff implemented; device validation pending)

**Evidence:** `AmneziaWgController.kt`, `scheduleUnderlayPeerHandshakeCheck()` and `scheduleUnderlayPeerHandshakeAttempt()`; pure policy in `core/AwgHandshakePollPolicy.kt`.

- The first observation remains immediate after an underlay change.
- Retries now back off at 1s, 2s, 4s, then at most every 8s.
- Every delay is capped by the remaining portion of the original 30-second deadline; the deadline is not extended by retries.
- Existing generation fencing, cancellation on superseding handover/disconnect, and fresh-handshake comparison remain in place.
- Portable tests cover the backoff sequence and deadline cap; an Android CI static integration check was added.

**Remaining validation:** CI for the latest integration commit and rapid Wi-Fi/mobile handover testing on a physical device. No backend event API was assumed or invented.

### P2 — Startup SOCKS readiness polling

**Evidence:** `KSZServiceEngineHost.kt`, `waitForSocksReady()` around lines 330–355.

- The startup readiness loop attempts a loopback SOCKS handshake at intervals up to 150ms, with 100ms delay between attempts, bounded by the readiness deadline.
- It is startup-only and short-lived.

**Risk:** small, bounded CPU activity during service startup; not a steady-state battery drain.

**Recommended change:** retain the bounded readiness gate; consider a local socket accept/readiness signal if the native engine can expose one safely. Do not trade readiness verification for a fixed sleep.

### P3 — Per-call network-family probe executor

**Evidence:** `NetworkFamilyAutoProbe.kt`, lines 25–65.

- Each invocation creates a bounded thread pool, probes IPv4 and IPv6 endpoints concurrently, then shuts the pool down.
- Work is finite and appears to be an explicit probe operation, not a resident background loop.

**Risk:** repeated invocations could cause thread churn and network activity. Trigger frequency must be checked at call sites before changing it.

**Recommended change:** verify all call sites and ensure probes are user-triggered, handover-triggered, or cached with a network-generation/TTL key. Reuse a bounded executor only if profiling shows meaningful churn.

### P3 — Build size and native ABI footprint

**Evidence:** `scripts/prepare-engine.sh` generates the Android app and sets four ABI filters (`armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`). The workflow builds a universal APK and separate per-ABI APKs. Native AWG targets include `libwg-go.so`, `libwg.so`, and `libwg-quick.so`.

**Risk:** a universal APK carries native libraries for all four ABIs. This is expected for a universal package, but can make it materially larger than an arm64-only build. Whether every native target is required must be confirmed from JNI loads, packaging, and runtime paths.

**Recommended change:** produce a size report by ABI and by APK entry; compare universal vs arm64-only and other supported ABIs. Inspect each native library's consumers before excluding it. Keep universal APK if broad compatibility remains a product requirement; optionally publish smaller ABI-specific variants.

### P1 — R8 and resource shrinking are disabled by project decision

**Evidence:** `scripts/prepare-engine.sh` and `scripts/disable-release-minification.py` enforce `isMinifyEnabled = false` and `isShrinkResources = false`; CI verifies both Debug and Release source compilation without invoking R8.

**Decision:** keep all production Release builds unminified and do not run the R8 task in CI. The project prioritizes predictable JNI, reflection, Android service, and native-engine behavior over an unmeasured APK-size reduction. No R8 keep-rule rollout is planned.

**Remaining size work:** measure universal/per-ABI APK contents, dependency duplication, and native-library footprint. Prefer ABI-specific packaging and removal of proven-unused dependencies only after call-graph and runtime evidence.

### P2 — Large Android classes need responsibility-boundary review

**Evidence:** repository source sizes at the reviewed baseline include:
- `AmneziaWgActivity.kt`: about 112 KB
- `AmneziaMtProtoRelayService.kt`: about 76 KB
- `MtProtoProxyServer.kt`: about 63 KB
- `NetworkDiagnosticsActivity.kt`: about 53 KB
- `AmneziaWgController.kt`: about 38 KB

**Risk:** large files can hide duplicated logic, lifecycle coupling, difficult-to-test branches, and accidental repeated work. File size alone does not establish runtime cost or dead code.

**Recommended change:** map responsibilities and call graphs; extract cohesive pure/stateful units only where this reduces coupling and enables tests. Preserve lifecycle ownership and ordering. Do not split files mechanically or remove code solely because it is not referenced by a simple text search.

### P3 — Logging and persistence overhead

**Evidence:** `KszEventLog.kt` uses file locking and persistent writes; the relay loop updates client-count preferences when the count changes and health state after probes.

**Risk:** repeated disk writes and lock contention may matter if high-frequency paths emit many events. The bounded log design is useful and should remain.

**Recommended change:** measure write frequency and flush behavior under active traffic; coalesce noncritical state updates, avoid logging successful per-packet events, and retain errors, state transitions, and security-relevant route decisions. Never log secrets or raw local addresses.

## Required measurement baseline

Before claiming improvement, capture:

1. Universal APK and per-ABI APK byte sizes, plus APK Analyzer breakdown for DEX, resources, assets, and each `.so`.
2. Release dependency tree and duplicate-class/dependency report for generated app and AWG modules.
3. Android Studio Profiler / Perfetto trace on a physical device for:
   - app idle with relay stopped;
   - MTProto relay running but no clients;
   - MTProto relay with active clients;
   - AWG connected and idle;
   - active DPI/TUN traffic;
   - Wi-Fi/mobile handover and recovery.
4. Battery Historian or Android batterystats deltas over fixed-duration runs; record screen state, network, signal, and test duration.
5. CPU wakeups, thread count, allocations/GC, network bytes/requests, wake locks, and service lifecycle.
6. Functional regression evidence for AWG handshake/readiness, MTProto DC2/DC4, DNS/DoH, TUN, DPI, and handover.

## Safe optimization order

1. Measure baseline and add deterministic tests for current polling/recovery contracts.
2. Reduce idle MTProto polling/probe cadence with adaptive, event-driven scheduling.
3. Review transient AWG handshake polling and startup readiness loops.
4. Inspect repeated probes, executors, and diagnostics triggers.
5. Compare ABI/package variants and inspect native library usage.
6. Keep R8 and resource shrinking disabled; focus size work on ABI packaging and proven-unused dependencies.
7. Refactor large classes and remove dead code only with call-graph/test evidence.
8. Re-run the same measurements and functional acceptance matrix; report actual deltas, not estimates.

## Audit limitations

This is a static source review. It does not establish measured battery consumption, exact APK size, unused classes/resources in the generated upstream project, or device runtime behavior. The generated engine sources and final APK were not present in the repository tree at the reviewed commit. Those require a successful CI build artifact and device profiling.


## Implementation update — adaptive MTProto watchdog

The first runtime optimization is now implemented in `core/MtProtoRelayPowerPolicy.kt` and integrated into `AmneziaMtProtoRelayService`. The policy is deliberately adaptive:

| Work | No active clients | Active clients |
|---|---:|---:|
| Main watchdog sleep | 5 s | 2 s |
| Route-mode preference recheck | 5 s | 2 s |
| AUTO route reevaluation | 15 s | 5 s |
| DC2/DC4 health probe interval | 120 s | 30 s |

Explicit network callbacks, startup checks, route-switch probes, AWG readiness gates, and generation-fenced recovery remain in place. Four portable unit tests cover idle/active cadence and monotonicity. This is a reduction in scheduled work by design; no measured battery percentage, radio-wakeup, or CPU improvement is claimed until physical-device profiling is completed. APK size, ABI contents, minification, and class/dependency cleanup are not changed by this patch.

At the previous source point, portable Core tests, ADR policy, and Android source compilation passed (Android Engine run `50002859042`; APK build steps were intentionally skipped). For the new AWG polling-backoff changes, ADR policy passed in run `50004560697`; Android Engine run `50004560610` and the portable Core run remain queued/pending at this review. Earlier per-commit ADR failures were caused by missing ADR references in the initial implementation/test commit messages; follow-up commits now carry `ADR: ADR-0005`. No history rewrite was performed.


## Additional call-site, import, and responsibility review

A lexical unused-import scan was run against the four largest frequently reviewed Android Kotlin files: `AmneziaMtProtoRelayService.kt`, `AmneziaWgController.kt`, `MtProtoProxyServer.kt`, and `NetworkDiagnosticsActivity.kt`. It found no obvious unused imports. This is only a conservative text-level check; it does not prove that every declaration is reachable or that no generated/reflection/JNI consumer exists. No source declarations or native libraries were deleted.

The large classes remain candidates for responsibility-boundary extraction, not mechanical splitting. Before extraction, each proposed unit needs a caller map, lifecycle owner, concurrency contract, and focused regression test. `MtProtoProxyServer` thread/session limits must remain behaviorally unchanged until load tests exist.

The generated upstream engine is fetched and patched during CI by `scripts/prepare-engine.sh`; its generated app module and resources are not committed in this repository. `releaseRuntimeClasspath` dependency output and APK size reports are generated only in the explicit `workflow_dispatch` APK path, so neither is currently available as an artifact.


- `NetworkFamilyAutoProbe.probeServices()` has one current Android call site in `NetworkDiagnosticsActivity`'s explicit network-diagnostics operation. It is not a permanent background loop. Each run creates at most six workers for DNS/TCP/TLS checks and shuts the executor down afterward. This is a low-priority thread-churn candidate for repeated manual diagnostics, not a steady-state battery finding; no shared always-alive pool is recommended without measurements.
- `MtProtoProxyServer` defaults to at most 64 concurrent client sessions, enforced by a semaphore before a worker is submitted. The cached handler pool therefore cannot accept unlimited active sessions through this listener. Each session still creates two blocking relay threads and uses 16 KiB stream buffers, so worst-case thread/memory pressure deserves a measured concurrency test. Do not lower the cap or replace the transport with a different threading model without load and Telegram regression tests.
- A `while (true)` in `NetworkDiagnosticsActivity` belongs to bounded settings-backup file reading: it breaks on EOF and enforces a 1 MiB maximum. It is not a background polling loop.


## Repeatable device measurement procedure

The physical-device baseline and comparison procedure is documented in [PERFORMANCE_BENCHMARK_PROTOCOL.md](PERFORMANCE_BENCHMARK_PROTOCOL.md). It defines controlled idle/active/AWG/TUN/handover scenarios, three-run median comparisons, and ADB batterystats/Perfetto collection. No device measurements have been collected yet.
