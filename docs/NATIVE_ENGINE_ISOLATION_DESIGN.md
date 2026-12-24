# Native ByeDPI engine isolation — implementation plan

> **Implementation note:** the opaque-handle/thread-local context design below records an earlier option for multiple workers in one process. The selected v1.8.3 KSZ runtime instead keeps one native worker per dedicated Android service process and makes that process-local worker restartable. Do not remove the per-service process declarations or treat the handle-based design as implemented.

## Decision

Use one native engine context per ByeDPI proxy instance, not three Kotlin wrappers around the current JNI library. The current upstream C implementation has process-global mutable state (`params`, its desync arrays and mempool, `NOT_EXIT`, and mutable fake-TLS packet bytes). Multiple listeners in one process would overwrite configuration or stop one another.

The selected direction is an explicit opaque native context handle with a thread-local active-context pointer for the existing event-loop call graph. This avoids passing a context argument through every internal C helper in the first refactor, while ensuring each event-loop thread resolves the legacy `params` access to its own context. The pointer must be installed at every JNI entry point; no engine code may run without it.

## Context ownership

Each context owns:
- a complete `struct params` value, including its desync profile array and mempool;
- the listener file descriptor and a per-instance running/stop flag;
- a private copy of mutable fake-TLS packet data;
- all allocations created while parsing/building that instance's profile.

Immutable packet templates and constant data may remain shared. Any data modified by `change_tls_sni` must be private to the context.

## JNI lifecycle

1. `create(profile)` allocates and initializes a context, sets it active on the calling thread, builds the listener, and returns an opaque `jlong` handle.
2. `start(handle)` installs that context on the worker thread and runs its event loop.
3. `stop(handle)` sets only that context's stop flag and shuts down only its listener to wake its event loop. It must not free profile memory while the loop is still running.
4. Kotlin joins the worker job.
5. `destroy(handle)` clears that context's allocations and frees it only after the worker has exited.

The current upstream stop path resets shared parameters immediately after shutdown. The refactor must not retain that race: stopping and destroying are separate operations.

## Required native changes

- Replace the single mutable `params` global with an active-context accessor backed by a thread-local pointer.
- Keep an immutable default-configuration template; initialize each new context from it.
- Replace process-global `NOT_EXIT` with a context-owned running flag.
- Make mutable fake-TLS bytes context-owned.
- Ensure all JNI methods install the correct context before calling any existing ByeDPI helper.
- Remove any process-global cleanup/reset that could free another engine's memory.
- Keep logging and immutable packet templates shared only if they remain read-only.

## Acceptance checks

- Start two contexts with intentionally different ports and desync parameters; verify each listener uses its own settings.
- Stop context A while context B is processing traffic; B must continue.
- Destroy A only after its event loop exits; B must remain usable.
- Run repeated create/start/stop/destroy cycles under Android NDK sanitizing/debug builds where available.
- Run concurrent create/start/stop tests on supported ABIs.
- Only after these checks may the app claim independent YouTube / Discord / Telegram engines.

## Scope boundary

This isolates native instances; it does not by itself route packets to the right service. The Kotlin classifier, DNS/SNI pipeline, and a TUN/SOCKS routing adapter still need to be connected. Discord UDP/QUIC and Telegram MTProto require separate protocol handling and validation.


## Confirmed upstream global-state inventory (ByeDPIAndroid v1.2.0)

The source audit at upstream ByeDPI commit `078842b084853bc30f33eaaec7acc510cf67e560` confirms:

| File | Shared state used |
|---|---|
| `main.c` | `params`, mutable fake TLS packet template, immutable fake HTTP/UDP templates, `ip_option` |
| `proxy.c` | `params`, global `NOT_EXIT` |
| `desync.c` | `params`, fake TLS/HTTP/UDP templates |
| `extend.c` | `params` including per-IP desync cache/mempool |
| Android `utils.c` | global default-parameter template and reset helper |
| Android `native-lib.c` | JNI creates listener from globals; stop currently calls global reset |

The current JNI API returns a listener file descriptor, not an engine handle. `jniStopProxy(fd)` shuts down that descriptor and immediately calls `reset_params()`. That cleanup is unsafe for concurrent instances because the parameter arrays and mempool belong to the process-global state.

### Concrete refactor boundary

A per-instance context must own at least `struct params`, the mutable fake-TLS packet copy, listener descriptor, and stop flag. The Android JNI layer must maintain a synchronized handle-to-context registry. Every JNI call must activate the correct context on its calling thread; in particular, the event-loop worker thread must activate the same context independently of the thread that created it.

A thread-local active-context accessor can minimize invasive changes to the legacy call graph, but only if every event-loop and callback path stays on the owning worker thread and no asynchronous helper accesses the context without activation. The context registry must protect handle lookup and lifetime. Stop must only signal/shutdown; freeing allocations is a separate destroy operation after the worker has exited.

The fake HTTP/UDP templates and IP option sentinel are currently read-only in the inspected source; fake TLS is modified by the JNI fake-SNI path and therefore must be copied per context. This inventory must be revisited if later patches introduce writes to currently read-only templates.

## Implementation checkpoint — domain classification foundation

The portable core now includes `ServiceHostClassifier` with conservative, label-boundary matching for known YouTube, Discord, and Telegram domains. It normalizes case, trailing dots, and IDN hostnames; IP literals and unknown domains intentionally return no service. Unit tests cover suffix-boundary spoofing and unknown destinations.

This classifier is a routing prerequisite only. It is not yet connected to DNS observation, an IP-to-domain cache, the TUN/SOCKS data plane, or independent live engine processes. Unknown destinations must continue through the existing safe fallback path until those pieces are implemented and tested together.

## DNS-to-destination mapping rules

