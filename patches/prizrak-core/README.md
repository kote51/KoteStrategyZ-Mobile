# Prizrak-Core pinned source patches

These patches target exactly `legiz-ru/Prizrak-Core` commit
`38cb06d3a5ee8205f00d638e7387525636ba0007`.

- `0001-tun-lifecycle.patch` prevents reuse of a cached TUN configuration when its listener is absent, invalidates the cache on close, and returns listener creation/teardown errors.
- `0002-propagate-tun-error.patch` propagates TUN startup errors through `executor.ApplyConfig`, `hub.ApplyConfig`, and `hub.Parse`. A successful parse/apply return is therefore no longer reported when TUN creation failed.

The patches do not establish Android FD ownership, JNI correctness, packet forwarding, or device restart behavior. Those remain separate integration gates. Core configuration still applies other global subsystems; this is not yet a narrow isolated TUN-only runtime API.

CI applies both patches to the pinned upstream commit and runs `go test ./listener ./hub/...`.
