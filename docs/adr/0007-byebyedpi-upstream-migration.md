# ADR-0007: Adopt romanvht/ByeByeDPI as the DPI engine upstream

- **Status:** Accepted
- **Date:** 2026-12-17
- **Owners:** KSZ maintainers
- **Related roadmap items:** 26 (routing/TUN ownership), 30 (service-aware DPI Strategy Lab), 31 (generated engine audit)
- **Supersedes:** The ByeDPI engine-source selection described in `docs/ENGINE_DECISION.md`; does not supersede ADR-0001's single-TUN-owner rule.
- **Superseded by:** None

## Context

KSZ currently generates its Android engine from `dovecoteescapee/ByeDPIAndroid` v1.2.0 and pins an older `hufrea/byedpi` native submodule revision. The KSZ service-engine manager invokes the native ByeDPI proxy through a custom per-service worker layer. The user has selected `romanvht/ByeByeDPI` as the upstream implementation to adopt instead of continuing to independently maintain the current ByeDPI Android integration.

The selected upstream contains a newer Android wrapper, native ByeDPI integration, strategy catalog/tester, strategy history, domain lists, and lifecycle/diagnostic code. It is GPL-3.0. Its latest reviewed release is v1.8.3 at commit `0815998d9ed00b9a4e44fde3642a7110b166d8fe`; its ByeDPI native submodule at the reviewed repository head points to `hufrea/byedpi` commit `ba532298de7b28cfe854aea83d061369d13ca290`.

## Decision

1. Adopt `https://github.com/romanvht/ByeByeDPI` as the authoritative Android DPI implementation upstream, pinned to a reviewed immutable commit/release rather than tracking a moving branch.
2. Port its current ByeDPI native core, strategy catalog and strategy-testing/history behavior into KSZ. Preserve upstream attribution, license notices, source provenance, and required corresponding-source distribution.
3. Preserve KSZ's own product identity, MTProto/AWG services, diagnostics, and route policy. The upstream app UI and its independent VPN ownership must not replace KSZ's application shell or VPN controller wholesale.
4. Preserve ADR-0001: only one Android VPN/TUN owner may be active. AWG remains the active combined-mode TUN owner. Do not start the upstream `ByeDpiVpnService` alongside AWG or attach its independent hev SOCKS tunnel to the AWG TUN descriptor without a separately reviewed, tested design.
5. Keep the existing KSZ service worker and per-service routing integration only where compatible with the upstream engine APIs. Port or replace adapters based on compile-time/API evidence; do not retain the old native core merely because old patch scripts depend on its struct layout.
6. Treat upstream strategy-test success as a candidate result, not proof that a service works through KSZ. Retain independent end-to-end verification for each service, network, and protocol; only verified profiles may be applied.
7. Do not enable strategies that require raw packet control on ordinary socket paths. Keep TCP, TLS, HTTP, QUIC/UDP capabilities explicit and evidence-based.
8. Keep AWG/MTProto route selection independent from DPI strategy selection. DPI failures must not silently change DIRECT/AWG routing, and unknown traffic must retain the existing safe route.
9. Keep R8/resource shrinking disabled until JNI/reflection/process/service keep rules and runtime acceptance are demonstrated.

## Migration sequence

- Pin and record the selected ByeByeDPI release commit and native submodule commit.
- Audit upstream Kotlin/JNI/native APIs against KSZ's generated engine, worker processes, service probes, command arguments, and custom native extensions.
- Port native command-line extensions (including KSZ IP-family and diagnostics behavior) onto the new upstream native structures with compile-time checks; never apply old struct-field patches blindly.
- Import upstream strategy assets and strategy tester/history with provenance and bounded parsing; retain only KSZ-specific service orchestration and routing.
- Adapt generated manifest/process declarations and JNI package names while preserving isolated native globals per worker.
- Add source/license bundle generation and verify GPL-3.0 corresponding-source contents for every distributed APK.
- Run native tests, Kotlin tests, generated Android compilation, APK packaging, static routing checks, then device tests on Android 9+ and Xiaomi Android 16.
- Verify AWG and MTProto still work, and that DPI workers cannot create a competing VPN/TUN.

