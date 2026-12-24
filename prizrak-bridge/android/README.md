# Prizrak Android integration boundary

The pinned Core is built as `libksz_prizrak.so` for Android arm64. The Go
runtime exposes a bounded-config start/stop C ABI. The JNI bridge registers a
service-owned Android `VpnService` and an explicitly selected physical
`Network`; outbound sockets are protected first and bound to that Network.
Connected TCP/UDP `DialContext` sockets receive post-connect source-address
verification. Unconnected `ListenPacket` UDP still needs a post-send source
proof.

`PrizrakVpnService` is a non-UI prototype in process `:prizrak`. It refuses
to establish a tunnel while another Android VPN transport is present, creates
an Android TUN, detaches its FD and transfers it to Core, publishes only
validated physical underlays, and clears the callback before shutdown. The
pinned `sing-tun v0.4.20` implementation wraps the supplied positive FD with
`os.NewFile`; `NativeTun.Close()` closes it. The Android ABI build asserts
that `tun_linux.go` is selected for `GOOS=android`.

The Android engine workflow builds and packages the arm64 shared library under
`app/src/main/jniLibs/arm64-v8a`. This is not a production-ready VPN feature:
there is no user-facing start/configuration flow, no complete unconnected UDP
source verification, no multi-ABI Prizrak library, no Android instrumentation
coverage for TUN ownership/revocation, no full DNS/packet-flow validation, and
no Xiaomi 15T acceptance. Do not expose a Prizrak connection mode until those
gates pass. Existing DPI and AWG implementations remain unchanged.
