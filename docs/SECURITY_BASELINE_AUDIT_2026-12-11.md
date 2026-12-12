# Security baseline audit — roadmap 14

Audit date: 2026-12-11  
Audited revision: `main` at `f884f2628f3ac9b5ebdbc5722e85f01d7493c05a`  
Scope: repository-owned Kotlin sources and GitHub Actions workflows that were directly inspected. This is an initial source review, not a complete penetration test or Android APK audit.

## Confirmed protections in inspected source

| Area | Evidence | What is established | Remaining limitation |
|---|---|---|---|
| Saved AmneziaWG profile | `android-adapter/.../SavedAmneziaConfigStore.kt` | AES-GCM encryption; key held by Android Keystore; randomized IV; bounded plaintext size; synchronous preference commit. | Decryption/key failure currently removes the encrypted profile and display name before returning an error. Recovery/data-preservation behavior needs redesign and tests. |
| MTProto shared secret | `android-adapter/.../MtProtoSecretStore.kt` | AES-GCM with Android Keystore; encrypted preference value; validates the expected 128-bit hex format; migrates legacy plaintext preference. | On decryption failure it logs a warning, removes the ciphertext, deletes the key, and generates/migrates a new secret. This can silently rotate a locally configured proxy identity; preserve evidence and require explicit recovery/rotation policy. |
| Event journal | `android-adapter/.../KszEventLog.kt` | Allow-listed metadata keys; bounded journal (128 KiB cap / 96 KiB retained tail); synchronized file access; atomic latest-report write; basic credential/token and private IPv4 redaction in scalar values. | `writeLatestReport` accepts and writes caller-provided text without sanitizing it in this API. The IPv4 redaction does not cover private IPv6, link-local IPv6, MAC addresses, or every identifier class. Call sites and export paths still need auditing. |
| DoH transport | `android-adapter/.../DnsOverHttpsTransport.kt` | Requires HTTPS and port 443; numeric bootstrap IPs; binds socket to supplied Android Network; TLS hostname identification; bounded timeouts and HTTP/DNS response sizes; rejects mismatched DNS transaction ID/response bit. | This transport is a primitive, not proof of TUN interception, AWG route enforcement, or DNS leak protection. Those remain separate acceptance gates. |
| AWG-bound DoH wrapper | `android-adapter/.../AwgBoundDohTransport.kt` | Uses supplied Android Network; requires HTTPS; disables redirects; bounds request/response size and timeouts. | Does not perform the same explicit DNS transaction-ID/QR validation as the other DoH implementation. It is documented in source as not yet activated from DNS interception. |
| Android engine CI | `.github/workflows/android-engine-apk.yml` | Workflow declares `permissions: contents: read`; performs core/native regression checks; release signing is conditional on configured secrets. | It is also triggered by pull requests and its signing step reads repository secrets for same-repository PRs. Review trust boundaries and ensure untrusted PR code cannot access signing material. Third-party actions are referenced by mutable version tags rather than immutable commit SHAs. |
| Signed release workflow | `.github/workflows/android-release.yml` | Release signing is tag/dispatch based; writes repository contents only for release publication. | Uses third-party actions by version tags; signing identity verification, artifact signature verification, SBOM and dependency vulnerability gates are not established by the inspected workflow alone. |

## Findings to address

### SEC-01 — Preserve encrypted configuration after Keystore/decryption failure
- Severity: High (availability / user-data preservation; not evidence of plaintext disclosure).
- Evidence: `SavedAmneziaConfigStore.load()` removes `encrypted_config` and `display_name` in its catch path, then throws.
- Risk: a transient Keystore error, key invalidation, or incompatible state can destroy the only saved copy before the user can export or recover it.
- Required change: retain the ciphertext; report a typed recovery error; distinguish missing key, authentication failure, malformed blob and unsupported state; require explicit user action before destructive reset.
- Tests: valid round-trip; tampered ciphertext; missing/invalidated key; failed read does not mutate stored ciphertext; explicit clear still works.