## Initial API compatibility audit (2026-12-17)

The v1.8.3 source was inspected at the immutable commit above. The first adapter boundary is now documented:

- The upstream proxy wrapper is `io.github.romanvht.byedpi.core.ByeDpiProxy`; its public start API is `startProxy(Array<String>)` and stop API is `stopProxy()`. It does not expose the old `ByeDpiProxyCmdPreferences` argument wrapper.
- KSZ's `KSZServiceEngineHost` currently imports the old `io.github.dovecoteescapee.byedpi.core` package and calls `startProxy(ByeDpiProxyCmdPreferences(args))`. The migration therefore needs a narrow compatibility adapter or an explicit host refactor; a package rename alone is insufficient.
- Upstream JNI symbols are statically named for the romanvht package/class. The matching JNI C wrapper and Kotlin declaration must be migrated together. Keeping the old JNI wrapper with the new Kotlin class would risk runtime `UnsatisfiedLinkError` even if Kotlin compilation succeeds.
- The upstream VPN service is `io.github.romanvht.byedpi.services.ByeDpiVpnService` and owns its own `VpnService`/TUN. It must not be started in KSZ's combined AWG mode. The upstream proxy-only worker is the relevant integration surface; its process and lifecycle contract must be adapted without importing the upstream VPN owner.
- The upstream CMake target builds `libbyedpi.so` from the pinned ByeDPI submodule and the upstream JNI wrappers. The v1.8.3 tree pins `hufrea/byedpi` at `ba532298de7b28cfe854aea83d061369d13ca290` and includes `hev-socks5-tunnel` as a separate submodule. The native core and JNI wrapper are a coupled unit.
- Existing KSZ `prepare-native-routing.py` is coupled to the old package path and old VPN-service source. It currently patches the legacy `ByeDpiVpnService.kt`; it cannot be run unchanged against v1.8.3. The patch must be redesigned around the proxy-only engine and the existing KSZ/AWG TUN path, not redirected mechanically to the new service file.

**Audit conclusion:** changing `ENGINE_REPO`/package names in isolation is unsafe and is not an implementation. The first source migration must replace the proxy wrapper + JNI wrapper + native core as one tested unit, then port the KSZ worker adapter. The initial audit preceded the completed port. The v1.8.3 proxy-only native core and KSZ-owned JNI wrapper are now staged as a separate CMake target, the active factory selects the v1.8.3 adapter, and Android CI has compiled the native target and Kotlin sources. Runtime-cycle and physical-device acceptance remain separate gates.

## Alternatives considered

1. **Keep the current dovecoteescapee wrapper/native pin.** This minimizes immediate migration risk and preserves the known build path, but leaves KSZ maintaining an older engine and misses the selected upstream's strategy catalog and testing/history capabilities. Retain only as the temporary build fallback.
2. **Replace only the repository URL or Kotlin package names.** Rejected because JNI symbols, native struct layouts, VPN-service ownership, and worker lifecycle are coupled; a superficial switch can compile partially but fail at runtime or create a competing TUN owner.
3. **Adopt romanvht/ByeByeDPI as a pinned source and port the proxy-only engine as a tested unit.** Selected because it preserves KSZ's own shell, AWG TUN ownership, MTProto, and per-service routing while using the selected maintained upstream. The migration remains staged until compatibility and runtime evidence exists.

## Consequences

- KSZ stops treating the old dovecoteescapee v1.2.0 wrapper/native pin as its long-term DPI implementation.
- The migration is not complete merely by changing a repository URL: JNI signatures, native struct layouts, Kotlin package names, worker lifecycle, manifest declarations, and strategy semantics must all be checked.
- Until the new source is ported and CI/device acceptance passes, the current known build path remains the fallback; no successful replacement APK is claimed.
- Distribution must satisfy GPL-3.0 obligations for the combined covered work, including access to the corresponding source and preservation of notices. This decision is not legal advice; release packaging must be reviewed before distribution.


## Verification and evidence

