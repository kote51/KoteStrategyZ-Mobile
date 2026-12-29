# Prizrak Android integration boundary

The pinned Prizrak Core currently builds as `libksz_prizrak.so` for Android `arm64-v8a`. This is the first validated build target, not a claim that other Android ABIs are supported.
The Android screen accepts either a local text profile or an HTTPS subscription
URL. The downloader follows at most three HTTPS redirects, rejects HTTP
downgrades and HTML responses, and caps downloaded profile data at 2 MiB.
Subscription URLs and profile text are stored in app-private preferences; the
URL is not written to logs or displayed back in the UI.

The first supported subscription/configuration format is Mihomo/Clash YAML
and JSON, matching the pinned Core parser. The Core's `config.Parse` parses
the original provider text; the Android runtime then overrides only the TUN
ownership fields (system stack, detached Android FD, addresses, MTU, and
auto-route flags) before applying the parsed config. This avoids rewriting
the provider's YAML in Kotlin and keeps the Android-owned TUN descriptor out
of the subscription itself. GeoIP/GeoSite data sources declared in the
configuration are left to Core's own geodata subsystem. Base64-only or
provider-specific subscription encodings are not yet claimed as supported.

The JNI bridge passes the raw profile bytes and detached TUN FD to the Go ABI.
The dedicated `:prizrak` process registers the service-owned Android
`VpnService` and an explicitly selected physical `Network`; outbound sockets
are protected first and bound to that Network. Connected TCP/UDP
`DialContext` sockets receive post-connect source-address verification.

This remains an experimental integration, not a production-ready VPN feature.
Open gates include actual Prizrak Box subscription-format acceptance,
end-to-end IPv4/IPv6 and DNS/UDP packet flow, Android instrumentation coverage
for TUN ownership/revocation, multi-ABI packaging, network handover testing,
and device-independent acceptance across the declared Android API/ABI matrix and representative devices from multiple OEM families. Existing DPI and AmneziaWG implementations
remain unchanged.

## Platform compatibility and support claims

The implementation is intended to be vendor-neutral and must use public Android APIs; no phone model is a product dependency. Android 9 (API 28) is the minimum target. The initial native ABI is `arm64-v8a`. `armeabi-v7a`, `x86_64`, and `x86` may be declared supported only after the Core library, JNI bridge, generated-app packaging, and instrumentation pass for each ABI. Emulator success alone does not establish physical-device support.

Acceptance must cover API 28 and a current Android API level, emulator lifecycle/packet tests, and real traffic on representative physical devices from at least two OEM families. Record API level, ABI, OEM, build fingerprint, and network conditions. Include process reclamation, background restrictions, VPN permission revocation, IPv6 availability, Wi-Fi/mobile handover, DNS/leak checks, and stop/restart. A single handset run is evidence for that handset only, not universal Android compatibility.

Run `python3 prizrak-bridge/test_android_service.py` and
`python3 prizrak-bridge/test_android_underlay.py` from the repository root.
