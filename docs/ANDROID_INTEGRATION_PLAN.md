# Android application integration plan

## Module boundaries

- `:core`: pure Kotlin service policy and strategy selection; no Android imports.
- `:app` (next stage): Android UI, permission flow and lifecycle.
- `:transport` (next stage): VpnService/TUN, native engine adapter and packet/flow routing.

## API 21 baseline

The app module must use API-21-compatible framework calls for its baseline path. Newer foreground-service declarations, notification channels, network callbacks and permission behavior must be isolated behind SDK checks. Android 8+ background execution restrictions and OEM process management need explicit handling.

## Engine integration gate

Before producing a branded release APK:
- verify the selected engine's declared minSdk and native ABIs;
- inspect the upstream source and licenses;
- build against the intended minSdk;
- install and start/stop VpnService on API 21, API 26 and current Android;
- verify IPv4, IPv6 and DNS behavior independently;
- run service-specific probes without allowing one service's failed profile to alter another service;
- test Telegram MTProto, Discord gateway/voice UDP and YouTube playback/API separately.

Until those checks pass, the existing APK remains an upstream engine alpha and must not be presented as the completed KoteStrategyZ app.
