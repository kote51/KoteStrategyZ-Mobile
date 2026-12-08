# Native ByeDPI engine isolation — implementation plan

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
