# DNS-over-HTTPS transport foundation

Date: 2026-12-11  
Branch: `feature/dns-tun-1-4`

## Implemented

`DnsOverHttpsTransport` is a bounded Android transport primitive for a DNS wire message and an explicitly supplied Android `Network`.

- Opens sockets with the supplied `Network.socketFactory`; callers must provide the exact active AmneziaWG VPN network.
- Uses numeric bootstrap IP literals from the provider catalog. It does not resolve the DoH hostname through ambient process DNS, avoiding a bootstrap recursion path.
- Wraps the connected socket with TLS using the provider hostname as the peer identity and enables HTTPS endpoint identification. A certificate/hostname mismatch fails closed.
- Sends RFC 8484-style HTTP POST with `application/dns-message`.
- Handles bounded Content-Length, chunked, and connection-close response bodies.
- Enforces request/response size, HTTP line/header/trailer limits, connect/read timeouts, HTTP 200, content type, DNS response bit, and transaction-ID match.
- Does not log query names, DNS payloads, or credentials.

## Deliberate non-claims

This is not yet the app's active resolver. It is not called by the TUN packet loop, does not intercept UDP/TCP port 53, does not rewrite packets, and does not prove that the supplied `Network` is the live KSZ AWG tunnel. The caller-side AWG network identity check, resolver selection/probing, DNS response synthesis/packet reinjection, TCP DNS stream handling, cancellation/backpressure, and leak enforcement remain open.

## Acceptance gates

1. Unit/instrumentation tests with a local HTTPS DoH fixture: valid answer, wrong transaction ID, non-response DNS message, invalid content type, oversized body, chunked body, truncated body, and timeout.
2. TLS tests proving that a mismatched hostname/certificate is rejected even when the bootstrap IP is reachable.
3. Android test proving that the exact `kszawg` VPN `Network` is selected and that the resolver socket's route enters the existing AWG TUN.
4. Packet-level test for UDP and TCP DNS interception and correct response reinjection.
5. Xiaomi 15T Wi-Fi and MegaFon acceptance with DNS leak capture during startup, tunnel loss, and network handover.

Until all relevant gates pass, roadmap points 1–4 remain in progress and the existing Android system DNS behavior remains unchanged.
