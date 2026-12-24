# KSZ Prizrak bridge

The current implementation slice builds the pinned Prizrak-Core as an Android
arm64 shared library and exposes a narrow Go C ABI plus JNI lifecycle facade.

## Native socket underlay callback

The Go Core's `dialer.DefaultSocketHook` is wired to a JNI callback. For every
Core TCP dial or UDP packet socket creation, the callback runs inside Go's
`syscall.RawConn.Control` and asks the Android binder to:

1. duplicate the Core-owned descriptor;
2. call `VpnService.protect(fd)` on the duplicate;
3. bind that same socket to the explicitly published physical `Network`;
4. close only the duplicate, leaving original-FD ownership with Go.

The callback fails closed when no service/Network is registered, when Android
throws, when protect fails, or when Network binding fails. It never falls back
to the process-default network. The service must call
`PrizrakCoreNative.registerUnderlay(service, networkId, generation)` only
after selecting a validated physical Network, and must invalidate it with a
strictly newer generation before teardown or handover.

This is still not a usable VPN integration: there is no dedicated
`PrizrakVpnService`, no TUN-owner handoff, no process-death/FD-close handshake,
and no process-death/FD-close handshake. Connected TCP/UDP `DialContext` sockets now receive post-connect source-address verification; unconnected `ListenPacket` UDP sockets still need a post-send proof.
The Android service, generated manifest/library packaging, DNS and packet-flow
tests, and Xiaomi 15T acceptance remain required. Do not expose a Prizrak UI
entry or claim production readiness yet.

## Ownership and checks

- Android `VpnService` is intended to be the only TUN creator.
- Go owns the original outbound socket FD; JNI duplicates it for protect/bind
  and closes only the duplicate.
- The Core callback is fail-closed and must not retry on a default route.
- The lifecycle supervisor's fake-engine tests do not prove upstream Core's
  FD close-once behavior.

Run `python3 prizrak-bridge/test_android_underlay.py` from the repository root for the static Go/JNI/Kotlin callback contract; CI runs it alongside the portable lifecycle tests.\n\nThe Android arm64 ABI gate builds the C shim and Go c-shared library against
pinned Core commit `38cb06d3a5ee8205f00d638e7387525636ba0007`.
