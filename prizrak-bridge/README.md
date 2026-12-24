# KSZ Prizrak bridge lifecycle contract

This is the first isolated implementation slice, **not an integrated Prizrak-Core
runtime**. It contains a Go lifecycle supervisor and deterministic contract tests.
A C ABI start/stop entry point now validates bounded config input and requires the Android TUN file descriptor. It invokes the pinned Core lifecycle. The ABI deliberately installs a fail-closed socket hook until JNI supplies Android protect()+bindSocket(); therefore outbound traffic cannot work yet. No JNI symbols, Android service, or app UI is wired yet.

## Ownership contract

- Android's VpnService is the only TUN creator.
- An FD rejected before calling Engine.Start remains caller-owned.
- Once Engine.Start is entered, Engine owns the FD, including startup-error paths,
  and must close it exactly once.
- Engine.Stop is synchronous and must close the accepted FD exactly once before
  returning, even if ancillary cleanup reports an error.
- Start/Stop calls are serialized. A duplicate start is rejected without consuming
  its candidate FD. A completed stop permits a fresh start with the same numeric FD
  and identical config.

The fake-engine tests verify the supervisor contract only. They do **not** establish
that upstream Prizrak-Core currently satisfies it. The audited upstream lifecycle
hazards remain blockers: TUN startup errors are swallowed, cached LastTunConf can
suppress restart after cleanup, and global listeners need isolation. Do not connect
this supervisor to Core until a patched, pinned Core adapter passes equivalent
FD-level tests on Android.

## Local check

    cd prizrak-bridge
    go test -race -count=1 ./...


## Android arm64 ABI probe

`scripts/build-prizrak-android-abi.sh` checks whether the pinned, lifecycle-patched
Core can be linked as an Android arm64 `.so` using the project's NDK 26.1 toolchain.
The dedicated `Prizrak-Core Android arm64 ABI build` workflow runs this gate.

This is intentionally **only a build/ABI probe**. It does not expose start/stop
runtime entry points, does not call `hub.Parse`, does not accept or own a TUN FD,
does not install the Android socket hook, and is not copied into the APK. Passing
it proves neither JNI integration nor packet routing. The next gates remain a
real JNI callback for `VpnService.protect()` + physical `Network.bindSocket()`,
post-connect source verification, serialized Core lifecycle, and Android service
process-death/FD-ownership instrumentation.
