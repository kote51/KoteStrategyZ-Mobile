# GeoIP/GeoSite native snapshot wire format

Status: native Go decoder and atomic snapshot replacement are implemented and covered by Go tests. Android serialization, JNI transport, production signature verification, and live catalog delivery are not yet wired.

## Envelope (version 1)

The native decoder accepts one UTF-8 JSON object with these fields:

    {
      "version": 1,
      "sha256": "<lowercase SHA-256 hex of exact UTF-8 payload bytes>",
      "payload": {
        "revision": "catalog-revision",
        "geo_ip": [
          { "cidr": "203.0.113.0/24", "country": "RU", "priority": 10 }
        ],
        "geo_site": [
          { "tag": "video", "domain": "youtube.com", "match_type": "FULL", "priority": 5 }
        ],
        "route_policy": {
          "direct_countries": { "RU": true },
          "country_overrides": {},
          "geosite_overrides": {},
          "service_overrides": {},
          "unknown_route": "AMNEZIA_WG"
        }
      }
    }

The digest is calculated over the exact UTF-8 bytes of the payload JSON value, excluding the envelope and digest field. The producer must serialize the payload once, hash those exact bytes, and embed the same bytes as the payload value. Re-serializing or changing whitespace after hashing invalidates the digest.

## Validation and publication

- Wire version must equal 1; total envelope and payload are bounded to 16 MiB.
- Unknown JSON fields are rejected.
- Revision must be non-empty and at most 128 characters.
- GeoIP and GeoSite lists are each bounded to 500,000 entries.
- CIDRs, country codes, GeoSite match types/tags/domains/regexes, route names, and policy map limits are validated by the native classifier.
- The complete candidate catalog and policy are built in an isolated classifier. The active GeoIP trie, GeoSite rules, and route policy are swapped together under one lock only after all validation succeeds.
- Invalid data leaves the previous active snapshot untouched.

## Security boundary

SHA-256 detects accidental corruption and mismatched payload bytes; it does not authenticate a catalog publisher. The Android updater must verify a trusted signature and source/license metadata before invoking the native update API. A digest supplied alongside attacker-controlled data is not a signature.

The current implementation is a Go-side parser and atomic snapshot primitive only. It is not yet exposed through JNI, called by Android, populated from downloaded production GeoIP/GeoSite datasets, or used to enable physical-network DIRECT forwarding. The existing packet path remains fail-closed through AmneziaWG.


## Android/JNI transport boundary

The pinned AmneziaWG Android build now generates a narrow live-snapshot entry point through `GoBackend` → JNI → the existing Go tunnel handle → the active `device.Device` classifier. It does not create another tunnel or restart the active one. The Go handle map is read-locked while the replacement runs, so a concurrent handle close cannot invalidate the selected device during the call.

The Java boundary rejects empty snapshots, snapshots larger than 16 MiB, and non-ASCII Java strings. This is intentional: JNI `GetStringUTFChars` uses modified UTF-8. The Android serializer must emit ASCII JSON and encode any non-ASCII JSON characters as `\uXXXX` escapes. The Go decoder continues to enforce the version, exact payload digest, strict fields, size limits, and atomic publication.

**Security gate remains closed:** SHA-256 is an integrity check, not publisher authentication. The Android application must verify a trusted publisher signature over the canonical signed catalog before calling `GoBackend.replaceLiveCatalogSnapshot`. The current controller does not yet invoke this API, and no catalog download, signature trust store, expiry policy, or rollback protection is claimed complete. Route decisions remain observational and applied traffic continues through AWG.

## Detached publisher signature (Android/core verification primitive)

The core module now provides `GeoCatalogSignatureVerifier`. It verifies a detached
RSA PKCS#1 v1.5 / SHA-256 signature over the exact payload bytes, with domain
separation:

    ASCII("KSZ-GEO-CATALOG-V1\\n") || payload_bytes

The detached signature is capped at 16 KiB and the payload at 16 MiB. A missing
trusted key, malformed signature, oversized input, or verification exception
fails closed. Unit tests cover a valid publisher signature, payload tampering,
a signature from a different key, missing trust, and oversized payloads.



## Android encrypted snapshot storage

`AndroidGeoCatalogSnapshotStore` implements the portable store contract with an
AES-256-GCM key held by Android Keystore, authenticated format/version metadata,
bounded binary decoding, and `AtomicFile` replacement under `noBackupFilesDir`.
The original signed payload and detached signature are retained byte-for-byte.
A missing file is an empty store; authentication, format, or decryption failures
are surfaced as storage errors and are not silently treated as an empty catalog.
`GeoCatalogRuntime` constructs the repository with the APK-packaged trust anchor
and this encrypted store. The Android workflow runs a static source-contract test
for these properties.

The Android adapter is currently a source layer outside the root Gradle
`:core` module, and the engine APK workflow compiles the upstream engine rather
than this adapter source tree. Thus the storage implementation has a static
contract check but is not yet demonstrated as Android-compiled or device-tested.
The runtime factory is not yet called by a download/update coordinator or
`AmneziaWgController`; no live catalog is sent to JNI. Transport, publisher key
provisioning, expiry/rotation policy, and end-to-end device verification remain
open.

## Signature-first portable repository

The portable core now includes `GeoCatalogRepository`. It authenticates the exact
payload bytes before parsing, validates GeoIP/GeoSite records and route-policy
fields, rejects unknown service identifiers and non-AWG unknown-destination
defaults, and rejects duplicate or lower catalog revisions. Persisted snapshots
are re-verified before they can be returned as current or used for rollback
comparisons. The store contract requires one atomic durable replacement; a
failed write leaves the prior snapshot untouched.

Repository tests cover valid installation, payload tampering, malformed signed
JSON, same/older revision rollback, failed persistence, corrupted stored state,
missing trust, and typed service-override application.

This is still a portable core pipeline, not a production updater. An Android
implementation of `GeoCatalogSnapshotStore`, authenticated download transport,
publisher-key provisioning/rotation, expiry policy, and controller-to-JNI
handoff remain outstanding. No production signing key or signed dataset is
available in the repository. The native classifier therefore remains inactive
for live traffic, and physical-network DIRECT forwarding remains disabled.

**This is a verification primitive, not production trust provisioning.** The
caller must supply a public key pinned in the installed application (or obtained
through an independently authenticated key-rotation mechanism). A public key
included in the downloaded catalog or supplied by the same untrusted server
must never be passed as trusted. No production publisher key has been provided
or pinned yet, so the Android controller does not call this verifier and the
native catalog update path remains disabled.

