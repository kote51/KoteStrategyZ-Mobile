# KoteStrategyZ Mobile — service policy core

## What this milestone adds

The first project-owned Kotlin policy layer defines service identities for YouTube, Discord and Telegram, named engine profiles scoped to one service, service-specific probe results, and deterministic profile selection with failure counters and rollback.

A failed Telegram candidate cannot change the active YouTube or Discord profile. The selector does not perform network probes, classify packets, configure Android VpnService, or claim to bypass DPI by itself.

## Integration requirements

The next Android integration stage must provide:

1. Traffic classification that maps flows to service identities, including TLS, QUIC and MTProto-aware handling.
2. A transport adapter capable of applying different policies to flows without restarting unrelated service traffic.
3. Real service-specific probes (YouTube playback/API, Discord gateway and voice/UDP where applicable, Telegram MTProto).
4. Persistence of per-service active profiles and failure history.
5. A safe rollback path to the known-good device configuration.

The current 0.4.0 APK remains the upstream ByeDPIAndroid engine alpha. This policy core is not yet wired into that APK. The working MegaFon baseline (DISOOB, split 1, OOB a, HTTP/HTTPS/UDP enabled, UDP fake count 1, APN IPv4, app IPv6 disabled) must be retained as a device test reference, not overwritten.
