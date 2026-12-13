# KSZ 44 — local strategy tester milestone

## Scope implemented

The portable Kotlin core now defines the deterministic decision boundary for a local,
per-service ByeDPI strategy tester:

- A result is end-to-end successful only when DNS, TCP, TLS and HTTP all pass in order.
- A skipped or failed stage is never promoted to success.
- Candidate lists are isolated by `ServiceId`; a YouTube result cannot validate Discord.
- The last-known-good profile is placed first for revalidation, not treated as a permanent guarantee.
- Untested candidates are tried before candidates with a prior failed result.
- Candidates remain excluded until their cooldown deadline.
- Previously successful candidates can be ordered by complete probe latency.
- Duplicate candidate IDs are removed deterministically.

## Safety boundary

This milestone is policy only. It does not execute network probes, edit ciadpi arguments,
persist results, change the selected engine profile, restart ByeDPI, touch AmneziaWG,
or take ownership of Android VPN/TUN. The Android adapter must supply stage evidence
from isolated test connections before this policy can be wired to a live tester.

The tester must not count DNS resolution alone, TCP connect alone, TLS handshake alone,
or a generic socket-open event as service success. The HTTP stage must validate an
expected service-specific response, not merely any HTTP status.

## Next implementation steps

1. Add Android probe adapters with explicit network binding and bounded connect/read timeouts.
2. Use service-specific, stable test endpoints and validate response semantics.
3. Persist only bounded, non-secret evidence (service, strategy ID, stage, outcome,
   latency, timestamp, cooldown); never persist payloads, cookies, credentials or full URLs
   containing user data.
4. Run probes in isolation from the active worker and never stop a working route to test a candidate.
5. Add Android integration tests for network changes, cancellation, timeout, and no
   cross-service result contamination.
6. Only after a complete end-to-end pass, offer the candidate as last-known-good.
   Automatic activation remains a separate, explicitly guarded milestone.

## Acceptance status

Portable policy and unit tests are implemented. Android socket probing, persistence,
UI, live strategy activation, device validation and QUIC policy are not implemented
by this milestone and must not be described as complete.
