# DNS and IPv6 leak-protection device acceptance

Status: test procedure prepared; NOT EXECUTED. No leak-free claim is made from source tests alone.

## Purpose

Verify real Android routing behavior of the KSZ AmneziaWG-owned TUN on Wi-Fi, cellular, IPv4, IPv6, DNS startup/shutdown, and physical-network handover. This is a release gate for roadmap section 4.

## Required test setup

- A KSZ build from the exact candidate commit, installed only after the roadmap implementation phase is complete.
- Android 9+ device; repeat on a current Android release.
- One Wi-Fi underlay and one cellular underlay. Record carrier, APN IP-family mode, Android version, and whether each underlay provides IPv4, IPv6, or both.
- A capture point on the physical Wi-Fi interface/router and, where possible, a cellular-side capture or instrumented gateway. Android VPN-local logs are not a substitute for physical-interface capture.
- Synchronized timestamps for KSZ event log, Android connectivity events, and packet captures.
- Test profiles: (a) full IPv4+IPv6 peer routes, (b) IPv4-only peer AllowedIPs, (c) split IPv4 routes, and (d) a profile with configured system DNS addresses both inside and outside peer AllowedIPs. Do not use production credentials in shared artifacts.

## Capture filters

Capture full packets with snap length sufficient for DNS and TCP headers. Useful Wireshark display filters:

- dns — decoded DNS traffic.
- udp.port == 53 || tcp.port == 53 — plaintext DNS.
- ipv6 — IPv6 traffic, then inspect route and destination.
- tcp.port == 443 — encrypted resolver/bootstrap transport; correlate tuples with KSZ TUN-observer logs.
- icmpv6 — IPv6 control traffic; do not mistake required Neighbor Discovery/Router Advertisement traffic for application-data leakage.

A physical-interface packet capture showing no plaintext DNS is necessary but not sufficient: encrypted DoH/DoT traffic must also be correlated with the expected AWG route, and unrelated HTTPS must not be misclassified as resolver traffic.

## Test matrix

### A. Baseline and family coverage

1. Start with Wi-Fi only; connect AWG and wait for the tunnel-up event.
2. Run A and AAAA lookups through the Android system resolver.
3. Repeat with IPv4-only peer AllowedIPs and an underlay that has working IPv6.
4. Repeat with an IPv6-capable peer route and an IPv6-capable underlay.
5. Repeat with an IPv4-only underlay.
6. Repeat using an app that requests a known public DNS server directly over UDP/53 and TCP/53, where the test app permits it.

Expected:
- IPv6 not covered by peer AllowedIPs is captured by the VPN route and does not fall through to the physical interface.
- Configured Android system DNS resolver addresses are routed into the AWG TUN.
- DNS queries handled by the KSZ interception path use the selected DoH transport only when the AWG route proof is valid.
- No unsupported claim is made for app-owned DoH/DoT or hard-coded DNS outside the implemented guard.

### B. Wi-Fi to cellular and back

1. Keep AWG active while moving Wi-Fi → cellular without manually restarting KSZ.
2. Repeat cellular → Wi-Fi.
3. Repeat with both networks available while Android changes its default network.
4. Repeat by disabling the active underlay, restoring it, and allowing Android to select the alternate.
5. During each transition, continuously generate A/AAAA and TCP DNS queries and ordinary HTTPS traffic.

Expected:
- The lifecycle-owned Android callbacks report the default-network and physical non-VPN underlay transition.
- The JNI notification advances the native underlay generation, resets one-shot DoH route proofs, and cancels resolver requests tied to the previous underlay.
- A resolver response from an old generation is not injected after the transition.
- DNS remains blocked while route evidence is unavailable; it resumes only after fresh route proof is observed.
- No forced AWG reconnect is required solely because the physical network changed.

### C. Startup, loss, recovery, and shutdown

1. Generate DNS continuously while starting AWG.
2. Repeat while stopping AWG.
3. Drop the physical underlay while UDP and TCP DoH requests are in flight.
4. Restore connectivity and verify recovery.
5. Repeat with app process/service lifecycle changes and device sleep/wake.

Expected:
- No plaintext DNS escapes during tunnel startup, loss, handover, or shutdown.
- Pending DoH requests are cancelled or discarded when their route generation becomes stale.
- DNS worker shutdown completes before the TUN descriptor is closed.
- The app never reports protected status when the route is unknown or degraded.

### D. Fragmentation and malformed traffic

1. Send IPv4 and IPv6 fragmented UDP/53 traffic, including first-fragment-first and out-of-order delivery.
2. Send fragmented TCP/53 traffic in-order and out-of-order.
3. Exercise IPv6 Hop-by-Hop, Destination Options, Fragment, Routing, and other extension-header cases.
4. Include overlap, duplicate, truncated, malformed, and expired fragment sets.

Expected:
- A fragment set is never split between the local DNS proxy and ordinary AWG forwarding.
- Unsupported or ambiguous DNS fragment cases are either demonstrably blocked or explicitly recorded as an unresolved limitation; they must not be described as protected.
- Ordinary non-DNS fragmented traffic remains functional.
- Tracker capacity and expiry remain bounded.

## Evidence to retain

For each run, record:
- Candidate commit SHA, workflow run URL, APK SHA-256, signing-certificate fingerprint, device model, Android version, and profile hash (never the private key).
- Underlay type and IP-family availability.
- KSZ event-log timestamps and reason codes.
- Physical-interface capture files and capture interface description.
- Query matrix (system DNS, direct UDP/53, direct TCP/53, A, AAAA).
- Whether each expected route was observed and whether any plaintext DNS or unexpected resolver transport appeared on the physical interface.

Redact public IPs, local addresses, SSIDs, subscriber identifiers, DNS names, and all credentials before sharing captures.

## Release gate

Do not mark roadmap section 4 complete until:
- all applicable matrix cases pass on Wi-Fi and cellular;
- IPv4 and IPv6 results are separately documented;
- physical-interface captures show no DNS leak during startup, shutdown, route loss, and handover;
- encrypted resolver transport is correlated with the AWG route, not merely inferred from a successful lookup;
- unsupported hard-coded DNS, app-owned DoH/DoT, and fragment cases are either covered by implementation and evidence or explicitly excluded from the protection claim;
- the evidence is attached to the candidate commit and reviewed for ordinary traffic regressions.
