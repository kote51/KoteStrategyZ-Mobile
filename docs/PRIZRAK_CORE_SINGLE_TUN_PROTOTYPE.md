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

## Additional lifecycle audit — hard blocker before bridge implementation

The pinned Core source was traced beyond the public entry points:

- `hub.Parse(configBytes)` calls `executor.ParseWithBytes`, then `ApplyConfig`; this applies global Core state and calls `executor.ApplyConfig`, which updates DNS, listeners, TUN and other process-wide subsystems. It is not a narrow TUN start function.
- `executor.Shutdown()` calls `listener.Cleanup()`, `tproxy.CleanupTProxyIPTables()` and fake-pool persistence. `listener.Cleanup()` closes and nils the global TUN listener, but does not reset the package-global `LastTunConf`.
- `listener.ReCreateTun()` compares the new configuration with `LastTunConf` before checking whether the global listener is nil. If the config compares equal after shutdown, it returns without recreating the listener. If Android reuses the same descriptor number and the remaining TUN configuration is unchanged, a stop/start cycle can therefore leave the Core without a TUN listener.
- `hub.Parse()` can return nil even when `listener.ReCreateTun()` logged a TUN startup error: the listener creation error is handled inside `ReCreateTun` and is not returned through `executor.ApplyConfig`. A successful Parse return is not a readiness signal.
- The current KSZ lifecycle adaptation now resets the cached TUN config when the listener is closed, propagates TUN creation errors through `executor.ApplyConfig`/`hub.Parse`, and serializes `executor.Shutdown()` against config application while surfacing TUN close errors. This is a meaningful partial fix, not proof that every Core global subsystem is reset: shutdown still cleans only the TUN listener, TProxy iptables and fake-pool persistence. Do not reuse the same Core process for a fresh session until all process-global listeners/services have an explicit teardown or the Android service is isolated and its process is reliably terminated.

These findings block a naïve JNI wrapper around `hub.Parse` / `executor.Shutdown`. Before the bridge is considered startable, the pinned Core needs a narrow, reviewed lifecycle patch or an equivalent isolated process strategy that:
1. reports TUN listener creation failure synchronously;
2. serializes start/stop and rejects duplicate starts;
3. guarantees shutdown closes the accepted FD exactly once;
4. resets or otherwise invalidates the cached TUN configuration after shutdown;
5. proves restart with the same config and a recycled descriptor number;
6. prevents unrelated global listeners and platform-specific route setup from being started.

Do not work around this by changing the descriptor number artificially or by leaving old engine processes alive. A single dedicated Prizrak service process may be created for each active session only if stop waits for full Core shutdown and confirmed process death before another session starts. Add deterministic Go tests and Android instrumentation against the pinned source before enabling JNI.

## Android process-boundary decision — preferred isolation design

The source audit supports a safer prototype boundary than reusing the existing DPI VPN service:

- Add a **new, dedicated Prizrak VpnService component** in the generated Android app manifest, declared with a private app process such as android:process=":prizrak". This is a normal app process, **not** isolatedProcess=true, because Core needs the app's network permissions.
- Keep the existing ByeDPI ByeDpiVpnService, its native engine, and its local SOCKS path unchanged. Do not move that service into the Prizrak process or reuse it as a host.
- The dedicated Prizrak service creates the one Android TUN descriptor itself. JNI and the embedded Core run in that same process; the descriptor is handed directly to Core there. Do not pass a raw FD through an Intent or serialize it through a second process.
- The main app process is only the controller/UI. It must stop the currently active VPN owner and receive confirmed teardown before starting Prizrak. The Prizrak service is the sole VPN/TUN owner while this method is active.
- On stop, Core shutdown must complete, the accepted TUN descriptor must be closed exactly once, and the service must publish a terminal state. The controller must not start another VPN owner until the Prizrak process is confirmed dead.
- Because Android may keep an otherwise idle process cached after stopSelf(), clean service stop alone is not proof of process-global state destruction. The prototype must implement and test an explicit post-cleanup process-termination handshake (including a bounded timeout and recovery if termination fails). Do not kill the process before Core has returned and released the TUN descriptor.
- A force-killed or crashed Prizrak process must be treated as a disconnected VPN: the controller detects process/service death, clears stale state, and only then permits another VPN owner to start.

This design isolates Core's process-global DNS/listener/runtime state without modifying ByeDPI. It is a **preferred implementation strategy, not yet implemented or accepted**. It still requires a real Android instrumentation test proving process death, descriptor closure, and a fresh process on the next start.

### Why not reuse the existing per-service DPI workers?

The generated ByeDPIAndroid wrapper already declares several proxy workers in distinct app processes, but those are ordinary proxy services. Its existing ByeDpiVpnService itself owns the DPI TUN and must remain untouched. Prizrak needs its own VPN service/process boundary; merely assigning the Go library to a different process while leaving the TUN service elsewhere would complicate descriptor ownership and socket protection.

## Main-screen method selector

The home screen should expose one concise **Methods / Методы подключения** entry. It opens three mutually exclusive methods:

- **AmneziaWG** — current supported AWG VpnService/backend.
- **Prizrak-Core** — experimental until all bridge, packet, and device gates pass; then its own settings/status screen.
- **ByeDPI** — existing local DPI/VPN mode, unchanged.

Only one VPN/TUN owner may be active at a time. Selecting a method must stop the currently active VPN owner and wait for confirmed teardown before starting another. ByeDPI's native engine and service remain untouched. MTProto Relay is a separate Telegram feature that follows the selected supported route; it is not a fourth VPN method and must not be presented as one.
