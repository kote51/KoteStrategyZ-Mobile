# Prizrak Android JNI boundary

The pinned Core is built as `libksz_prizrak.so` for Android arm64. The Go
`runtime.go` exports a bounded-config start/stop C ABI, and `jni_bridge.c`
marshals Kotlin `ByteArray` configuration input and returns native errors to
`PrizrakCoreNative`.

This is a lifecycle bridge prototype only. It does not create a TUN, own a
`VpnService`, publish a physical Android `Network`, or install the required
`VpnService.protect(fd)` + `Network.bindSocket(fd)` socket callback. Until
that callback exists, Core outbound socket attempts are rejected fail-closed.
Do not expose a Prizrak connection mode or package this library as a usable
VPN feature until the dedicated service, FD ownership, routing, and device
acceptance gates pass.
