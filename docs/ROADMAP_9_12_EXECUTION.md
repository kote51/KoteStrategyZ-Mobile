# KSZ Roadmap 9–12 execution track

Status: **in progress**. This track is isolated from the MTProto/R8 control experiment in PR #7.

## Scope

This branch covers roadmap sections 9–12 as a staged engineering track. It does not bypass the prerequisite gates in sections 1–8 and does not claim that planned routing or DNS features are already active.

### 9. Service routing and transport extensions

- Audit the existing service classifier, per-service engine workers, and route publication path.
- Define deterministic precedence for user overrides, service rules, and safe fallback.
- Keep unknown/conflicting routes on the existing safe route; never silently send traffic outside AWG.
- Do not enable split routing, SOCKS5, HTTP CONNECT, or extra MTProxy transports until the real TUN path and DNS leak controls are verified.
- Keep third-party credentials isolated in Android Keystore-backed storage and redact them from logs/exports.

Acceptance: policy unit tests, route-conflict tests, verified engine readiness before route publication, and packet-level/device evidence before any live-routing claim.

### 10. UI and user controls

- Report actual VPN/TUN, DNS, MTProto transport, and recovery states from their owning components.
- Distinguish engine process alive, socket connected, and service end-to-end verified.
- Add clear Auto/manual controls only when they map to persisted policy and do not silently override user choices.
- Surface degraded/unavailable states and explain automatic switch/recovery reasons.

Acceptance: UI state tests and evidence that every displayed status is sourced from the relevant runtime state; no inferred green/connected status.

### 11. Validation, compatibility, and release gates

- Expand regression coverage for routing precedence, lifecycle, failover, and compatibility.
- Keep Android 7+ compatibility and ABI packaging checks.
- Require successful CI, artifact-to-commit verification, APK signature verification, and real-device/network checks before calling a build a release.
- Keep the MTProto/R8 experiment separate so this branch cannot contaminate its comparison.

Acceptance: all required CI jobs pass, APK artifacts match the source commit, signing/ABI checks pass, and device tests are recorded separately from CI.

### 12. Ordered execution

1. Audit current runtime and identify prerequisites still missing from sections 1–8.
2. Implement/test deterministic service-routing policy without enabling unverified live packet routing.
3. Wire only those UI statuses that can be sourced truthfully from runtime owners.
4. Add lifecycle and route regression gates.
5. Validate on Wi-Fi/mobile and a secondary Android device.
6. Investigate split routing and additional transports only after TUN/DNS/leak-protection prerequisites pass.

## Safety / scope constraints

- Do not change the known-good MTProto relay path in this branch.
- Do not merge PR #7 or the R8 optimization PR as part of this work.
- Do not create a second Android VPN/TUN owner.
- Do not claim live TUN interception, DNS leak prevention, split routing, or end-to-end service health from source-level tests alone.
- APKs produced by CI are engineering artifacts until runtime acceptance is complete.
