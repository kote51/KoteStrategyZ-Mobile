# ADR-0013: Import Amnezia vpn:// gateway subscriptions into AWG

- **Status:** Proposed
- **Date:** 2026-12-30
- **Owners:** KSZ maintainers
- **Related roadmap items:** AmneziaWG profile import and subscription refresh
- **Supersedes:** None
- **Superseded by:** None

## Context

KSZ currently imports AmneziaWG as a native WireGuard-style `.conf` profile, validates it with `VpnConfigParser`, and stores the resulting configuration in the encrypted local profile store.

Amnezia also supports text keys beginning with `vpn://`. The supplied Premium V2 example was decoded locally without logging or retaining its credential. Its payload is a compressed JSON envelope with:

- `api_config.service_type = amnezia-premium`;
- `api_config.service_protocol = awg`;
- `api_config.user_country_code`;
- `auth_data.api_key`.

This is a gateway subscription credential, not an embedded AWG `.conf`. Decoding Base64/Zlib alone cannot produce a tunnel configuration. The official Amnezia client obtains the AWG configuration from its Gateway API, generates a client WireGuard key pair, sends the public key in the `v1/config` request, decodes the returned `config` payload, and substitutes the generated private key into the returned AWG profile.

The official client uses `libagw` for encrypted Gateway transport and proxy failover. KSZ's pinned AmneziaWG Android module already builds `libwg-go.so` as a Go `c-shared` library with Go 1.25 and JNI entry points. The preferred integration is to pin `libagw`'s pure-Go `gateway` package inside this existing AWG Go binary and expose a narrow JNI request surface there; this avoids introducing a second Go runtime into the app process. `libagw v1.0.8` declares Go 1.23 and is compatible with the AWG Go 1.25 toolchain, while `v1.0.9` declares Go 1.27. Do not put this client into the separate Prizrak process or add another Go shared library. KSZ still has no Gateway endpoint/public-key environment or Premium subscription refresh path. A direct unencrypted HTTP implementation or hard-coded key would not be an acceptable substitute.

## Decision

Implement `vpn://` import as a distinct AWG subscription-import path, separate from ordinary `.conf` import:

1. Add a paste-from-clipboard entry in the existing AWG configuration manager. Accept bounded, trimmed `vpn://` text and validate the URI envelope before any network operation.
2. Decode and classify the envelope without exposing its API key in logs, diagnostics, exceptions, analytics, or UI text. Reject malformed, oversized, unsupported, or non-AWG payloads with actionable but secret-free errors.
3. Pin `github.com/amnezia-vpn/libagw` at `v1.0.8` and integrate its pure-Go `gateway` package into the existing AmneziaWG `libwg-go.so` Go runtime (Go 1.25). Expose only the required create/post/cancel/destroy operations through the same shared library's JNI bridge. Do not add a second Go runtime, build a standalone `libagw.so`, or put the Gateway client in Prizrak's isolated process. Do not invent a plain HTTP endpoint or bypass Gateway request-envelope security.
4. Obtain the Gateway endpoint and public key from a reviewed, versioned environment/configuration source. Do not hard-code private credentials or trust values supplied by the untrusted URI.
5. For AWG, generate a fresh client key pair locally; send only the public key to the Gateway; decode the returned server config; substitute the locally generated private key; validate the resulting AWG profile with the existing parser; then save the subscription metadata and generated profile using encrypted Android Keystore-backed storage.
6. Keep the subscription key for refresh in encrypted storage, separate from the active tunnel profile. Never include it in event logs, crash messages, backup plaintext, or clipboard diagnostics.
7. Refresh only through the Gateway client with bounded timeouts, explicit cancellation, and safe replacement semantics. Preserve the last-known-good AWG profile if refresh fails.
8. Keep this feature inside the existing single AWG VPN/TUN owner. Do not add a second VPN service or alter DPI, MTProto routing, Prizrak, app version, or `main`.

## Alternatives considered

