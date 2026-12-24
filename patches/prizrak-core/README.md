# Prizrak-Core pinned source patch

This patch targets exactly `legiz-ru/Prizrak-Core` commit
`38cb06d3a5ee8205f00d638e7387525636ba0007`.

It fixes two TUN lifecycle defects:

- A cached TUN config is reusable only while the corresponding listener is live.
- Closing/cleaning up a TUN listener invalidates the cached config.
- TUN creation and previous-listener close errors are returned to callers rather than being swallowed by the listener package.

The existing `executor.ApplyConfig` API still returns no error and therefore does not propagate this error itself. The Android bridge must call/check the narrow TUN lifecycle API or a future checked executor API; a nil return from `hub.Parse` is not a readiness signal.

The included test covers the listener/cache reuse predicate. It does not claim to test Android FD ownership, JNI, packet forwarding, or full engine restart on a device.

The GitHub Actions workflow applies this patch to the pinned upstream commit, checks patch applicability, and runs `go test ./listener`.
