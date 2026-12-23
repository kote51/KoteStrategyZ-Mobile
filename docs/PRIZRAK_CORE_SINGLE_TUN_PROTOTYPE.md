# Prizrak-Core single-TUN prototype

Status: design and source-audit stage. The existing AmneziaWG backend remains the production path. No new runtime engine is enabled.

## Target topology

```text
KSZ Android VpnService
  └── establishes the only Android TUN descriptor
       └── JNI lifecycle adapter
            └── embedded Prizrak-Core Go bridge
                 ├── TUN packet I/O (the only reader/writer)
                 ├── AmneziaWG WireGuard outbound
                 ├── proxy outbounds
                 ├── DNS and route rules
                 └── Android-protected physical sockets

KSZ MTProto Relay ── attaches to a verified Core route in a later milestone

Existing ByeDPI / ByeByeDPI local mode ── unchanged, separate and mutually exclusive
```

## Immutable upstream pin and descriptor ownership

- Prizrak-Core `Alpha` commit audited: `38cb06d3a5ee8205f00d638e7387525636ba0007`.
- Its module path is `github.com/metacubex/mihomo`; the module declares Go 1.20.
- Its `go.mod` pins `github.com/metacubex/sing-tun v0.4.20`.
- In sing-tun v0.4.20's Linux/Android implementation, a supplied positive `FileDescriptor` is wrapped directly with `os.NewFile(uintptr(fd), "tun")`; `NativeTun.Close()` closes that `os.File`. This is a confirmed ownership transfer, not a duplicated descriptor.
- Therefore, after handing the descriptor to Core, Kotlin must not close or reuse it. Core shutdown owns the close. Startup failure paths must prove whether ownership was accepted before deciding who closes the descriptor; a double-close or premature close can kill the tunnel or close a reused FD.
- The Core commit is now immutable for the prototype source audit; build integration must use this exact SHA, not the moving `Alpha` branch.

## Source-audit results

The evaluated Prizrak-Core `Alpha` source has the required building blocks:

- Android TUN listener accepts a `FileDescriptor` in its TUN configuration.
- The sing-tun listener passes the descriptor to the Android-capable TUN implementation.
- Android-specific package-manager and UID resolution code is present.
- The WireGuard outbound can instantiate the AmneziaWG userspace device and accepts the documented obfuscation parameters.
- The core exposes `hub.Parse(configBytes)` and `hub/executor.Shutdown()`, which are candidates for an embedded lifecycle bridge.

The command-line `main.go` is not an Android embedding API. A dedicated bridge and Android socket-protection adapter are required.

## Work sequence

1. Pin an immutable upstream commit and complete license/build provenance.
2. Prove a minimal Android arm64 Go shared-library build with a serialized start/stop bridge.
3. Establish descriptor ownership and prove Core uses the supplied FD without creating a second TUN.
4. Integrate Android `VpnService.protect()` for Core outbound sockets and bind them to the selected physical network.
5. Translate one saved AWG profile into the Core AWG outbound and verify handshake/data.
6. Test DNS, IPv4/IPv6, MTU, app exclusions, lifecycle, and Wi-Fi/mobile handover.
7. Only then connect MTProto Relay to Core routes and consider additional proxy outbounds.

## Explicit non-goals

- No ByeDPI/ByeByeDPI changes or integration.
- No changes to the existing production AWG backend during the prototype.
- No app-version bump, `main` changes, or production-default switch.