1. **Treat `vpn://` as Base64/Zlib containing a ready AWG config** — rejected for Premium V2. The supplied envelope contains an API key and service metadata, not a tunnel config.
2. **Call a guessed HTTPS endpoint directly** — rejected. Gateway transport uses the official `libagw` client and environment-provided endpoint/public-key material; guessing either would create a security and compatibility risk.
3. **Ask the user to convert the link to `.conf` externally** — rejected as the product solution. It loses subscription refresh and can mishandle AWG 3 structured parameters.
4. **Vendor the full Amnezia desktop/mobile application stack** — rejected as disproportionate. Reuse the narrow Gateway C ABI and implement only the AWG subscription path.

## Consequences

### Positive
- Users can paste the same Premium `vpn://` key accepted by the official Amnezia client.
- AWG 3 parameters and server-issued configuration fields can be retained as structured data instead of being lost in a lossy text conversion.
- Subscription refresh can preserve a last-known-good profile and rotate client credentials safely.

### Trade-offs and limitations
- Requires a reproducible build of the existing AWG `libwg-go.so` with the pinned `libagw v1.0.8` dependency for every supported ABI, plus JNI lifecycle/cancellation tests. The AWG Go toolchain is already pinned to Go 1.25; the separate Prizrak Go 1.22 build must remain unchanged.
- Requires a trustworthy source for Gateway endpoint/public-key configuration and an update/rotation policy.
- Subscription credentials add a second secret class to encrypted storage and require migration, deletion, backup, and logging tests.
- CAPTCHA or subscription-account challenges may require a separate user-facing flow; initial implementation must fail clearly rather than silently downgrade.
- Until the Gateway client and environment are integrated, `vpn://` Premium V2 keys must not be presented as importable/connected profiles.

## Implementation status (2026-12-30)

The first safe import stage is now present in KSZ:

- The AWG manager has a paste-from-clipboard dialog for Premium `vpn://` links.
- The decoder verifies Amnezia's fixed Premium signature (`000000ff`) and performs bounded zlib inflation. It separately validates the declared uncompressed length when it encounters the legacy qCompress envelope form; the Premium V2 signature itself is not a length prefix.
- The API key is stored separately from tunnel profiles in an Android Keystore AES-GCM `AtomicFile` under `noBackupFilesDir`; the store object redacts its `toString()`.
- The UI and event log show only service type, protocol, country, and storage status. The key is not logged, copied to diagnostics, or included in test fixtures.
- `scripts/patch-awg-premium-gateway.py` adds the pinned `libagw v1.0.8` pure-Go transport to the existing AmneziaWG Go 1.25 module and exposes a narrow JNI method through the existing `libwg-go.so`; no second Go runtime or standalone shared library is created.
- The bridge accepts only `v1/config`, checks the Premium AWG request shape, restricts the Gateway host to `gw.amnezia.org`, bounds request sizes/time, and fails closed if trusted Gateway environment values are absent. A generated-app contract test checks the JNI/Go wiring.
- The bridge is not yet called by the Android subscription UI. Gateway endpoint/public-key/S3 provisioning, request payload/key generation, response decoding, AWG profile conversion, and connect/refresh remain unimplemented. Pasting a subscription still does **not** create or start a tunnel.

