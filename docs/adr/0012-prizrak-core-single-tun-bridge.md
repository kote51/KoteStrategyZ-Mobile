# ADR-0012: Evaluate Prizrak-Core as the single VPN/TUN packet engine

- **Status:** Accepted
- **Date:** 2026-12-24
- **Owners:** KSZ maintainers
- **Related:** ADR-0001, ADR-0008, ADR-0011
- **Related roadmap items:** Isolated Prizrak-Core prototype evaluation; no production migration approval
- **Supersedes:** None
- **Superseded by:** None

## Context

KSZ currently uses the official AmneziaWG Android GoBackend as the active VPN/TUN owner. Prizrak-Core (the `Alpha` branch of `legiz-ru/Prizrak-Core`) is a Mihomo-derived Go core. Its source contains an Android TUN listener, a `FileDescriptor` option in `listener/config.Tun`, and an AmneziaWG-capable WireGuard outbound.

This makes a single-core topology plausible, but does not establish that the current Android app can safely embed and operate it. The upstream executable entry point is `package main`; embedding requires a dedicated Go bridge around `hub.Parse` and `hub/executor.Shutdown`, plus an Android/JNI lifecycle adapter. The file-descriptor handoff, descriptor ownership, socket protection, and shutdown behavior must be proven.

## Decision

Evaluate this topology in the existing KSZ work branch:

1. KSZ's Android `VpnService` remains the only component that requests Android VPN permission and establishes the one TUN descriptor.
2. The prototype passes that descriptor to Prizrak-Core through its `tun.file-descriptor` setting. Core must use the supplied descriptor and must not create another TUN.
3. Prizrak-Core is the only packet reader/writer for that descriptor.
4. AmneziaWG is configured as a Core WireGuard outbound with the AmneziaWG options; it is not started through the current independent AWG `GoBackend` in this experimental mode.
5. Other proxy outbounds and route rules are evaluated in Core. MTProto Relay remains a separate KSZ feature and is integrated only after the Core route is proven.
6. The existing AWG backend remains available as the known-good fallback until device acceptance is complete.

## Alternatives considered

- Keep the existing AmneziaWG backend as the only VPN/TUN engine. This remains the production baseline and avoids introducing an unvalidated Core lifecycle.
- Evaluate Prizrak-Core as an isolated, opt-in prototype with a dedicated service/process and strict single-TUN ownership. This is the selected evaluation path; it does not authorize production migration.

## Hard boundaries

- **Do not modify ByeDPI/ByeByeDPI, its JNI/native engine, its service, or its local SOCKS path.** DPI remains the existing separate local mode and is not included in this prototype.
- Never run two Android VPN services or two readers on one TUN descriptor.
- Do not let Core auto-create a TUN when an Android descriptor is supplied.
- Do not enable Linux-oriented auto-route/auto-detect behavior on Android without a specific Android implementation and tests.
- All Core outbound sockets must be protected/bound to the physical underlay so they cannot loop back into the VPN. Fail closed if socket protection cannot be confirmed.
- Keep secrets out of logs, diagnostics, generated test fixtures, and committed configs.
- Do not change the app version or `main`.

## Required implementation work

