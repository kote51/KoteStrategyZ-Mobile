# Per-network profiles

The Android adapter has a persisted, privacy-conscious profile-selection and engine-startup application path. Selection remains separate from live VPN route management.

## Current implementation

- Four persisted slots: Home Wi-Fi, Mobile, Public Wi-Fi, and Custom.
- Versioned JSON stored in the dedicated `ksz_network_profiles` SharedPreferences namespace.
- A validated, non-VPN physical-network monitor observes Android connectivity callbacks and resolves the active default network only when it is unambiguous.
- Wi-Fi matching uses an opaque SHA-256 digest derived from current link properties. Raw SSID/BSSID/network names are not read or stored. Because link properties can change after DHCP/DNS updates, this digest is conservative and is not guaranteed to identify the same Wi-Fi across every reconnect.
- Cellular selects the Mobile slot; Ethernet/Other can use Custom.
- Auto selection and manual pin/unpin controls are available in Network Lab.
- Per-profile strategy-family ID and IP-family mode can be edited. Disabled, unsupported, ambiguous, or unvalidated profiles fall back to the known default policy.
- Supported ByeDPI strategy-family IDs are resolved into concrete service-specific profiles through the Android v0.13 strategy catalogue.
- During isolated service-engine startup, the selected service profiles are started and verified. If profile startup does not verify, the startup path attempts to restore and verify the previously known-good profiles before adopting the controller baseline.
- Profile decisions and startup/rollback outcomes are recorded as safe metadata.
- Missing Android network identity is treated as unknown, not as a fresh network change on every callback. A rebind decision is requested for first selection, a known identity change, a transport-kind change, or a selected-profile change.

## Deliberate safety boundary

The profile runtime does **not**:
- restart or reconnect AmneziaWG or MTProto;
- create a second VPN/TUN owner;
- change Android routes or APN settings;
- apply per-profile DNS, transport, probe, or fail-safe overrides;
- guarantee that a saved Wi-Fi fingerprint remains stable after every DHCP or DNS change.

Network Lab selection and monitoring report policy; they do not themselves force an immediate engine restart. The chosen policy is consumed by the controlled service-engine startup path. A failed profile startup must retain or restore the previously verified service profiles rather than leave a partially applied strategy baseline.

## Remaining acceptance

1. Add Android-backed preference round-trip and schema-migration tests for the dedicated profile namespace.
2. Prove no reconnect storm or stale CONNECTED state during rapid, reordered, or duplicated network callbacks.
3. Test Wi-Fi/mobile handover, DHCP/DNS changes, manual pinning, and unknown/ambiguous networks on Android devices.
4. Verify rollback under real engine startup failure and confirm healthy unrelated service workers remain available.
5. Keep DNS enforcement and AWG packet routing separate until packet-level enforcement and bootstrap-flow exclusion are independently verified.

CI/source-contract tests do not establish device acceptance. The policy does not bypass Android's permission model and cannot guarantee carrier IPv6 availability.
