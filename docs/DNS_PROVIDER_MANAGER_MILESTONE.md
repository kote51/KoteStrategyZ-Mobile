# DNS provider registry and failover policy

The portable core now contains a verified public DoH provider catalog and a
thread-safe provider-selection policy with manual pinning, latency EWMA, bounded
exponential backoff, and automatic failover selection.

Included public endpoints: Cloudflare, Google Public DNS, Quad9, and AdGuard DNS.
Bootstrap IPs are recorded explicitly to support a future no-recursion bootstrap
transport. Mullvad is excluded from the active catalog because its public
encrypted DNS service was discontinued on 2026-11-02.

Comss.one, Zapret DNS, Control D, NextDNS, and DNS4EU remain pending research:
they are not inserted as interchangeable generic providers because profile IDs,
selective policy, or endpoint requirements must be verified first.

Important boundary: this milestone does not claim active DNS-over-HTTPS requests,
TUN interception, AWG-bound socket routing, or leak protection. The manager is
a tested policy/catalog layer only. Network I/O must be added behind an Android
transport that binds sockets to the active AWG Network and verifies the route.
