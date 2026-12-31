# Rust / Kotlin MTProto Probe Wait Contract

Status: **proposed compatibility contract; not yet implemented end-to-end**

Scope: per-data-center background MTProto health-probe coalescing and waiter lifecycle. This contract does not move sockets, Telegram protocol work, route selection, or production traffic into Rust.

## Required invariants

1. **One owner per DC and flight.** The first caller creates the flight and owns the probe operation. Concurrent callers for that DC join the same flight. Different DCs remain independent.
2. **Waiter-local timeout.** A waiter's deadline ends only that caller's wait. It must not cancel the owner, remove the shared flight, or prevent other waiters from receiving the eventual result.
3. **Waiter-local cancellation.** Cancellation/interruption ends only the requesting wait. It must not cancel the owner or other waiters.
4. **Single terminal result.** Owner completion and external lifecycle invalidation race to publish one terminal result. Exactly one wins; a late completion cannot overwrite it.
5. **Invalidation is observable.** An underlay/generation change completes the active flight with a typed superseded result and wakes all current waiters.
6. **Owner abandonment is terminal.** If the owner exits without publishing a result, current waiters are woken with an owner-abandoned outcome. A later caller may create a replacement flight.
7. **Completed result has precedence.** When a waiter observes a terminal result, it returns that result even if cancellation is also requested or its deadline has just elapsed. Otherwise cancellation is checked before timeout.
8. **Monotonic deadlines.** Wait budgets use monotonic elapsed time, not wall-clock time.
9. **No implicit owner cancellation.** A waiter timing out or cancelling must never be interpreted as permission to stop the underlying probe.

## Terminal outcomes

| Outcome | Meaning | Shared flight effect |
|---|---|---|
| Completed(result) | Owner published probe result | Terminal; all waiters observe same result |
| Superseded(result) | Lifecycle/underlay invalidated this generation | Terminal; late owner completion rejected |
| OwnerAbandoned | Owner left while still pending | Terminal; next admission may replace |
| WaiterTimeout | This caller's deadline elapsed | No change to shared flight |
| WaiterCancelled | This caller was cancelled/interrupted | No change to shared flight |

WaiterTimeout and WaiterCancelled are local wait outcomes, not probe results and not shared flight states.

## Current implementation comparison

| Concern | Kotlin production path | Rust portable primitive |
|---|---|---|
| Per-DC coalescing | ConcurrentHashMap<Int, CompletableFuture<...>> | ProbeFlightRegistry keyed by DC |
| Owner completion | CompletableFuture.complete | owner ticket complete |
| Underlay invalidation | completes active futures with MTPROTO_DC_PROBE_SUPERSEDED_BY_UNDERLAY | complete_active |
| Late owner completion | future completion returns false after invalidation | ticket completion returns false |
| Owner abandonment | finally removes map entry; exceptional exit is converted to a result | owner ticket drop marks flight abandoned and wakes waiters |
| Wait timeout | waiter currently calls get(operationBudget + PROBE_WAITER_GRACE_MS) | explicit timeout passed to wait; shared helper exposes the same 10-second grace policy |
| Cancellation | blocking get responds to thread interruption; coroutine cancellation propagation is not established by this call alone | caller-owned atomic flag, polled at up to 10 ms intervals |
| Result precedence | CompletableFuture.get returns a completed result; interruption/timeout otherwise | terminal result checked before cancellation and timeout |

## Required compatibility work before JNI

- The 10-second waiter grace is now explicitly named in Kotlin and exposed as a matching Rust `probe_waiter_budget` helper. Callers must pass the derived waiter budget; the primitive still accepts an explicit duration.
- Make the caller cancellation boundary explicit in Kotlin. Verify whether the actual coroutine/job cancellation interrupts the blocking waiter; do not infer this from coroutine cancellation alone.
- Preserve the distinction between the **probe operation budget** (owner work) and the **waiter budget** (how long one caller waits). They are not interchangeable.
- Agree the typed terminal/result mapping for success, transport-stage failure, underlay supersession, and owner abandonment.
- Add parity tests for: timeout isolation, cancellation isolation, interruption/cancellation propagation, completion-vs-cancellation race, completion-vs-timeout race, invalidation-vs-owner race, and owner abandonment/replacement.
- Only after these pass should a versioned JNI ABI be designed. Kotlin remains the authoritative production implementation until then.

## Current evidence

- Rust Route Core CI passed on 9c95e254917a2f82bb3315bf8e6ed9c31e91eebf: [run 52993541286](https://github.com/kote51/KoteStrategyZ-Mobile/actions/runs/52993541286).
- The latest branch documentation commit is separate from that Rust CI run; the Android Engine workflow for that documentation commit was still running when last inspected.
- This document defines a review target; it does not claim Kotlin/Rust behavioral parity or production Rust integration.
