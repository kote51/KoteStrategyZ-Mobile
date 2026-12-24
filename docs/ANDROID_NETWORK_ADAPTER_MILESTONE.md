# Android network adapter milestone

## Added

- `KoteNetworkMonitor` observes Internet-capable Android networks through
  `ConnectivityManager.NetworkCallback` (API 21+).
- `NetworkSnapshot` reports Wi-Fi / cellular / Ethernet / other transport,
  presence of non-link-local IPv4 and IPv6 addresses, Internet capability,
  and Android's validated-network flag where available (API 23+).
- `NetworkFamilyProbe` resolves a hostname on a selected Android `Network`
  and attempts a TCP connection through that network's socket factory for
  IPv4 or IPv6 independently. This is a real network-bound probe, not a
  simulated result.

## Safety boundary

These classes are an Android adapter layer and are included in the generated
APK source tree. They do not yet trigger VPN rebinds, modify routes, or select
the active IP-family policy automatically. The monitor reports observed
network facts; the probe reports DNS/TCP reachability only. A successful TCP
connection does not prove TLS/HTTP access or that YouTube, Discord, or Telegram
works through the DPI-bypass engine. Service-specific end-to-end checks remain
separate work.

The VPN service starts the monitor when the service is created, records network snapshots in the Android log, and unregisters the callback when the service is destroyed. The IPv4/IPv6 TCP probe is available to the next service-health controller but is not yet automatically scheduled. The classes use APIs available from Android 5.0 (API 21). Runtime behavior
still requires device testing, including Android 5.0 and modern vendor builds.


## End-to-end service probes through the local engine

Added `Socks5ServiceProbe` for YouTube, Discord, and Telegram. It connects to
the local SOCKS5 listener, issues a SOCKS5 CONNECT request using the service
hostname, performs a hostname-verified TLS handshake, and requests a small
service endpoint. The returned portable `ProbeResult` can be fed directly to
`ServiceHealthPolicy`. A probe must be run off the main thread and only while
the local proxy is running. It reports endpoint reachability, not that every
feature of the app works; for example, a successful Telegram API probe does
not certify MTProto media or calls, and a Discord gateway probe does not test
voice UDP/QUIC. Scheduling, UI display, and automatic strategy rollback are
not yet wired to these probe results.
