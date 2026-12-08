# Flow routing milestone

## Portable core

`FlowRouteRegistry` now provides a stable service decision per flow key:
- First hostname observation classifies the flow.
- Later observations do not switch an established flow to another service.
- Entries expire after a configurable TTL (default: 120 seconds).
- Unknown hosts remain unclassified so the VPN adapter can use a safe default.
- Explicit removal and full reset are supported.
- Unit tests cover affinity, expiry, unknown hosts, and removal.

## Critical native-engine constraint

The current ByeDPIAndroid JNI bridge is not safe to instantiate once per service.
Its native implementation mutates process-global `params`, `default_params`,
`NOT_EXIT`, and the shared event-loop state. Creating three Kotlin proxy objects
does not create three isolated native engines. Doing so would cause profiles to
overwrite one another and could corrupt or stop unrelated service traffic.

The next implementation step is therefore a native data-plane refactor, not
simply creating more `ByeDpiProxy` instances. Options to evaluate:

1. Refactor ByeDPI native state into an explicit per-instance context and pass
   that context through socket creation, packet processing, and event-loop calls.
2. Run isolated engine workers with distinct process-level state and local
   SOCKS listeners, then dispatch flows to the corresponding worker.

The first option is preferred if it can be done without breaking upstream
behavior. The second may be easier to isolate but needs careful Android process,
VPN, lifecycle, and resource management.

Before enabling service-specific routing, implement and test:
- DNS parsing and bounded TLS ClientHello SNI extraction in the TUN data path.
- TCP flow tracking and UDP/QUIC flow tracking.
- Safe handling of encrypted DNS, ECH, missing SNI, raw-IP Telegram endpoints,
  and hostname changes.
- Independent worker lifecycle and rollback.
- Fallback to the existing single engine policy for unclassified traffic.

The classifier and registry are compiled portable policy components. They do
not yet receive live TUN packets and do not claim to route live traffic.
