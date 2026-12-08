# Android compatibility policy

## Target range

- Minimum product target: Android 5.0 (API 21), subject to dependency and device validation.
- Primary supported range: Android 8.0 (API 26) through current Android releases.
- Android 5.0–7.1 are legacy compatibility targets. They receive the common feature set only where the selected transport and TLS stack support it.
- New Android releases are supported after CI and physical-device regression checks.

## Architecture rules

1. Keep strategy selection, profile scoring, service identifiers and probe result models in the Android-independent `:core` module.
2. Keep Android framework calls behind adapters in the Android application module.
3. Guard APIs introduced after API 21 with SDK-version checks; never call newer APIs unconditionally from shared code.
4. Declare the actual `minSdk` in the app module only after verifying every native and Java/Kotlin dependency against API 21.
5. Prefer a single APK with runtime capability detection. If a native engine cannot support API 21, publish a clearly versioned legacy-compatible build or raise the minimum honestly; do not silently ship an APK that installs but fails at runtime.
6. Do not equate Android API compatibility with DPI-bypass compatibility. Network operators, IPv4/IPv6, QUIC/UDP, OEM background restrictions and service-side protocol changes require separate tests.

## Validation matrix

The planned emulator matrix is Android 5.0 (API 21), 6.0 (23), 7.1 (25), 8.0 (26), 10 (29), 12 (31), 14 (34) and 16 (36 where the image is available). Physical-device checks must additionally cover at least one AOSP-like device and one aggressively managed OEM device.

## Current status

The repository currently contains a portable Kotlin policy core and a separately built upstream ByeDPIAndroid engine alpha. The core is not yet wired into the engine APK. API 21 is the compatibility target, not a verified support claim. The upstream engine's own minimum SDK and native ABI requirements remain a release gate.
