# Per-network profiles

The portable core now contains a deterministic policy for selecting a profile by Android's active default-network transport class:

- Wi-Fi
- cellular
- Ethernet
- other / unknown

Each profile can carry a strategy profile identifier and an IP-family mode. Missing per-network entries use the explicit default profile. The selector requests a VPN rebind when the active network identity or selected profile changes, and avoids needless reconnects when both remain stable.

## Integration boundary

This is a tested policy model, not yet an Android implementation. The Android adapter must:

1. Observe the active default network using `ConnectivityManager` callbacks.
2. Map capabilities to `NetworkKind` without relying on SSID or other sensitive identifiers.
3. Derive a stable, process-local network identity and handle identity changes safely.
4. Persist user profiles locally (for example with DataStore) and validate restored values.
5. Bind probe sockets and transport sockets to the selected Android `Network` where supported.
6. Coordinate a single controlled VPN re-establishment through the recovery policy; do not reconnect on every capability callback.

The policy does not change APN settings, does not bypass Android's permission model, and does not guarantee that a carrier provides IPv6.