- Pin the exact Prizrak-Core commit and record its Go version, license, dependency graph, and build provenance. Do not build from a moving branch head.
- Add a dedicated Go shared-library bridge with serialized start/stop, bounded config input, explicit error reporting, and idempotent shutdown. Avoid relying on the upstream CLI's global flag parsing. First add a narrow lifecycle patch or isolated process design that makes TUN startup errors observable, resets cached TUN state on shutdown, and proves same-config/recycled-FD restart.
- Prefer a dedicated Prizrak VpnService component in its own normal app process (for example, android:process=":prizrak"). The service must create the TUN descriptor and host JNI/Core in the same process; do not pass a raw FD across processes.
- Keep the existing ByeDPI VpnService, JNI/native engine, and SOCKS path unchanged. Do not use isolatedProcess=true because the Core process requires network access.
- After Core shutdown and exactly-once TUN close, terminate the dedicated Prizrak process and confirm process death before allowing a subsequent VPN owner or session to start. A clean stopSelf() alone is insufficient proof because Android may retain a cached process.
- Add a narrow JNI/Kotlin adapter. The Android service owns the descriptor creation; Core owns packet I/O only after a successful start handoff. Define and test exactly who closes the descriptor on every success and failure path.
- Implement Android `VpnService.protect()` for every Core-created outbound socket, plus stable physical-network binding and network-change updates.
- Translate and validate an imported AWG profile into Core's WireGuard/AmneziaWG outbound schema without logging key material. Reject unsupported directives rather than silently dropping them.
- Keep DNS, IPv4/IPv6, MTU, app exclusions, routing loops, service lifecycle, and Wi-Fi/mobile handover explicit in the test matrix.

## Acceptance gates

1. **Lifecycle API gate:** TUN creation failure is synchronous and observable; duplicate start/stop are safe; shutdown closes the accepted descriptor exactly once; cached TUN config cannot suppress restart; same-config/recycled-FD restart passes.\n2. **Build gate:** Go shared library and JNI adapter build for arm64-v8a first; then all supported ABIs. The existing APK build must remain unchanged until the prototype is independently buildable.
3. **Lifecycle gate:** start, duplicate start, stop, duplicate stop, startup failure, process death, descriptor closure, and restart tests. Verify the dedicated Prizrak process is dead before a new VPN owner/session is started; verify ByeDPI service/process behavior is unchanged.
4. **Packet gate:** one and only one TUN owner; TCP, UDP, DNS, IPv4, IPv6, MTU, fragmentation, and app-exclusion tests.
5. **Routing gate:** AWG outbound handshake and data transfer; direct/proxy outbound; physical socket protection; no tunnel recursion.
6. **Device gate:** packet captures on Wi-Fi and mobile, network handover, DNS behavior, shutdown, and leak checks on the target Android device.
7. **Regression gate:** existing AWG + MTProto behavior and DPI-only mode remain unchanged.

No production default, current AWG backend, or DPI behavior changes until all gates pass and the user explicitly approves migration.

## Upstream and licensing

- Source: https://github.com/legiz-ru/Prizrak-Core
- Evaluated immutable source commit: `38cb06d3a5ee8205f00d638e7387525636ba0007` (Prizrak-Core `Alpha` snapshot).
- Upstream README declares GPL-3.0 and includes a downstream naming restriction concerning the word `mihomo`. Complete license and distribution review before shipping binaries.

## Evidence at decision time

- `listener/config/tun.go` defines `FileDescriptor`.
- `listener/sing_tun/server.go` detects and passes the supplied descriptor into the sing-tun options.
- `listener/sing_tun/server_android.go` contains Android package-manager integration.
- `adapter/outbound/wireguard.go` selects `amnezia.NewDevice()` when `AmneziaWGOption` is configured and exposes AWG obfuscation fields.
- `hub.Parse` and `hub/executor.Shutdown` are available as candidate embedded lifecycle entry points.
- `hub.Parse` parses bytes and applies global configuration; `executor.Shutdown` invokes listener cleanup. `listener.Cleanup` closes the global TUN listener but does not reset `LastTunConf`; `ReCreateTun` can skip recreation when the next config compares equal while the listener is nil.\n- `ReCreateTun` absorbs/logs TUN creation errors, so a nil return from `hub.Parse` does not prove TUN readiness.\n- These source findings establish feasibility candidates only; they do not prove Android embedding, descriptor ownership, socket protection, or runtime correctness.


## Consequences

The existing AmneziaWG backend remains the production fallback, while Prizrak-Core work is limited to an isolated prototype. The dedicated service/process, descriptor ownership, socket protection, lifecycle, packet, routing, device, and regression gates remain mandatory. No production default or APK release is authorized by this decision.

## Change history

- 2026-12-24: Initial accepted decision for isolated prototype evaluation; production migration remains unapproved.
