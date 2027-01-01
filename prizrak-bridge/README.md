# KSZ Prizrak bridge

The prototype now has a user-facing Prizrak profile screen with HTTPS
subscription download and local profile import. It sends the Prizrak Box
User-Agent, follows at most three HTTPS redirects, rejects HTTP downgrade and
HTML responses, and caps a profile at 2 MiB. The URL and profile text are
stored in app-private preferences; neither is written to logs.

The initial supported subscription payload is a complete Mihomo/Clash YAML or
JSON configuration. Prizrak Core's `config.Parse` parses the provider text
directly; the Go runtime then overrides the Android-owned TUN fields and calls
`executor.ApplyConfig`. The detached TUN FD is passed separately through JNI,
not injected into provider text by Kotlin. GeoIP/GeoSite sources already
declared in the configuration remain under Core's geodata subsystem.

This is not yet full Prizrak-Box profile-pipeline parity. Raw proxy-key
subscriptions (VLESS/VMess/Trojan/SS), base64 key bundles, AGE-encrypted
subscriptions, Happ/INCY routing profiles, `prizrak-routing` template
composition, response-header metadata/migration/fallback, and automatic
periodic refresh are not implemented yet. Those formats must not be reported
as supported until the corresponding conversion and validation exists.

## TUN ownership and lifecycle

- Android `VpnService.Builder.establish()` creates the TUN.
- The service detaches the descriptor once and passes its positive FD to Core
  through JNI.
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
`syscall.RawConn.Control` and asks the Android binder to protect and bind the
socket to the explicitly published validated physical `Network`. Connected
TCP/UDP `DialContext` sockets receive post-connect source-address
verification. Failures are closed; there is no process-default-network
fallback.

## Remaining acceptance gates

- Validate a real Prizrak Box subscription from the user's provider.
- Android instrumentation tests for service start/stop, VPN revocation, and
  TUN descriptor ownership.
- DNS listener/address correctness and end-to-end IPv4/IPv6 packet flow.
- End-to-end TCP/UDP packet-flow tests and confirmation of every Android UDP
  caller's fixed-peer connected `ListenPacket` path.
- Physical-network loss/handover tests with protect/bind/source verification.
- Multi-ABI packaging beyond arm64.
- Installation and acceptance on the Xiaomi 15T (Android 16).

The feature remains experimental and must not be described as a validated
working VPN until these gates pass. Existing DPI and AmneziaWG production
paths remain unchanged.

## Checks

Run `python3 prizrak-bridge/test_android_underlay.py` and
`python3 prizrak-bridge/test_android_service.py` from the repository root.
The Android ABI gate builds the C shim and Go c-shared library against pinned
Prizrak-Core commit `38cb06d3a5ee8205f00d638e7387525636ba0007`.

## First-party proxy catalogue and selection

The Android app's Prizrak screen now includes a native server picker. While the
Prizrak Core service is running, the Activity talks to the isolated `:prizrak`
process through a Messenger binder. The service calls the in-process Mihomo
Core through JNI, lists selectable `proxy-groups` and their current `now` /
`all` values, and applies a selected node through Mihomo's selector adapter.
The catalogue and selected node are never reconstructed from subscription text
in Kotlin; the live Core is the source of truth. This currently covers Mihomo
manual selector groups. A profile without a selectable proxy group cannot
provide a manual server switcher. The selector UI is available after Core has
started; it does not claim that a started TUN has verified internet traffic. The app-internal IPC endpoint is a separate non-exported service in the same `:prizrak` process; the privileged `VpnService` binder remains restricted to Android. The bridge returns only the Core's selector-group metadata and does not expose raw profile text through IPC. Manual selection is restricted to nodes returned by the selected group's live `all` list.
