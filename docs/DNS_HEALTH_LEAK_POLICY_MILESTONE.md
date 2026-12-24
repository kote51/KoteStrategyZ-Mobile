# DNS health, leak policy, and IP diagnostics foundation

Date: 2026-12-11  
Branch: `feature/telegram-multi-transport-engine`

## Implemented portable foundations

- `DnsResolverHealthController` tracks per-provider health, latency EWMA, consecutive failures/successes, bounded retry cooldown, manual pinning, automatic candidate selection, and network-state reset.
- Failover is policy-gated: a provider becomes unhealthy after the configured failure threshold; recovery requires the configured number of successful probes.
- A successful background probe for a backup provider does not displace a still-healthy active resolver.
- `DnsLeakProtectionPolicy` defines explicit FAIL_CLOSED and FAIL_OPEN decisions. Only an UP AWG tunnel plus VERIFIED_AWG route evidence is considered protected forwarding. Unknown or physical-network route evidence blocks in FAIL_CLOSED mode and is explicitly degraded in FAIL_OPEN mode.
- `NetworkDiagnostics` continues to run DNS, TCP, and certificate-verified TLS probes separately for IPv4 and IPv6 on a selected physical Android Network. Diagnostic events now carry the first failed stage.

## Important implementation boundary

These are foundations, not a claim that live DNS failover or DNS leak protection is active.

- The health controller does not perform probes or open sockets.
- No DoH request is yet bound to the active AWG Network by this controller.
- The leak policy is not yet called from the AWG TUN packet loop and does not itself block or rewrite packets.
- Current Network Lab tests are explicitly physical-underlay diagnostics; they do not prove AWG DNS routing.
- The read-only native AWG DNS observer remains observation-only. It does not intercept DNS traffic.

## Next integration steps

1. Add an Android resolver transport with explicit AWG Network binding and a bootstrap path that cannot recurse through the resolver itself.
2. Feed real DNS probe outcomes into `DnsResolverHealthController`; emit rate-limited provider switch/recovery events.
3. Connect DNS query/response handling at the existing AWG TUN boundary, preserving UDP/TCP semantics, packet ownership, cancellation, and backpressure.
4. Obtain verifiable route evidence for resolver sockets and enforce `DnsLeakProtectionPolicy` before forwarding.
5. Add packet-level leak tests for startup, tunnel loss, handover, shutdown, IPv4, and IPv6, followed by Xiaomi 15T real-device acceptance.

No roadmap item in this milestone may be marked complete until the corresponding live route and device tests pass.
