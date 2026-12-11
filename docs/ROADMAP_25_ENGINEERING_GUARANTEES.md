# Roadmap 25 — Engineering Guarantees and System-wide Quality

Status: cross-cutting engineering contract opened. These requirements apply to all KSZ workstreams and do not claim the guarantees are already implemented.

## 25.1 Architecture contracts and single ownership
- Document canonical Android service → AmneziaWG → TUN/native packet path → routing/DNS/MTProto → UI state flow.
- Define component interfaces, resource owner, startup/shutdown contract, cancellation, error propagation, and recovery.
- Use one authoritative owner for TUN descriptors, listeners, sockets, routes, workers, and persistent state.
- Use typed states STOPPED, STARTING, CONNECTED, DEGRADED, RECOVERING, FAILED; reject stale success state.
- Record architecture decisions for VPN ownership, packet flow, security boundaries, and persistence.

## 25.2 Verified routing and packet evidence
- Distinguish configured routes from observed packet routes.
- Verify DNS, resolver bootstrap, MTProto, and protected flows against the intended AWG path.
- Test IPv4 and IPv6 independently and during handover, tunnel loss, startup, and shutdown.
- Keep evidence privacy-safe; no payload capture or credential exposure.

## 25.3 Fault-injection and resilience laboratory
- Build reproducible controlled failure scenarios for DNS, UDP, TCP, TLS, WSS, MTProto, AWG, and TUN.
- Simulate loss, latency, jitter, partial responses, resets, handover, airplane mode, sleep/wake, process death, and permission revocation.
- Verify bounded retries, cooldowns, cancellation, and absence of restart storms.
- Store redacted traces and test configuration for regressions.

## 25.4 Protocol conformance and interoperability
- Maintain DNS/EDNS/TCP-fallback test vectors.
- Validate WSS upgrade and bidirectional frames, and MTProto protocol responses/nonces—not socket-open status.
- Reject malformed, truncated, oversized, and out-of-order data with bounded resources.
- Track supported upstream versions, Android versions, and ABIs.

## 25.5 Safe Mode and recoverability
- Start with experiments/nonessential extensions disabled while preserving diagnostics and recovery.
- Isolate optional failures; preserve last-known-good configuration.
- Provide confirmed rollback/reset without deleting unrelated user data.
- Prevent recovery loops and test interrupted updates, process death, and corrupt config.

## 25.6 Reproducible release engineering
- Tie each artifact to source commit, workflow, toolchain, signing identity, and dependency/SBOM evidence.
- Verify APK signature and certificate identity; publish SHA-256 for universal and ABI packages.
- Verify install/launch and exact commit before release claims.
- Keep signing secrets out of untrusted PR workflows.

## 25.7 Unified event timeline and evidence
- Standardize monotonic timestamps, component, severity, correlation ID, network generation, and reason codes.
- Correlate AWG/TUN/DNS/MTProto/handover/recovery without merging unrelated operations.
- Keep bounded crash-safe event history where platform constraints permit.
- Redact before persistence/export; distinguish observed, inferred, and unavailable evidence.

## 25.8 Regression prevention
- Add focused regression tests for confirmed bugs.
- Maintain known-issues register.
- Run relevant tests before and after shared-interface changes.
- Require acceptance criteria and completion evidence for each substantial item.
- Reopen items when later changes invalidate evidence.

## 25.9 System-wide acceptance principle
- Startup is not health; socket connection is not protocol success; configured route is not packet-route proof; green build is not real-world proof.
- Every component exposes observable result, failure reason, and testable acceptance condition.
- Insufficient evidence must be UNKNOWN/DEGRADED, not a fabricated positive state.

## Non-negotiable constraint
AmneziaWG remains the only Android VPN/TUN owner. No second VPN service, competing TUN, silent bypass, or weakening of existing protections.
