# Roadmap 23 — Network Radar, KSZ Adaptive Core, Connection Health Score

Status: implementation workstream opened. This contract prohibits visual-only or inferred success indicators.

## Network Radar
- Visualize only measured/verified components: device, existing AWG tunnel, resolver, selected transport, and service probes.
- Each edge/state carries evidence and timestamp; unavailable or inferred links must be visibly labelled.
- Show latency and failure stage only when a real measurement exists.
- Keep the view useful without animation and accessible in reduced-motion mode.

## KSZ Adaptive Core
- Introduce an orchestration boundary for resolver selection, transport choice, network profiles, and recovery.
- Consume typed component states and evidence; emit explainable decisions with reason codes.
- Use bounded retries, cooldowns, cancellation, and explicit manual override.
- Roll out incrementally; do not activate orchestration over incomplete DNS or routing paths.
- Integrate with the existing AWG/TUN owner; never create a second VPN or bypass.

## Connection Health Score
- Derive an explainable indicator only from measured DNS, TCP/TLS/WSS, MTProto end-to-end, latency, packet loss where available, and stability.
- Show contributing factors, unavailable measurements, sample window, and timestamp.
- Unknown evidence yields UNKNOWN/DEGRADED, never a fabricated green score.
- A green score is not proof of access to YouTube, Discord, Telegram, or any other service.

## Acceptance gates
- Deterministic unit tests for state aggregation, missing/stale evidence, conflicting signals, and score explanations.
- Integration tests verify that UI and orchestration consume observed state, not desired settings.
- No route is displayed as verified without route evidence.
- No automatic decision can exceed its declared retry/timeout budget.