- The upstream v1.8.3 source, immutable repository commit, native submodule pin, Kotlin proxy wrapper, JNI symbol coupling, VPN service ownership, CMake targets, and legacy KSZ patch-script assumptions were inspected and recorded above.
- This began as a source/API audit. The pinned v1.8.3 native source and KSZ-owned JNI wrapper are now staged as a separate generated Android CMake target; however, successful NDK compilation, runtime lifecycle acceptance, APK replacement, and device acceptance have not yet been demonstrated.
- The v1.8.3 engine is active by default with a legacy rollback adapter. The proxy-only Kotlin/JNI/native unit compiles and its host-native start/stop/restart harness passes CI; Android process/device lifecycle and AWG/MTProto regression tests remain required.

## Change history

- 2026-12-17 — Initial migration decision and API compatibility audit.
- 2026-12-17 — Added immutable upstream source staging/verifier, worker API seam for live and test services, upstream strategy asset staging, and a bounded v1.8.3 strategy parser (not yet active in runtime).
- 2026-12-17 — Android CI run `50011142143` passed source/JNI pin and asset staging checks; generated Android compile/device acceptance remain open.
- 2026-12-17 — Added the first native v1.8.3 IP-family forward-port and a static contract test; CI validation pending.


## Migration progress (2026-12-17)

The first migration seam has been implemented on the KSZ working branch:

- `scripts/prepare-engine.sh` now stages the immutable v1.8.3 checkout separately from the legacy generated engine, initializes its submodules, and invokes `scripts/verify-byebyedpi-upstream.py` to enforce both source pins and the Kotlin/JNI/CMake API contract.
- `KSZServiceEngineHost` and `KSZStrategyTestService` now depend on the upstream-neutral `KSZByeDpiProxy` interface. Both live and candidate workers now use the v1.8.3 adapter through the neutral interface; the legacy wrapper is retained only for explicit rollback.
- `StrategyCatalog.parseUpstreamV17Catalog` and unit tests now parse the upstream v1.8.3 command catalog with bounded line/token counts while preserving argument order and `{sni}` placeholders. It remains separate from the conservative default profile set; the live worker uses the v1.8.3 parser, but candidate adoption still requires per-host Strategy Lab validation and rollback.
- A first native forward-port now changes the v1.8.3 `params` API from the old boolean IPv6 switch to an explicit `ip_family` mode, adds `--ipv6-only`, and applies the family restriction to DNS resolution and SOCKS IPv4/IPv6 literals. This is isolated in `scripts/patch-byebyedpi-native.py`; it does not yet port KSZ's DNS/TCP dispatcher or activate the staged native core.
- The generated strategy asset is sourced from upstream `proxytest_strategies.list`. It was compared with the current KSZ parser fixture and is byte-for-byte identical after newline normalization (60 lines). Upstream `proxytest_*.sites` lists are staged into the generated assets.
- Static tests and Android workflow steps were added for the adapter boundary, upstream source pin, and imported assets. Android workflow run `50011142143` passed ADR documentation checks, portable core tests, the upstream-neutral worker adapter check, source/JNI pin verification, and upstream asset staging; the full generated Android compile remains in progress.

**Not migrated yet:** KSZ native routing/DNS/TCP extension forward-ports, strategy tester/history runtime, GPL corresponding-source packaging, factory switch, and Android device acceptance. The generated APK still selects the legacy engine until the new native target compiles and lifecycle tests pass. No APK replacement or device acceptance is claimed.


## Migration progress update — 2026-12-17 (JNI/native lifecycle staging)

The v1.8.3 proxy-only native core is now copied from the pinned submodule into the generated Android app as a separate `kszbyedpi` CMake target, leaving the known legacy `byedpi` target untouched during validation. A KSZ-owned JNI wrapper and Kotlin bridge are staged together; the upstream VPN/TUN service and its independent tunnel owner are not imported.

