# KSZ Prizrak bridge

The current prototype packages the pinned Prizrak-Core as an Android arm64
shared library and connects its Go lifecycle API to a dormant Android
`VpnService` in the dedicated `:prizrak` process. The generated manifest and
Android engine workflow include the service and library. The service is not
exposed in the app UI and is not approved for production use.

## TUN ownership and lifecycle

- Android `VpnService.Builder.establish()` creates the TUN.
- The service detaches the descriptor once and passes its positive FD to Core
  through the generated Core TUN configuration.
- The pinned `sing-tun v0.4.20` Android build selects `tun_linux.go`; its
  `NativeTun.Close()` closes the `os.File` wrapping that supplied FD.
- The service refuses to start while another Android VPN transport is present.
- Shutdown clears the underlay callback, calls Core shutdown, and terminates
  the dedicated process so process-global Core state is not reused.

These points are source/build evidence only. Runtime FD close-once behavior,
failed-start cleanup, revocation timing, and switching between VPN owners have
not yet been verified on an Android device.

## Native socket underlay callback

The Android Go Core installs `dialer.DefaultSocketHook`. For sockets opened
through the patched Core dialer, the callback runs inside Go's
`syscall.RawConn.Control` and asks the Android binder to:

1. duplicate the Core-owned descriptor;
2. call `VpnService.protect(fd)` on the duplicate;
3. bind that same socket to the explicitly published validated physical
   `Network`;
4. close only the duplicate, leaving original-FD ownership with Go.

The callback fails closed when no service/Network is registered, when Android
throws, when protect fails, or when Network binding fails. It never falls back
to the process-default network. Connected `DialContext` TCP/UDP sockets also
run post-connect `getsockname()` source-address verification and are closed if
the source address is not assigned to the selected Network/generation.

For Android hooked `ListenPacket` calls, the pinned Core's only caller
(`singDialer`) supplies a concrete single remote endpoint. The Android patch
uses a connected UDP socket for that case, verifies `getsockname()` after
connect and before the first payload, and adapts it to `net.PacketConn`.
Writes to any peer other than the protected endpoint are rejected. The
non-Android unconnected `ListenPacket` path is unchanged. Host unit tests cover
the adapter's peer restriction and packet read/write behavior, plus a live
loopback UDP exchange that asserts the socket hook runs before the post-connect
source verifier and both run before the first payload.

This closes the earlier unconnected-UDP source-verification gap for the
currently identified single-peer caller; it does not prove all UDP paths.
DNS/IPv4/IPv6 packet flow, Android runtime behavior, and physical-device
acceptance remain open.

## Remaining acceptance gates

- Android instrumentation tests for service start/stop, VPN revocation, and
  TUN descriptor ownership.
- DNS listener/address correctness and end-to-end IPv4/IPv6 packet flow.
- End-to-end TCP/UDP packet-flow tests and confirmation that every Android
  UDP caller uses the fixed-peer connected `ListenPacket` path.
- Physical-network loss/handover tests with protect/bind/source verification.
- Multi-ABI packaging beyond arm64.
- Installation and acceptance on the Xiaomi 15T (Android 16).

Do not expose a Prizrak UI entry or claim production readiness until these
gates pass. Existing DPI and AmneziaWG production paths remain unchanged.

## Checks

Run `python3 prizrak-bridge/test_android_underlay.py` and
`python3 prizrak-bridge/test_android_service.py` from the repository root.
The Android ABI gate builds the C shim and Go c-shared library against pinned
Prizrak-Core commit `38cb06d3a5ee8205f00d638e7387525636ba0007`.
