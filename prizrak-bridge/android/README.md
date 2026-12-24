# Prizrak Android integration boundary

The pinned Prizrak Core is built as `libksz_prizrak.so` for Android arm64.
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
and acceptance on the Xiaomi 15T. Existing DPI and AmneziaWG implementations
remain unchanged.

Run `python3 prizrak-bridge/test_android_service.py` and
`python3 prizrak-bridge/test_android_underlay.py` from the repository root.
