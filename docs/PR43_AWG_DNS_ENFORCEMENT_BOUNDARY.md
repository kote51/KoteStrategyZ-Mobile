# PR #43 — AWG DNS enforcement boundary audit

Date: 2026-12-13
Branch: `fix/dpi-probe-recovery-preserve-ui`

## Findings

The current Android integration has one explicit VPN/TUN owner: the official AmneziaWG userspace backend. `AmneziaWgController.connect()` validates the AWG profile, stops the ByeDPI VPN service, then calls `GoBackend.setState(tunnel, Tunnel.State.UP, config)`. The controller comments explicitly prohibit simultaneous TUN instances.

The current `DnsLeakProtectionPolicy` is a pure decision function. Its source documentation correctly states that it is not a packet interceptor and that the AWG TUN adapter must enforce its decision before leak protection can be considered active.

`AwgBoundDohTransport` opens HTTPS connections on the exact Android `Network` supplied by its caller and does not fall back to process-default sockets. Its source documentation also explicitly prohibits activating it from DNS interception until internal bootstrap-flow exclusion exists.

## Safe conclusion

The repository currently contains:
- a policy model for fail-closed/fail-open DNS decisions;
- an AWG-network-bound DoH transport primitive;
- an AWG controller that delegates TUN ownership to the official GoBackend.

It does **not** yet expose a verified packet-level DNS interception/enforcement hook at the KSZ adapter boundary. Therefore the policy and DoH transport must not be described as active system-wide DNS leak protection.

## Required next engineering step

Before connecting enforcement, inspect the exact upstream AmneziaWG backend integration point and establish whether a supported DNS/packet hook exists without forking or duplicating the TUN owner. If no safe hook exists, keep the feature explicitly unavailable/degraded rather than routing DNS over the physical network or creating another VpnService.

## Acceptance evidence still required

- A supported packet-boundary hook with documented ownership and bootstrap exclusions.
- Deterministic tests proving fail-closed blocks DNS when AWG route evidence is absent.
- Packet/interface capture proving DNS goes through AWG on IPv4 and IPv6.
- Device tests across tunnel startup, loss, reconnect, network handover and shutdown.

Source files audited:
- `android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt`
- `android-adapter/src/main/kotlin/com/kotestrategyz/android/AwgBoundDohTransport.kt`
- `core/src/main/kotlin/com/kotestrategyz/core/DnsLeakProtectionPolicy.kt`
