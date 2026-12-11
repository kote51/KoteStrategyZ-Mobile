# Roadmap 22 — Developer and Experimental Lab

Status: implementation workstream opened. Scope contract only; no experimental feature is enabled by this document.

## Implementation scope
1. Add an explicitly opt-in Advanced/Experimental mode, off by default.
2. Keep stable settings and experimental settings in separate namespaces and models.
3. Every experiment must declare identifier, version, required capabilities, supported Android/API/ABI range, risk, known limitations, and rollback action.
4. Gate activation on capability and dependency checks; never expose an unsupported toggle as if it were usable.
5. Record structured, redacted experiment events; do not log config secrets, DNS payloads, credentials, or raw exception text.
6. Add bounded failure thresholds and automatic disable/rollback only when the last-known-good stable configuration can be preserved.
7. Isolate experimental workers and state from the primary AWG/TUN and MTProto connection path.

## Architecture constraints
- AmneziaWG remains the sole Android VPN/TUN owner.
- No second VpnService, competing TUN, or silent direct-network fallback.
- Experiments cannot mutate stable configuration in place; use staged configuration and explicit promotion.
- User override remains authoritative; automatic rollback must explain what changed.

## Acceptance gates
- Experiments are disabled after clean install and after app update unless user explicitly re-enables them.
- Tests cover unsupported capability, invalid configuration, repeated failure, rollback, app restart, and network handover.
- A failing experiment cannot stop or reconfigure unrelated stable engines.
- Every experimental control shows risk, compatibility, and rollback behavior before activation.