The new `ServiceDestinationRegistry` stores bounded, TTL-expiring DNS observations. It associates an IP address with a service only while all non-expired host mappings for that address agree. If a CDN IP is observed for more than one service, classification returns unknown rather than choosing whichever DNS response arrived last. This avoids silently routing shared infrastructure through an arbitrary strategy. The registry is a core primitive and is not yet wired into packet capture or SOCKS CONNECT dispatch.

## Confirmed upstream JNI/lifecycle inventory (romanvht/ByeByeDPI v1.8.3)

Reviewed immutable source commit `0815998d9ed00b9a4e44fde3642a7110b166d8fe` and native submodule `ba532298de7b28cfe854aea83d061369d13ca290`:

| Surface | Confirmed behavior | KSZ consequence |
|---|---|---|
| Kotlin `core/ByeDpiProxy.kt` | Loads `byedpi`; exposes synchronous `startProxy(Array<String>)` and `stopProxy()`. | The KSZ suspend adapter must dispatch the blocking start call to an IO worker and keep stop callable concurrently. |
| JNI `byedpi-jni.c` | Exports symbols for `io.github.romanvht.byedpi.core.ByeDpiProxy`; guards process-global `proxy_started` and `proxy_running` with one mutex. | JNI class/package and C wrapper must be copied/compiled as a pair. A Kotlin-only package switch will fail at runtime. |
| JNI start | Sets `proxy_started = 1` once, sets global `server_fd = -1`, marks running, then calls the native `main(argc, argv)` synchronously. | This is a one-shot process API, not a restartable per-instance handle API. The flag is not reset when native main returns. |
| JNI stop | Calls `shutdown(server_fd, SHUT_RDWR)` only when the global running flag is true and descriptor is valid. | Stop is a wake-up request, not a join or destroy operation; Kotlin must await start-thread exit before considering the worker stopped. |
| Upstream `NativeSession` | Runs the native proxy on a dedicated thread, probes the SOCKS listener, requests stop, joins threads, closes tunnel descriptors, then terminates its service process with `Process.killProcess`. | Upstream relies on process termination to reset one-shot JNI/native globals. Reusing the same process for KSZ recovery is unsafe without a native reset/context refactor. |
| Upstream manifest | Places `ByeDpiProxyService` in the shared `:native` process; `ByeDpiVpnService` also uses that process. | Do not import its VPN service or assume its process layout is compatible with KSZ's per-service workers and single-TUN-owner rule. |
| CMake | Builds `libbyedpi.so` from the pinned native submodule plus `byedpi-jni.c` and `hev-jni.c`. | The matching native core, JNI wrapper, headers, and CMake target are one build unit; copying only the C wrapper is insufficient. |

### Required KSZ adaptation before switching the factory

1. Port the pinned v1.8.3 native source and CMake target as a single unit, preserving the KSZ native routing extensions through explicit forward-ports rather than old-struct patch reuse.
2. Implement a KSZ JNI contract with opaque context handles (`create/start/stop/destroy`) and per-context listener/stop state. The upstream process-global one-shot JNI API is not sufficient for simultaneous service engines or in-process recovery.
3. Keep the native event loop on a dedicated worker thread; stop must only signal/shutdown. Join the worker before freeing profile/mempool/context memory.
4. Make the Kotlin adapter own exactly one native handle, serialize start/stop transitions, reject duplicate starts, and make cleanup idempotent. Cancellation must still execute stop and join in a non-cancellable cleanup section.
5. Keep the factory on the legacy adapter until native context isolation, repeated lifecycle tests, generated Android compilation, and AWG/MTProto regression checks pass.

**Audit status:** source/API behavior is confirmed; no v1.8.3 native context implementation or generated Android compilation is claimed by this section. The current legacy adapter remains active.


## v1.8.3 integration checkpoint — 2026-12-17

The selected KSZ runtime model is now explicit: **one native ByeByeDPI worker per dedicated Android service process**, not multiple native contexts inside one process. The generated manifest already assigns YouTube, Discord, Telegram, and each other isolated service engine its own `android:process`; the strategy tester has a separate process as well. This is the isolation boundary that permits v1.8.3's process-global C state to remain private to one worker. Do not remove these process declarations unless a true handle-based native context implementation replaces them.

The v1.8.3 native source is staged as a separate `libkszbyedpi.so` target beside the existing legacy library. The generated Android app receives the pinned native submodule sources, a KSZ-owned JNI wrapper, and a Kotlin bridge. The JNI lifecycle contract:
- permits only one active worker in a process;
- publishes the listener descriptor under a mutex;
- remembers a stop request that arrives before the listener is created and shuts the listener as soon as it is published;
- signals stop with `shutdown()`, without freeing native state from the stopping thread;
- waits for the synchronous native `main()` call to return before resetting process-global state;
- resets the native parameter defaults, listener descriptor, and running flag so a later start in the same service process is possible;
- frees the argument vector on every return path.

The native core patch adds a locked listener-descriptor setter, resets the listener to `-1` after the event loop, and restores the default `params` and packet-template descriptors after `clear_params()`. The adapter's start call runs on `Dispatchers.IO`; the service host's existing stop path signals native stop and joins the start job before discarding the adapter.

**Current rollout boundary:** the factory still selects the legacy adapter. The v1.8.3 library is being compiled and tested in parallel first. No claim is made yet that the new native target compiles, that device start/stop works, or that AWG/MTProto regression checks pass. The factory may switch only after Android native compilation, Kotlin integration tests, repeated start/stop cycles, and device acceptance.

**Concurrency constraint:** this design supports one worker per Android process. It is not a general multi-handle JNI API and does not allow two v1.8.3 workers to share one process. Process isolation is required for every service worker and the candidate tester.