Gateway transport uses the official [`amnezia-vpn/libagw` SDK](https://github.com/amnezia-vpn/libagw), a Qt-free Go port of the official GatewayController with encrypted request-envelope handling and proxy failover. Its `gateway` package is pure Go and returns decrypted JSON; subscription payload construction and response-to-AWG conversion remain host responsibilities. The pinned AmneziaWG Android userspace engine uses Go 1.25, so `libagw v1.0.8` (Go 1.23 minimum) is compatible. The separate Prizrak ABI remains on Go 1.22 and is not modified.

The preferred SDK integration point is the existing AWG Go runtime: upstream [AmneziaWG Android `api-android.go`](https://github.com/amnezia-vpn/amneziawg-android/blob/v3.1.20260814/tunnel/tools/libwg-go/api-android.go) is package `main` built as `c-shared`, and its JNI bridge is [`jni.c`](https://github.com/amnezia-vpn/amneziawg-android/blob/v3.1.20260814/tunnel/tools/libwg-go/jni.c). The [`libagw` README](https://github.com/amnezia-vpn/libagw/tree/v1.0.8) explicitly supports importing the pure-Go `gateway` package when a Go runtime already exists. This avoids duplicate Go runtimes in one process.

The official Amnezia client obtains the production endpoint and Gateway public key / S3 proxy storage values through its reviewed environment configuration. The production endpoint observed in the client source is `http://gw.amnezia.org:80/`; the public key and storage values are injected as build environment values, not committed constants. KSZ must establish an equivalent reviewed source and rotation policy before enabling requests. Do not copy the user's subscription key into CI or repository configuration.

## Verification and evidence

- Official import decoder: [Amnezia importController.cpp](https://github.com/amnezia-vpn/amnezia-client/blob/dev/client/core/controllers/selfhosted/importController.cpp).
- Official Premium V2 key envelope and signature: [Amnezia apiUtils.cpp](https://github.com/amnezia-vpn/amnezia-client/blob/dev/client/core/utils/api/apiUtils.cpp).
- Official Gateway request, AWG public-key generation, and response decoding: [Amnezia subscriptionController.cpp](https://github.com/amnezia-vpn/amnezia-client/blob/dev/client/core/controllers/api/subscriptionController.cpp).
- Official Gateway native transport: [Amnezia gatewayController.cpp](https://github.com/amnezia-vpn/amnezia-client/blob/dev/client/core/controllers/gatewayController.cpp).
- Official Android build recipe for `libagw`: [Amnezia libagw Conan recipe](https://github.com/amnezia-vpn/amnezia-client/blob/dev/recipes/libagw/conanfile.py).
- KSZ current AWG import and encrypted profile storage: [AmneziaWgActivity.kt](../../android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt), [SavedAmneziaProfilesStore.kt](../../android-adapter/src/main/kotlin/com/kotestrategyz/android/SavedAmneziaProfilesStore.kt), [VpnConfigParser.kt](../../core/src/main/kotlin/com/kotestrategyz/core/VpnConfigParser.kt).
- KSZ has a bounded, secret-redacting Premium AWG envelope decoder in [AmneziaVpnUriPayload.kt](../../core/src/main/kotlin/com/kotestrategyz/core/AmneziaVpnUriPayload.kt), with synthetic fixtures in [AmneziaVpnUriDecoderTest.kt](../../core/src/test/kotlin/com/kotestrategyz/core/AmneziaVpnUriDecoderTest.kt). The AWG manager accepts pasted `vpn://` text and stores the credential separately in [SavedAmneziaPremiumSubscriptionStore.kt](../../android-adapter/src/main/kotlin/com/kotestrategyz/android/SavedAmneziaPremiumSubscriptionStore.kt) using Android Keystore AES-GCM. The generated AWG source now receives a bounded `libagw` transport bridge through [patch-awg-premium-gateway.py](../../scripts/patch-awg-premium-gateway.py), but no Android call site or trusted Gateway environment is configured. This remains transport integration groundwork, not a connectable Premium AWG import. No user key is committed or included in test fixtures.

## Change history

- 2026-12-30 — Initial proposed decision after source-level audit of the Premium V2 `vpn://` envelope and official Gateway flow.
- 2026-12-30 — Added bounded paste UI and encrypted subscription storage; documented `libagw` version/toolchain and Gateway environment prerequisites.
- 2026-12-30 — Corrected the Premium V2 envelope contract against upstream `AMNEZIA_CONFIG_SIGNATURE`: `000000ff` is a fixed signature followed by zlib data, not a qCompress length header. Added a compatibility path that validates lengths only for legacy qCompress envelopes.
- 2026-12-30 — Selected the existing AmneziaWG `libwg-go.so` Go 1.25 runtime as the `libagw v1.0.8` integration point; ruled out a second Go shared library and the separate Prizrak process.
- 2026-12-30 — Added the `libagw` transport/JNI bridge patch to engine preparation. Corrected its target to the actual `tools/libwg-go` module root (where the upstream Android `api-android.go`, `jni.c`, and `go.mod` live). The bridge is fail-closed and not yet called by the app; environment provisioning, request construction, response decoding, and tunnel activation remain pending.
- 2026-12-30 — Corrected the Android UI navigation regression guard to match the expanded configuration manager (Premium `vpn://` action shifts saved profiles/whitelist/server builder to indices 2/3/4). This is test-contract alignment only; no Gateway runtime or tunnel behavior is claimed.
