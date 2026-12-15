# KSZ Roadmap Execution Baseline

- Execution branch: `work/ksz-0-25-full-roadmap`
- Base branch: `work/ksz-45-mtproto-route-modes`
- Base commit: `0d64717ddf5a2196b6b64d4a2c7a864d70aa9565`
- Baseline PR #54 (head `work/ksz-45-mtproto-route-modes`, base `main`) was closed without merging on 2026-12-15; the execution branch remains based on the recorded base commit above, and `main` remains unchanged.
- `main` is unchanged.
- Baseline CI for the base commit: Android engine workflow run `49502947049` — success; portable core tests run `49502947093` — success.

## Scope correction

The checked-in `ROADMAP.md` currently contains sections **0 through 26**, not only 0 through 25. Section 26 is a separate detailed country-aware split-routing section and overlaps the target already described in section 9. Treat sections 9 and 26 as one coordinated feature area with a single set of acceptance tests; do not silently omit section 26.

## Working rules

1. Preserve all existing functionality. Audit before replacing or refactoring.
2. Work only on this execution branch until a complete block is verified.
3. No additional experimental branches.
4. Do not merge to `main`. Integrate verified blocks back into `work/ksz-45-mtproto-route-modes` only after review and regression checks.
5. Mark roadmap items complete only when their stated acceptance criteria and evidence pass. A green build or source-level test alone does not prove routing, privacy, security, service connectivity, or real-device behavior.
6. For every block, record commits, CI runs, test names/results, limitations, and required real-device acceptance.
7. Do not claim a DPI bypass, DNS leak prevention, AWG route, or Telegram service success without end-to-end evidence.

## Execution phases

| Phase | Roadmap sections | Focus |
|---|---:|---|
| A | 0–5 | Build baseline, AWG TUN packet ownership, DNS/DoH, resolver manager/failover, leak protection, IPv4/IPv6 diagnostics |
| B | 6–8 | MTProto transports/recovery, engine lifecycle, configuration safety and diagnostics |
| C | 9–12 | Country/service-aware routing, UI, release validation, implementation sequencing |
| D | 13–16 | Cyber Cat/UI system, Security Center, adaptive intelligence, network profiles |
| E | 17–21 | Self-repair, update/recovery, performance, compatibility, privacy |
| F | 22–26 | Developer Lab, Network Radar/Adaptive Core/Health Score, release gates, engineering guarantees, detailed split-routing acceptance |

## Baseline findings

- The current roadmap itself says most network/security/routing items are still planned or partially implemented.
- Portable DNS provider catalog, resolver health policy, and DNS leak policy are policy foundations; they are not by themselves live resolver I/O or verified AWG routing.
- Network diagnostics currently include physical-network probes; those results must not be presented as AWG tunnel evidence.
- The latest branch contains UDP and TCP DNS-over-HTTPS interception in the pinned AWG packet loop. UDP uses bounded queues/workers, route checks, full DNS response validation, IPv6 Hop-by-Hop/Destination Options parsing, MTU truncation handling, and cancellation on AWG shutdown. TCP/53 uses a dedicated bounded gVisor TCP stack, DNS length framing, DoH-only forwarding, connection/address limits, and AWG lifecycle cleanup. IPv4/IPv6 first-fragment association is bounded and matching fragments are passed to gVisor for reassembly; unmatched/out-of-order fragments and unsupported IPv6 extension layouts remain on the ordinary AWG route. Each DoH socket is now correlated with its local/remote TCP tuple and accepted only if its opening SYN was observed at the AWG TUN reader. This establishes TUN entry evidence only—not peer egress or absence of physical-interface leakage. Physical packet/interface verification, leak tests, Wi-Fi/mobile handover, and real-device DNS acceptance remain open.
- MTProto session lifecycle correlation and close-once cleanup are present in the base branch. End-to-end Native TCP/WSS acceptance and real-device recovery still remain open.
- Existing Android engine and portable core CI for the base commit passed (runs listed above); this does not replace device/network acceptance or APK release verification.

## Completion evidence template

For each item/block, record:
- Scope and acceptance criteria
- Implementation commit(s)
- Automated tests and exact results
- Android compile/build result
- Regression results for AWG, MTProto, DPI, DNS, settings, and logging as applicable
- Real-device/network evidence or explicit reason it remains pending
- Known limitations and rollback point


## Verification update — 2026-12-15

- Workflow trigger cleanup and duplicate release-verification cleanup were committed on this execution branch: `54ceb07`, `c9572eb`, and `2f08eb5`.
- Android Engine workflow run `49539393474`: SUCCESS. Android 9 minimum policy, MTProto/DPI/UI/privacy contract checks, AWG UDP/TCP DNS-over-DoH route-safety checks, and Android source compilation passed. APK build/sign/verification/upload steps were skipped by design; this is not a release artifact.
- Portable Core Tests run `49539393573`: SUCCESS.
- These hosted CI results do not prove physical-interface leak absence, AWG peer egress, live Telegram access, or real-device handover behavior.
- Duplicate/stale PRs were closed without deleting their source branches: `#6, #7, #8, #9, #10, #18, #25, #47, #41, #38, #33, #37, #54, #39, #20, #21, #22, #23, #24`. Fourteen PRs remain open and were retained because their diffs contain potentially unique runtime, routing, security, diagnostics, or roadmap material. The repository currently lists 74 branches; branch deletion has not been performed, and backup/baseline branches remain protected.

- Commit `eb12c16634f66d32d502d103cb73841b8cd3e8fb` adds a regression guard that checks UDP and TCP DNS interception plus bounded UDP DoH worker initialization in the generated AWG TUN packet loop. Its DoH route-safety and DNS network-foundation steps passed in Android Engine run `49540654775`; Android source compilation was still running when this note was prepared.


## DoH provider runtime progress — 2026-12-15

- Added a per-AWG-Device Go DoH provider manager for Cloudflare, Google Public DNS, Quad9, and AdGuard.
- Each provider has explicit IPv4 and IPv6 bootstrap literals; socket dial attempts are restricted to provider bootstrap addresses covered by the active AWG AllowedIPs.
- TLS SNI and HTTPS endpoint hostname are provider-specific; plaintext fallback is not used.
- Resolver sockets disable keep-alive and HTTP/2 multiplexing. Each provider attempt is bounded to 2 seconds inside the existing 8-second DNS request deadline.
- Successful queries update per-tunnel active-provider latency; failures enter bounded exponential backoff and the same DNS query may fail over to another eligible provider.
- Added deterministic Go tests for catalog shape, automatic failover, cooldown/retry admission, and IPv6 TUN-observed bootstrap SYN proof.
- Android-facing Kotlin catalog is checked against the Go runtime catalog by the route-safety regression script. Kotlin manual pinning and persisted Kotlin health are not yet bridged into native runtime.
- Android Engine run `49542561906` on commit `32905adc99016972d9e64a5e4d84a5545e464cd7`: SUCCESS. AWG Go DoH/TCP DNS tests, route-safety regression, all portable core checks, Android 9 minimum policy, and Android source compilation passed. APK build/sign/upload steps were skipped by design. This run predates the strengthened retry-after-backoff assertion and final catalog parity check; later runs are queued for those test-only additions.
- No APK was built, and no physical-device packet capture or leak verification has been performed.
