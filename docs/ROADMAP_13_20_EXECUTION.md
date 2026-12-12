# Roadmap 13–20 execution plan

Branch: `feature/roadmap-13-20`  
Base: `main`  
Status: active implementation branch; no changes are merged into main.

## Scope

This branch tracks roadmap sections 13–20 as one coordinated workstream:

- 13 — KSZ visual identity, Cyber Cat, dashboard and UX.
- 14 — Security Center: integrity, TLS, permissions, secure storage, redaction, dependency/supply-chain checks, privacy and security events.
- 15 — Smart Network Intelligence: evidence-based, explainable DNS/transport/recovery decisions.
- 16 — Network Profiles: Home Wi-Fi, Mobile, Public Wi-Fi and Custom.
- 17 — Self-Diagnostics and Repair: verified health checks and bounded, safe repair.
- 18 — Update and Recovery Center: component compatibility, verified updates, backup and recovery.
- 19 — Performance Lab: bounded measurements of CPU, memory, battery, latency, throughput and thermal pressure.
- 20 — Compatibility and Device Intelligence: Android 7+, ABI and vendor/device lifecycle coverage.

## Execution rules

1. Keep this work isolated from the active 9–12 and R8 experiment branches. Do not merge either branch as part of this work.
2. Do not change the known-good MTProto path or VPN/TUN ownership without a focused regression test and evidence. KSZ continues to use its existing AmneziaWG VPN/TUN path; no second independent VPN service is allowed.
3. Implement small, reviewable slices. Each slice must include acceptance criteria, focused tests, CI evidence and, where required, real-device/network verification.
4. Do not mark roadmap items complete based only on compilation or unit tests. Security, routing, privacy, lifecycle and end-to-end claims require evidence appropriate to the claim.
5. Keep UI status truthful: configured, started, socket-connected and end-to-end verified are distinct states. Unknown evidence must remain UNKNOWN/DEGRADED, never green by assumption.
6. Keep telemetry and network-learning local by default. Redact secrets and minimize identifiers in logs and exports.
7. Require explicit user confirmation before disruptive repair, data reset, update/rollback, or changes that affect active connectivity.
8. Do not publish or send an APK unless explicitly requested. Do not merge this branch or its PR without explicit approval.

## Dependency-aware implementation order

### Slice A — Security baseline (section 14)
- Inventory app permissions, exported components, deep links, local listeners/ports, TLS validation, secret storage, configuration import/export, logging/redaction, bundled native binaries and dependency versions.
- Record findings with file/path evidence, severity, exploitability/impact, remediation and regression-test proposal.
- Add automated checks only where they verify real properties; avoid brittle text-only checks that can pass while behavior is unsafe.
- Fix critical/high-confidence issues in isolated commits before building new automation.

### Slice B — Shared state and decision contracts (sections 15–17)
- Define typed, evidence-bearing component/network health inputs and explicit UNKNOWN/DEGRADED states.
- Define explainable decision records, bounded retry/cooldown contracts and manual override precedence.
- Define network profile identity and transition contracts without collecting passwords or unnecessary network identifiers.
- Define self-check and repair action contracts; require confirmation for disruptive actions and preserve last-known-good settings.

### Slice C — Update, recovery and compatibility (sections 18, 20)
- Inventory app/native/bundled component versioning and compatibility constraints.
- Define integrity verification and backup/recovery behavior within Android package-signing/install restrictions.
- Build an Android/API/ABI/device test matrix; do not infer compatibility from device detection alone.

### Slice D — Performance evidence (section 19)
- Establish repeatable, low-overhead baseline measurements and documented test conditions.
- Keep measurements local and avoid continuous high-cost benchmarking in normal operation.

### Slice E — Visual system and UX (section 13)
- Establish KSZ Cyber Core design tokens, state semantics, icon/mascot direction and dashboard information hierarchy.
- Tie every visual state to verified app/network evidence; do not use decorative animation as a substitute for diagnostics.
- Deliver design changes incrementally after the underlying state contracts are defined.

## Initial acceptance gates

- Security inventory has concrete source paths and distinguishes verified protections from assumptions and unknowns.
- No secrets, credentials, tokens or private configuration values are added to logs, reports, screenshots or test fixtures.
- New decision/repair/update actions have bounded behavior, explicit failure states and tests.
- No regression to existing AWG, MTProto, ByeDPI or current settings flows.
- Each completed sub-item is recorded in `ROADMAP.md` with PR/commit, CI/test evidence and device evidence when applicable.

## Current state

This file establishes the isolated workstream and implementation order. It does not claim any section 13–20 feature is implemented or verified. All roadmap checkboxes remain governed by the acceptance rules in `ROADMAP.md`.
