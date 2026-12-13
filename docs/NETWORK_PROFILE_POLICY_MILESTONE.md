# Per-network profiles

The Android adapter now has a persisted, privacy-conscious profile-selection path. It is intentionally not an automatic VPN reconfiguration feature yet.

## Current implementation

- Four persisted slots: Home Wi-Fi, Mobile, Public Wi-Fi, and Custom.
- Versioned JSON stored in the dedicated `ksz_network_profiles` SharedPreferences namespace.
- A validated, non-VPN physical-network monitor observes Android connectivity callbacks and resolves the active default network only when it is unambiguous.
- Wi-Fi matching uses an opaque SHA-256 digest derived from current link properties. Raw SSID/BSSID/network names are not read or stored. Because link addresses and DNS servers can change, this digest is conservative and is not guaranteed to identify the same Wi-Fi across DHCP or network changes.
- Cellular selects the Mobile slot; Ethernet/Other can use Custom.
- Auto selection and manual pin/unpin controls are available in Network Lab.
- Per-profile IP-family mode can be edited. A missing or disabled profile falls back to the default policy.
- Profile decisions are journaled as safe metadata.

## Deliberate safety boundary

The current runtime selects and displays a policy only. It does **not**:
- translate a stored strategy ID into engine arguments;
- restart or reconnect ByeDPI, AmneziaWG, or MTProto;
- change Android routes or APN settings;
- create a second VPN/TUN;
- apply DNS, transport, probe, or fail-safe overrides per profile.

The saved strategy ID is currently metadata. The next implementation step is a validated strategy-ID catalogue and an explicit, opt-in, DPI-only apply/confirmation path, coordinated with bounded engine recovery. AWG remains untouched.

## Remaining acceptance

1. Add preference migration and Android round-trip tests.
2. Add validated strategy selection and per-profile resolver/transport/probe/fail-safe policy.
3. Prove no reconnect storm or stale CONNECTED state during rapid network callbacks.
4. Test Wi-Fi/mobile handover, DHCP changes, manual pinning, and unknown/ambiguous networks on Android devices.

CI/source-contract tests do not establish device acceptance. The policy does not bypass Android's permission model and cannot guarantee carrier IPv6 availability.
