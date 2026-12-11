# Critical Network Path: Roadmap 1, 4, 9, 10, 11, 12

This workstream runs the six critical networking items as one coordinated integration target.
It is based on the current 0–20 integration head and must not be merged into `main`
until all gates below pass.

## Parallel work packages

- **1 — AWG TUN packet path:** audit the single AmneziaWG TUN owner; implement bounded,
  cancellable packet ingress/egress, IPv4/IPv6 parsing, backpressure, shutdown and tests
  against the actual engine read/write path.
- **11 — DNS through AWG TUN:** connect UDP and TCP DNS interception to a concrete
  AWG-bound resolver; validate replies, reinject them into TUN, prevent loops, and bound
  queues/cancellation. Depends on the packet-path ownership contract from item 1.
- **4 — DNS/IP leak enforcement:** enforce the selected fail-closed policy at the packet
  boundary across startup, reconnect, tunnel loss and handover; test IPv4 and IPv6
  independently. Depends on the real packet path and DNS forwarding behavior.
- **12 — DNS leak proof:** capture physical Wi-Fi and cellular interfaces and prove no
  plaintext DNS escapes during normal operation, startup, reconnect, resolver failure,
  tunnel loss and handover. This is evidence work, not a source-code assertion.
- **9 — live service routing:** classify real service traffic and apply route decisions
  in the supported live data path; verify with service-level probes, not worker-start
  events alone.
- **10 — AWG split routing:** implement explicit per-app/per-domain/per-service policy,
  deterministic precedence and conflict handling, visible bypass behavior, and
  packet-level regression tests. Depends on the packet path from item 1.

## Integration order and parallelism

Implement the packet-path contract (1) first as the shared interface. In parallel,
prepare DNS resolver integration (11), service classification (9), and split-policy
decision logic (10) behind that contract. Then integrate leak enforcement (4) and
run packet-capture proof (12) against the integrated runtime. Do not introduce a
second Android VPN/TUN owner or silently fall back to the physical network.

## Acceptance gates

1. Unit, native, Go and Android regression tests pass.
2. Actual AWG TUN ingress/egress integration tests pass; no policy-only or observer-only
   implementation is accepted as packet forwarding.
3. UDP and TCP DNS requests and responses traverse the AWG path, with loop prevention,
   cancellation and bounded queues.
4. DNS/IP fail-closed behavior is demonstrated independently for IPv4 and IPv6.
5. Service routing and split routing are verified in the live traffic path.
6. Packet captures document the device, Android version, network, interface and test
   scenario; no plaintext DNS is observed on physical interfaces in protected mode.
7. Universal and per-ABI APKs build from the exact tested commit.
8. Device tests cover Wi-Fi and cellular, tunnel restart/loss, and network handover.

## Current status

This file starts a coordinated build/verification lane. It does **not** claim that any
of the six items is complete. Existing adapter, policy, observer, and test foundations
must be audited and connected to production runtime code. CI/APK success is not proof
of device-level routing or leak protection.
