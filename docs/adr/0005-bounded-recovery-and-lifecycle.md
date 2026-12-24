# ADR-0005: Use bounded, generation-aware recovery for network services

- **Status:** Accepted
- **Date:** 2026-12-16
- **Owners:** KSZ maintainers
- **Related roadmap items:** 0 (AWG underlay handover), 1 (TUN integration), 7 (recovery), 27 (ADR adoption), 29 (loading/connectivity/error states)
- **Supersedes:** None
- **Superseded by:** None

## Context

KSZ coordinates Android VPN/TUN ownership, AmneziaWG, MTProto relay sessions, DNS/DoH workers, network validation, and dependent route activation. These components have asynchronous startup and shutdown boundaries. A service being started, a tunnel reporting UP, or a socket connecting is not sufficient proof that the end-to-end path is usable.

The existing architecture already requires the AmneziaWG backend to remain the single VPN/TUN owner. The controller performs transactional profile replacement and defers dependent MTProto route refresh until the candidate or rollback profile is verified. DNS workers have dedicated cancellation and shutdown ordering. Portable health/recovery policies and circuit-breaker behavior are useful foundations, but they do not prove that every live subsystem is coordinated by one recovery state machine.

Unbounded or overlapping retries can produce duplicate services, stale sessions, resource leaks, repeated reconnect storms, or a false CONNECTED state.

## Decision

1. **Use one serialized lifecycle coordinator per owned subsystem boundary.** Start, stop, handover, recovery, and profile replacement operations must be single-flight and idempotent. Do not start a competing VPN/TUN owner.
2. **Model operation phase separately from component health.** CONNECTING/VALIDATING/RECOVERING describes an operation; CONNECTED/DEGRADED/FAILED/DISCONNECTED describes observed health. A start request or tunnel UP event alone must not publish end-to-end CONNECTED.
3. **Make every asynchronous operation generation-aware.** A newer user action, network generation, tunnel lifecycle, or profile replacement supersedes older work. Cancel obsolete jobs where possible and reject late completions before they mutate state.
4. **Require staged readiness evidence.** For AWG-dependent routes, verify tunnel state, handshake/peer evidence, and a route-bound probe before committing dependent MTProto/DNS route state. A successful control-plane call is not a data-plane health check.
5. **Bound retries and apply backoff.** Retry budgets, exponential backoff with jitter, cooldowns, and circuit-breaker/open states must be explicit and observable. Reset a retry budget only after a defined successful recovery milestone, not merely after a socket is created.
6. **Respect user intent and terminal states.** A user-requested disconnect cancels automatic reconnect for that session until a new explicit connect request. A missing/unvalidated physical Network blocks operations that require it; do not spin retries against an unavailable underlay.
7. **Order shutdown before resource destruction.** Cancel worker contexts and listeners, stop accepting new work, join owned workers, invalidate route/session state, then close the TUN or underlying descriptors. Preserve final closed/up/route checks before injecting packets.
8. **Preserve last-known-good configuration transactionally.** Candidate configuration or catalog changes must not destroy the last-known-good state before validation. On failed replacement, restore or retain the prior verified state and report rollback outcome.
9. **Expose actionable, privacy-safe outcomes.** Emit bounded and deduplicated reason codes and operation identifiers. Do not log DNS names, full destination histories, credentials, keys, or raw packet payloads. Keep transient progress distinct from durable failure state.

## Alternatives considered

1. **Restart all services whenever any component fails** — Rejected. It violates clear ownership, disrupts healthy components, and can race asynchronous teardown.
2. **Retry continuously until a socket opens** — Rejected. It creates retry storms and can turn persistent network/policy failures into resource exhaustion.
3. **Treat VPN UP or TCP connect as fully connected** — Rejected. Neither proves peer handshake, DNS route, or application data-plane reachability.
4. **Let every component independently reconnect shared resources** — Rejected. Competing recovery loops can duplicate workers and overwrite newer state.
5. **Discard the previous config before testing a replacement** — Rejected. A transient failure can leave the user without a known-good configuration.

## Consequences

### Positive
- Recovery is bounded, observable, and safe against stale asynchronous work.
- Tunnel readiness and dependent service readiness are no longer conflated.
- Shutdown ordering protects TUN and packet-worker lifetimes.
- Last-known-good configuration remains available across failed updates.

### Trade-offs and limitations
- Recovery may take longer because it waits for validation and route-bound probes.
- Coordinators need explicit state machines, cancellation, generation tokens, retry budgets, and tests for races.
- Some failures should remain DEGRADED or FAILED rather than being hidden by automatic retries.
- The ADR does not imply that all services currently share a complete unified recovery coordinator.

## Verification and evidence

- `docs/TUN_AWG_PACKET_PATH_AUDIT.md` documents the single TUN owner and packet-loop shutdown boundaries.
- `docs/DNS_PACKET_PIPELINE_MILESTONE.md` documents dedicated cancellation for UDP DoH workers, TCP DNS proxy closure, worker joins, and final TUN write checks during shutdown.
- `docs/DNS_HEALTH_LEAK_POLICY_MILESTONE.md` documents bounded resolver-health transitions, cooldowns, and policy-gated fail-open/fail-closed behavior, while noting that the controller does not itself perform probes or enforce packets.
- `docs/COUNTRY_AWARE_SPLIT_ROUTING.md` records the need for route-bound sockets, stale-flow invalidation, and tested recovery after handover/tunnel loss.
- `docs/adr/0001-single-android-vpn-tun-owner.md` and `docs/adr/0002-separate-classification-from-route-enforcement.md` remain governing constraints.
- Required acceptance: fault injection for lost underlay, tunnel loss, failed handshake/probe, worker cancellation, stale completion, retry exhaustion, user disconnect, config rollback, and shutdown races; Android 9+ device tests must verify no duplicate TUN owner, no stale route reuse, and truthful health states. This ADR does not claim unified recovery is implemented.

## Change history

- 2026-12-16 — Accepted bounded, generation-aware recovery and lifecycle architecture. No runtime code was changed by this record.