The JNI lifecycle is deliberately process-isolated rather than multi-handle: each KSZ service engine and the candidate tester have a dedicated Android process, as declared by the generated manifest. Within one such process, the JNI wrapper allows one active worker, protects listener publication with a mutex, remembers stop requests made before listener creation, and interrupts the worker thread with `SIGTERM` during stop only after the listener descriptor is published. If stop arrives earlier, JNI records the stop latch and the native listener-publication hook delivers the signal once the upstream handler is installed; this avoids accidentally delivering default `SIGTERM` during startup. The generated upstream event loop checks a KSZ stop latch after the signal interrupts Android `epoll_wait()`; the upstream signal handler shuts down the listener and native `main()` can then unwind through its normal cleanup path. JNI resets native parameters/listener/running state only after `main()` returns. The Kotlin adapter dispatches blocking start/stop calls to `Dispatchers.IO`; the service host signals stop and joins the start job.

The native patch also releases the argument-allocation list during `clear_params()` and unpublishes the listener descriptor before native descriptor cleanup to avoid a stop/descriptor-reuse race. The factory now selects v1.8.3. The native CMake target, Kotlin sources, and host-native restart harness have passed CI; Android process/device lifecycle acceptance remains pending.

**Evidence boundary:** static source and adapter contracts are present. The Android workflow now explicitly runs the native target build via `:app:externalNativeBuildDebug`; that build is pending. No runtime start/stop cycle, new-engine APK, AWG/MTProto regression, or device acceptance is claimed yet.


## Migration progress update — v1.8.3 adapter activation (2026-12-17)

The KSZByeDpiProxyFactory now selects ByeByeDpiV183Adapter for both live service workers and the isolated strategy tester. The legacy ByeDpiProxy adapter remains reachable only through the explicit createLegacy() rollback method. The native argument contract is checked: the service manager strips the persisted catalog's program-name token, then each worker constructs exactly one ciadpi argv[0] followed by loopback bind/port and strategy options.

Android CI run 50027148663 passed the v1.8.3 native JNI integration contract, the pinned native lifecycle/IP-family patch tests, NDK compilation of libkszbyedpi.so, and :app:compileDebugSources. The native library is built with 16 KiB ELF page alignment. The Android workflow did not assemble an APK.

Still open: exercise repeated native start/stop/restart on an Android process/device; verify cancellation and worker restart/rollback; run YouTube/Discord/Telegram acceptance across Wi-Fi/mobile; verify AWG and MTProto regressions; complete native routing extension/strategy tester migration and GPL release bundle validation before removing the legacy rollback adapter.


## Migration progress update — native lifecycle harness (2026-12-17)

Android workflow run `50029752552` passed the JNI integration contract, the native start-stop-restart lifecycle test, NDK compilation of `libkszbyedpi.so`, and generated Android source compilation. The lifecycle harness starts the actual pinned v1.8.3 native event loop twice on separate ephemeral loopback ports, waits for each listener, requests stop, joins the worker, and verifies that listener state is reset before the next start. APK packaging was skipped by policy.

This is host-native lifecycle evidence, not proof of Android runtime behavior. The remaining migration gates are Android process-level JNI start/stop on an emulator or device, Wi-Fi/mobile service acceptance, AWG/MTProto regression, remaining KSZ routing/DNS/TCP extension forward-ports, Strategy Lab integration, and GPL corresponding-source release validation. The explicit legacy rollback adapter remains until those gates pass.


## Migration progress update — Android JNI instrumentation gate (2026-12-17)

The generated v1.8.3 Android app receives an `androidTest` lifecycle test that calls the real `KSZByeByeDpiNative` JNI methods on an Android runtime. The first emulator attempt (run `50067048468`) successfully installed and ran the test, but timed out waiting for native `main()` to return after stop. Source inspection identified that upstream blocks in `epoll_wait()` and `shutdown(listen_fd)` alone does not reliably interrupt that wait. The generated integration now adds a KSZ stop-latch check to the upstream event-loop condition and sends `SIGTERM` specifically to the native worker thread; the upstream signal handler shuts down the listener, `epoll_wait()` is interrupted, and the loop can exit normally. The corrected Android workflow run `50075962582` is pending. The emulator lifecycle gate is therefore still unverified, and the legacy rollback adapter remains until it passes along with physical-device/service regressions.
