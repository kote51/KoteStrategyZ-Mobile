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
