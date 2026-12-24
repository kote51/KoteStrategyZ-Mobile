# VPN module architecture — WireGuard + AmneziaWG

Status: foundation milestone. No live VPN tunnel is claimed yet.

## Scope
The KSZ VPN tab manages imported WireGuard and AmneziaWG profiles independently from DPI strategy profiles. Initial capabilities: import .conf files, detect protocol, show a secret-free summary, rename/select/delete profiles, and connect/disconnect with explicit state.

Never execute wg-quick hooks (PreUp, PostUp, PreDown, PostDown). Never include private keys, preshared keys or raw config text in logs, analytics, crash reports or diagnostics.

## Engine selection
### WireGuard
Use the official WireGuard Android tunnel library as the first engine candidate. The official project documents embedding com.wireguard.android:tunnel from Maven Central and its userspace wireguard-go fallback.
Upstream: https://git.zx2c4.com/wireguard-android
Android source mirror: https://github.com/WireGuard/wireguard-android

### AmneziaWG
Use the official AmneziaWG Android project and its tunnel/native components as the protocol reference and preferred engine source. A regular WireGuard engine is not AmneziaWG-compatible merely because the config has the same sections; AWG obfuscation parameters must be passed to an AWG-capable backend.
Upstream: https://github.com/amnezia-vpn/amneziawg-android
Protocol documentation: https://docs.amnezia.org/documentation/amnezia-wg/

Audit the exact pinned revision and every submodule license before vendoring or redistributing binaries. Do not assume the official AWG tunnel module is available as a stable Maven artifact.

### Reference implementation to evaluate
wgtunnel/android combines WireGuard and AmneziaWG and documents a separate core repository. It is an architecture reference, not an automatic dependency; audit license, transitive components, API stability and compatibility first.
https://github.com/wgtunnel/android

## Android tunnel ownership
KSZ must have one VPN ownership/control plane. Do not run independent DPI and WireGuard VpnService tunnels simultaneously.
Planned modes: DPI only; VPN only; DPI + VPN only after a single-TUN composed packet path and routing tests exist. Until then, prevent simultaneous starts and explain the conflict.

## Secrets and profile storage
- Keep profile metadata separate from secret material.
- Store imported configuration in app-private storage encrypted with an Android Keystore-backed key; do not use ordinary preferences for raw configs.
- Parse in memory and write atomically only after validation.
- Never log raw config lines or exception messages that may contain keys.
- Delete encrypted profile data and metadata together.
- Import preview redacts keys. Export is an explicit action with a warning that the file contains secrets.

## Milestones
1. Parser and validation — pure Kotlin; identify AWG directives; validate required sections, key sizes, CIDR, endpoints and supported fields; warn on ignored hooks.
2. Encrypted profile store — Android Keystore + authenticated encryption, atomic writes, safe rename/delete.
3. WireGuard engine adapter — official tunnel library, permission flow, foreground service, state/stats.
4. AmneziaWG engine adapter — pinned official source and native ABI builds; verify AWG parameter compatibility.
5. Unified tunnel coordinator — exclusive ownership between DPI and VPN, recovery and network-change handling.
6. UI and end-to-end testing — import, permission, connect/disconnect, DNS, IPv4/IPv6, split routes, process death, Wi-Fi/mobile handoff, Android 16 device.

## Parser foundation
VpnConfigParser is metadata-only. It does not connect, resolve endpoints, persist configuration or expose key values. Unsupported directives are warnings and are never executed. AWG detection uses known obfuscation directive names; actual engine compatibility must be verified against the pinned AWG backend.
