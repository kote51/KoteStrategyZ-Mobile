# Android engine decision — 2026-12-08

## First functional transport milestone

Version 0.4.0 uses the GPL-3.0 ByeDPIAndroid project as the Android transport
engine. It provides a local Android `VpnService`, a local ByeDPI SOCKS5 process,
and `hev-socks5-tunnel` to route device traffic through the local engine. It does
not require root or a remote VPN server. It does not encrypt traffic or hide the
public IP address. See upstream documentation and source:
https://github.com/dovecoteescapee/ByeDPIAndroid

The build recipe clones the tagged upstream source with all Git submodules,
changes only package identity, app label, notification title and app version,
then builds with the upstream Gradle wrapper and Android NDK/CMake. The
corresponding source archive and license notice are emitted alongside the APK.

## Explicit limitations of 0.4.0

- This is a general local ByeDPI engine, not yet the requested independent
  YouTube / Discord / Telegram strategy manager.
- It does not yet classify individual flows by service or maintain separate
  adaptive strategies per service.
- TCP desynchronization support does not imply full Discord voice/UDP/QUIC
  compatibility. UDP behavior must be tested separately.
- No automatic strategy scoring or per-service rollback is claimed.
- It has not yet been built or tested on the user's Xiaomi Android 16 device.

## Next implementation stage

Add a service policy layer and a strategy profile controller over the working
local transport. Profiles must be validated against actual service traffic;
ordinary HTTPS reachability probes alone are insufficient evidence of DPI bypass.

## Pinned upstream revision

The build recipe pins the upstream release tag `v1.2.0` (release commit
`9d289f0`) rather than silently tracking an unreviewed moving branch. This is
reproducible, but it is not the newest possible fork or a guarantee that every
provider-specific strategy works in 2026. The engine is a baseline to extend,
not a claim of universal unblocking.
