# Independent service health policy

Added a portable, deterministic health-state policy for per-service end-to-end probes.

- YouTube, Discord and Telegram maintain separate health states.
- Two consecutive failed probes mark a service degraded by default.
- Two consecutive successful probes are required to recover it.
- A result older than the last accepted probe timestamp is ignored.
- Probe latency and diagnostic detail are retained in the state.

This is a policy model only. No live probes are sent yet, no service is automatically restarted based on this state, and the UI does not display these results. The Android integration must define safe service-specific endpoints, timeouts, network binding, privacy-conscious local logging, and rate limits. A generic ping or DNS lookup must not be treated as proof that a service itself works.
