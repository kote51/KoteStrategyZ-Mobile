# Roadmap 24 — Priority and Delivery Gates

Status: delivery governance workstream opened. This section does not mark implementation complete.

## Dependency order
1. Stabilize the active integration and protect working release behavior.
2. Complete the single-owner AWG/TUN packet path.
3. Complete DNS interception, AWG-bound resolver transport, response reinjection, TCP fallback, and loop prevention.
4. Prove DNS/IP leak protection with packet captures on Wi-Fi and cellular, including startup, reconnect, failure, and handover.
5. Complete layered diagnostics and MTProto end-to-end recovery.
6. Complete lifecycle recovery, secure persistence, backup/restore, and bounded event history.
7. Complete live service routing and split routing only on the verified packet path.
8. Deliver Security Center and UX against actual state and a threat model.
9. Add measured intelligence, profiles, self-repair, update recovery, performance, and compatibility.
10. Validate full regression, Android 7+, ABI packaging, real devices, and network transitions.

## Release gates
- Required unit, integration, native, security, and regression tests pass.
- Android APK workflow succeeds on the exact intended commit.
- Artifact existence, checksum, signing identity, install, launch, and smoke test are verified.
- Network/security claims require device and packet-level evidence; green CI alone is insufficient.
- No critical failure is waived merely to produce a green workflow.
- PRs remain isolated and unmerged until explicit review/approval.

## Reporting
Every item is tracked as planned/in progress/verified. Record commit, PR, workflow, tests, device, network, and capture evidence. Unknown evidence remains UNKNOWN/DEGRADED.