### SEC-02 — Avoid implicit MTProto secret rotation after decrypt failure
- Severity: High (configuration continuity / identity change).
- Evidence: `MtProtoSecretStore.loadOrCreate()` deletes the encrypted preference and Keystore alias after decrypt failure, then creates or migrates a secret.
- Risk: a user-visible proxy secret may change without a deliberate rotation, invalidating the previously configured Telegram proxy.
- Required change: surface a typed unrecoverable-secret state and preserve the encrypted value for diagnosis/recovery; perform rotation only through an explicit user-approved action.
- Tests: corrupt ciphertext and missing key do not auto-rotate; legacy migration remains correct; explicit rotation is tested separately.

### SEC-03 — Make diagnostic report redaction an enforced boundary
- Severity: Medium (privacy).
- Evidence: `KszEventLog.writeLatestReport()` writes caller-provided report text as-is; scalar `safeToken()` currently redacts a subset of credential forms and private IPv4.
- Risk: a future caller/export path can persist sensitive fields or local network identifiers despite the event journal's scalar filtering.
- Required change: introduce a structured report model with allow-listed fields and centralized redaction before persistence/export; add cases for IPv6 local/link-local, MAC and credential variants. Avoid logging raw exception messages or full URLs with query values.
- Tests: adversarial report fixtures prove secrets and identifiers are removed before write and export.

### SEC-04 — Harden CI trust boundaries and supply-chain pinning
- Severity: High for signing-key exposure if untrusted same-repository PRs can run modified workflow/code with signing secrets; otherwise Medium supply-chain hardening.
- Evidence: `.github/workflows/android-engine-apk.yml` runs on `pull_request` and its signing step consumes repository secrets; actions use mutable tags such as `@v4` / `@v5`.
- Required change: make PR validation explicitly secretless; move signing to a protected tag/release workflow or protected environment with approval; pin third-party actions to reviewed full commit SHAs; add dependency/SBOM and secret scanning gates.
- Tests: workflow policy check asserts PR jobs do not receive signing secrets and release signing is gated.

## Important audit gaps (not yet verified)

- The Android application manifest and Gradle configuration live in the nested engine project/submodule and were not part of the repository-owned source tree returned by this audit. Permissions, exported components, cleartext policy, backup flags, deep links, minSdk/targetSdk, R8 rules and network security configuration remain unverified here.
- All call sites of diagnostic report writing/export and all config import parsers still require review.
- TLS behavior and certificate validation require runtime tests; source inspection alone does not establish correct behavior on supported Android versions.
- Native engine binary provenance, hashes, dependency licenses and update integrity need a separate inventory.
- No APK, device or dynamic security test was performed for this baseline.

## Next implementation sequence

1. Fix SEC-01 and SEC-02 with data-preserving failure semantics and regression tests.
2. Centralize diagnostic redaction and cover report/export call sites (SEC-03).
3. Separate PR validation from signing, then pin actions and add supply-chain gates (SEC-04).
4. Complete the manifest/permission/component audit once the nested engine source is available.
5. Only then mark corresponding roadmap sub-items `[~]` or `[x]`, with CI and device evidence as required.

No roadmap checkbox is marked complete by this audit.


## Implementation progress on `feature/roadmap-13-20`

The following mitigations have now been committed after the baseline review:

- SEC-01: `SavedAmneziaConfigStore.load()` no longer deletes the encrypted AWG profile or display name when decryption fails. The error is surfaced and the stored ciphertext is preserved.
- SEC-02: `MtProtoSecretStore.loadOrCreate()` no longer deletes the encrypted secret/key or silently generates a replacement after decryption failure. Recovery/rotation must be explicit.
- SEC-04 (partial): the Android APK workflow skips release signing on `pull_request` events, so PR jobs do not receive the repository signing secrets.
- Added `scripts/test_keystore_failure_preservation.py` as a source-level CI regression guard for the two preservation rules.

Commits: `1549ba1`, `5243e1e`, `6cb625b`, `7de1ac1`, `ec2bf63`.

These are mitigations, not full completion of the findings. Runtime Android Keystore tests, CI action SHA pinning, SBOM/dependency scanning, full manifest/component audit, and diagnostic export redaction remain open. The current CI runs must pass before this slice is considered validated.
