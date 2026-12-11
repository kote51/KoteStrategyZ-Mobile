# Bounded connection recovery

## Portable policy

The platform-independent `ConnectionRecoveryPolicy` computes bounded retry decisions:
- Exponential backoff: 1s, 2s, 4s, 8s, 16s by default, capped at 30s.
- Five retries before safe mode; no infinite reconnect loop.
- A healthy stability window is required before failure history is reset.
- The policy does not change VPN/APN settings.

## Android service-engine integration

The isolated ByeDPI service host now consumes the policy:
- Unexpected worker exit schedules a bounded restart and records `engine_recovery_scheduled` and `engine_recovery_attempt`.
- A worker that runs for at least 60 seconds resets the consecutive-failure history before a later retry.
- Invalid native arguments (`-1001`) are treated as deterministic and are not retried.
- After the retry budget is exhausted, the host records `engine_recovery_exhausted`, reports `ENGINE_RECOVERY_EXHAUSTED`, and stops instead of looping.
- Explicit user stop and profile replacement cancel pending recovery.
- The manager treats `ENGINE_RECOVERING` as transient and waits up to 45 seconds for the worker to become ready and pass the existing service probe.

## Remaining scope

This closes the worker-process restart gap only. It does not yet guarantee recovery from Android process death, VPN/TUN descriptor loss, device reboot, or an underlying network handover. Those require lifecycle-persistent configuration and a separate VPN transport recovery controller. Device-level validation is still required.
