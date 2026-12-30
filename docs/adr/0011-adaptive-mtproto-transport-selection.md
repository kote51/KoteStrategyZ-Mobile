# ADR-0011: Make MTProto transport selection adaptive, endpoint-aware, and sequential

- **Status:** Accepted
- **Date:** 2026-12-21
- **Owners:** KSZ maintainers
- **Related roadmap items:** MTProto Native TCP, WSS reliability, endpoint health, adaptive timeouts, DC route catalog, automatic transport selection
- **Supersedes:** None
- **Superseded by:** None

## Context

The current KSZ relay already contains Native MTProto TCP, TLS WebSocket (WSS), an optional user-configured classic MTProxy, a per-DC circuit breaker, a WSS candidate race, a last-known-good WSS route, and route binding for AWG or a validated physical Android Network.

The source audit on `effd748051246b53e69acb374001093184136689` found important differences between implemented behavior and the remaining roadmap:

- WSS endpoint candidates may race against other WSS endpoint candidates. The first successfully upgraded WebSocket is retained; losing sockets are closed.
- Native TCP is not raced concurrently against WSS. It is attempted sequentially after WSS candidates fail and only when the route policy explicitly permits it.
- The AUTO route race in the Android service compares AWG and physical-network route readiness. It is not a TCP-versus-WSS transport race.
- WSS failures are cached by network, DC, hostname, IP and stage. The current cache threshold is three classified failures in a 60-second window, followed by a 120-second block. Native TCP does not yet have an equivalent per-IP failure threshold.
- Native TCP currently uses one catalog fallback IPv4 per DC. DC4 has a fallback address and two WSS hostnames, but no curated WSS IP candidate list.
- WSS connect/TLS budgets and native TCP connect/read budgets are fixed configuration values. There is no endpoint-latency-driven adaptive timeout policy.
- A background probe can validate a nonce-matched `resPQ`, but opening a relay transport and sending its Obfuscated2 init is not itself proof of a protocol-healthy session.

A simultaneous WSS-versus-TCP race using one live client session is not assumed safe: candidate attempts must not share mutable AES-CTR state, relay-init bytes, or ownership of the same local client stream.

## Decision

1. **Keep transport attempts sequential by default.** Try only configured and eligible candidates. Preserve the existing configured MTProxy preference, WSS endpoint selection, and explicit Native TCP fallback policy. Do not introduce a concurrent TCP/WSS race over one client session.
2. **Keep endpoint races protocol-local.** A bounded race among independent WSS endpoint candidates is allowed only when each candidate owns its own socket and crypto/session state, cancellation closes losing sockets, and exactly one winner is transferred to the client session.
3. **Add per-IP TCP health accounting.** Key failures by underlay/network generation, DC, transport, hostname, IP, port, and failure stage. Count only genuine TCP connect timeouts/refusals and other explicitly classified remote-connect failures. Do not poison an IP for local bind errors, source-verification failures, route-generation changes, cancellation, DNS failures, or user shutdown.
4. **Add bounded adaptive connection budgets.** Use successful endpoint connect-time observations to adjust future TCP-connect budgets within explicit minimum/maximum bounds. Keep TLS handshake, WebSocket upgrade, and MTProto response deadlines separate; do not let one stage's latency inflate another stage's timeout. Reset or partition observations when the physical network identity/generation changes.
5. **Validate DC alternatives before enabling them.** Add candidate addresses to the route catalog only with documented source evidence. Preserve the hostname for TLS SNI and HTTP Host. A candidate is eligible for last-known-good only after the required protocol-level validation, including a nonce-matched `resPQ` where the probe path supports it.
6. **Keep route and transport selection separate.** AUTO's AWG-versus-physical route decision remains independent of WSS-versus-Native-TCP selection. Every candidate must use the selected route's DNS resolver, socket binding, source verification, and generation fence.
7. **Do not integrate TDLib.** TDLib remains a distinct Telegram client backend, not a transport for the installed Telegram app. The user has explicitly chosen to keep the official Telegram app responsible for authorization, messages, and account data. Do not add TDLib native libraries or an embedded Telegram client.
8. **Keep diagnostics stage-specific and privacy-safe.** Report candidate host/IP, DC, transport, stage, latency, cooldown and stable failure category. Never log MTProxy secrets, Telegram auth material, or raw encrypted/decrypted payloads.

## Alternatives considered

1. **Race Native TCP and WSS simultaneously using the same client session** — rejected because the two attempts could consume or mutate shared cryptographic state, create ambiguous socket ownership, and leave the losing path alive after the winner is selected.
2. **Race fully independent disposable protocol probes** — potentially safe, but deferred until cancellation, socket ownership, resource bounds, and nonce-matched protocol health are proven by deterministic tests. Sequential fallback is the current safe default.
3. **Use one global failure counter per DC** — rejected because one unreachable IP or one failed stage must not suppress healthy sibling endpoints.
4. **Copy additional DC IPs from unverified public lists** — rejected. Candidate addresses require source review and protocol-level validation.
5. **Embed TDLib to obtain a separate Telegram client** — rejected because it changes the product boundary and duplicates the installed Telegram app's authorization and data lifecycle.

## Consequences

### Positive
- A failing IP can be cooled down without suppressing a healthy sibling address.
- Connection budgets can reflect observed network conditions while remaining bounded.
- DC4 expansion can be evidence-based and independently tested.
- Transport selection remains deterministic and does not risk sharing state across concurrent transport attempts.
- Route binding, privacy boundaries, and the installed Telegram app integration remain unchanged.

### Trade-offs and limitations
- Sequential WSS-to-TCP fallback can take longer than a safe independent-probe race.
- Adaptive timeout policy needs enough successful samples and must fall back to conservative defaults on cold start.
- An IP that changes behavior across networks must not inherit stale health or latency observations from another underlay.
- Catalog inclusion does not imply Telegram reachability; runtime validation remains necessary.
- This ADR does not certify Native TCP, WSS, MTProxy, or DC4 connectivity on a physical device.

## Verification and evidence

- Baseline code/test evidence is listed in [IMPLEMENTATION_REVIEW.md](IMPLEMENTATION_REVIEW.md).
- Add deterministic core tests for endpoint-key isolation, failure classification, threshold/cooldown expiry, adaptive budget bounds, cold-start defaults, and network-generation reset.
- Add Android adapter contract tests proving TCP connect uses the per-IP budget and that local bind/source-verification errors do not enter the remote endpoint cache.
- Add DC4 catalog tests for hostname/SNI preservation, candidate ordering, address-family policy, and rejection of undocumented candidates.
- Add relay lifecycle tests proving sequential transport ownership, close-once cancellation, no shared crypto state, and nonce-validated health before last-good promotion.
- Run core and Android Engine CI; then verify on Xiaomi 15T Android 16 over Rostelecom Wi-Fi and MegaFon mobile, including handover and 30-minute stability.
- This ADR is Accepted as the governing transport-selection decision. Keep implementation status PARTIAL until all implementation criteria and required device/network evidence are satisfied.

## Change history

- 2026-12-21 — Accepted the sequential, endpoint-aware transport policy; added the bounded core per-IP TCP health policy and adaptive connect budget. Android TCP integration remains subject to CI and device validation.
- 2026-12-23 — Clarified AUTO route readiness: a fresh AWG peer handshake and matching network identity alone do not prove the tunnel can carry relay traffic after an upstream probe failure; route eligibility must be based on a usable candidate, not handshake freshness alone.
