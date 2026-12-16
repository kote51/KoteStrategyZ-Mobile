# KSZ Loading, Connectivity, and Error States

## Purpose

Define consistent, plain-language UI states for asynchronous work and connectivity failures across KSZ. This is the product/implementation specification and acceptance contract. The shared portable state model is implemented, and Network Lab now has an initial Android integration for loading, offline/error, stale-report preservation, and stale-callback rejection; other screens and full acceptance remain open.

## Core principles

- Never leave an operation looking active after it has timed out, been cancelled, or failed.
- Never present a network failure as a generic application failure when the cause is known.
- Never infer that the whole VPN is disconnected merely because the device has no internet access.
- Keep the status of each subsystem independent: Android physical network, AWG tunnel, TUN engine, DNS/DoH, MTProto relay, catalog/update service, and remote release lookup.
- Show the last known successful data only with its age and an explicit stale/offline label.
- Do not claim success until the operation's real acceptance condition has been observed.

## Shared state model

Every asynchronous UI operation should map to one explicit state:

| State | User-facing meaning | UI behavior |
|---|---|---|
| `IDLE` | Ready; no operation running | Normal control |
| `LOADING` | Working now | Spinner/progress plus a short action label |
| `RETRYING` | Recovering after a failed attempt | Show retry state and attempt count where useful |
| `SUCCESS` | Operation completed and verified | Show result and completion time |
| `OFFLINE` | No usable network for this operation | Explain that internet/network is unavailable; offer retry |
| `SERVICE_UNAVAILABLE` | Network exists, but remote service cannot be reached | Name the affected service when safe; distinguish from device offline |
| `TIMEOUT` | Operation exceeded its deadline | Explain which stage timed out; offer retry |
| `ERROR` | Operation failed for a known or classified reason | Plain-language reason and safe next action |
| `CANCELLED` | User or lifecycle cancelled the operation | Return to a neutral state; do not show as an error |
| `STALE` | Last successful result is being shown but could not be refreshed | Keep the result visible with “last updated” time and stale label |
| `UNKNOWN` | Evidence is insufficient to determine health | Say status is unknown; never turn unknown into green/connected |

A component may additionally expose an operational health state such as `CONNECTED`, `CONNECTING`, `DISCONNECTED`, `DEGRADED`, or `UNKNOWN`. Do not overload operation state and component health into one boolean.

## User-facing copy and actions

- Loading: use a concrete verb, e.g. “Checking connection…”, “Loading server list…”, “Verifying configuration…”. Avoid an indefinite generic “Please wait”.
- Offline: “No internet connection. Your saved settings are still available.” Offer “Try again” only when retry is safe.
- Service unavailable: “The update server is not responding. Check again later.” Do not say the device is offline if Android reports a usable network.
- Timeout: name the stage, e.g. DNS lookup, TCP connection, TLS handshake, server response, or configuration download. Show diagnostics only when useful.
- Error: explain what failed without exposing raw stack traces, credentials, proxy keys, private URLs, or sensitive network identifiers.
- Retry: preserve user input and last-known-good configuration. Prevent duplicate concurrent submissions and retry storms; use bounded backoff for automatic retries.
- Stale data: keep useful cached content where safe, but visibly show that it may be out of date and when it was last refreshed.
- Empty state: distinguish “nothing configured yet” from “failed to load” and “not connected”.

Every actionable error should have one primary safe action (Retry, Open diagnostics, Reconnect, or Review settings) and optionally a secondary Help action. Do not show a Retry button for non-retryable validation or integrity failures.

## Component-specific behavior

- **AWG/VPN:** distinguish starting, connected, reconnecting, disconnected by user, permission required, underlay unavailable, and failed. Internet reachability and tunnel state are separate facts.
- **Physical network:** distinguish no validated Wi-Fi/mobile underlay from a connected underlay with no internet validation.
- **DNS/DoH:** expose provider selection/probing, active provider, timeout/failover, and unavailable resolver as separate states. A DNS failure must not be reported when DNS succeeded and TCP/TLS failed later.
- **MTProto:** show stage-specific failures (DNS, TCP, TLS, WebSocket upgrade, MTProto handshake, relay exchange); socket-open alone is not success.
- **Catalog/whitelist updates:** distinguish checking, downloading, validating, applying, rolled back, offline, failed, and already up to date. Preserve the last-known-good snapshot on failure.
- **Version updates:** use the dedicated state machine in `docs/UPDATE_HISTORY_AND_RESULTS.md`; do not merge APK installation outcomes into catalog update statuses.
- **Diagnostics:** show unavailable measurements as “not measured” or “unknown”, not zero latency or success.

## Lifecycle, accessibility, and privacy

- Cancel or resume work deterministically across screen recreation, process death, and network handover. A stale callback from an older network generation must not overwrite a newer state.
- Give every operation a bounded deadline; long-running operations need progress or a clear timeout.
- Announce meaningful state changes to accessibility services; do not rely on color, animation, or icons alone.
- Respect reduced-motion / low-memory settings: status meaning must remain clear without animation.
- Keep error text concise and localized. Technical reason codes belong in diagnostics, not as the only user-facing explanation.
- Persist only the minimum useful operation result. Never persist secrets or raw response bodies in UI state.

## Acceptance criteria

1. Every async screen/control has explicit loading, success, offline, timeout, service-unavailable, error, cancelled, and empty/stale behavior as applicable.
2. Offline, remote-service outage, timeout, invalid input, integrity failure, and user cancellation are distinguishable in tests and UI.
3. No spinner or progress state can remain indefinitely after operation completion, cancellation, timeout, or process recreation.
4. Repeated taps cannot create duplicate operations; automatic retries are bounded and use backoff.
5. Cached content is labeled stale when refresh fails; last-known-good configuration is not discarded by a transient network failure.
6. AWG, physical network, DNS/DoH, MTProto, and app update statuses are independently represented; no false global “disconnected” or “connected” claim.
7. Accessibility labels and reduced-motion behavior communicate the same state as the visual UI.
8. Error presentation and diagnostic export contain no credentials, keys, tokens, signed URLs, or raw sensitive payloads.
9. Unit tests cover state transitions, cancellation, timeouts, retry limits, stale callbacks/network generations, and state restoration.
10. Android UI/integration tests cover offline startup, connection loss during loading, service outage while device remains online, recovery, and Android 9+ behavior.
11. Real-device tests cover Wi-Fi/mobile handover and verify that UI state matches observed component state rather than internet reachability alone.
