# DNS response and packet classification pipeline

Added:
- `DnsResponseParser`: bounded parser for successful DNS responses, compressed owner names, and IN-class A/AAAA answers with TTL.
- `PacketClassificationPipeline`: composes IP packet inspection, DNS answer caching, DNS question classification, TLS ClientHello SNI extraction, destination-IP fallback, and stable flow classification.
- Unit tests for compressed DNS answers, pointer loops, TLS SNI classification, and malformed packets.

The pipeline currently accepts complete IP packets from a caller. It is not yet called from the upstream TUN/tun2socks loop. It does not reassemble TCP or IP fragments, decrypt QUIC, inspect ECH, or intercept DoH/DoT. Until a tested adapter is connected, this must not be presented as live per-service routing.

## AWG TUN DoH interception milestone (UDP)

The pinned AmneziaWG Go packet loop now has a fail-closed UDP/53 interception path:
- DNS packets are copied out of the outbound TUN buffer into a bounded queue and handled by a fixed worker pool.
- The DoH client uses literal IPv4 bootstrap addresses, TLS hostname verification, and an AWG AllowedIPs route check before dialing. It does not resolve the DoH hostname through system DNS.
- Replies are injected into the same TUN through a serialized writer, with IP/UDP checksums rebuilt and transaction IDs checked.
- IPv6 Hop-by-Hop and Destination Options headers are walked with strict bounds. IPv4 fragments, IPv6 Fragment/Routing/AH/ESP and unsupported extension headers are not intercepted; they remain on the ordinary AWG route.
- Oversized UDP DNS answers are reduced to a standards-compliant TC response containing the full question when it fits the tunnel MTU. The client may retry over TCP.

Not complete: TCP/53 is not yet terminated by the DoH proxy. A correct implementation requires a bounded TCP state machine or an embedded TCP/IP stack (SYN/ACK, sequence tracking, retransmission, windows, FIN/RST and timeouts); simply treating TCP payloads as DNS datagrams would corrupt connections. Fragment reassembly is also not implemented. The current UDP path is an implementation milestone, not proof of end-to-end DNS operation on Android; device-level route, TLS, loss/recovery and leak tests remain required.


## 2026-12-16 native route-candidate integration and safety gate

The native GeoIP/GeoSite/service classifier is invoked from the existing AmneziaWG outbound TUN reader before the normal AllowedIPs peer lookup. It can attach a country, GeoSite tags, a known service, and a route-policy candidate to an observed flow. DNS A/AAAA answers learned from the in-tunnel DoH response are used for subsequent destination-IP attribution.

The TUN hook now distinguishes **candidate policy** from **applied packet handling** in its diagnostic event. A candidate of DIRECT is explicitly reported as `DIRECT_FORWARDER_NOT_READY`; a candidate of BLOCK is reported as `BLOCK_ENFORCEMENT_NOT_READY`. Until a physical-network packet forwarder and a tested block adapter exist, the packet remains on the existing AWG AllowedIPs/encryption path. No packet is silently skipped or sent to the physical network based solely on a classifier result.

This is an important safe integration step, not completed split routing:
- The Android control plane still does not load a signed production GeoIP/GeoSite catalog into the native classifier at runtime.
- Service/GeoSite/country policy configuration is not yet synchronized from user settings into the native packet loop.
- DIRECT physical-network forwarding, BLOCK enforcement, route-consistent DNS, and real-device route/leak acceptance remain unimplemented.
- The portable Kotlin `PacketClassificationPipeline` remains a separate tested component; the live native AWG classifier is the packet-loop hook.

Go tests now assert that DIRECT and BLOCK candidates cannot bypass the AWG path before their enforcement adapters are available.


## Native route-policy precedence parity

The live Go classifier now has an atomically replaceable, validated route-policy snapshot matching the portable `DestinationRoutePolicy` precedence: service override, GeoSite override, country override/default, then unknown safe default. The default policy keeps RU DIRECT as a *candidate* and unknown/foreign traffic on AWG. Invalid policy snapshots are rejected without replacing the active policy. Native tests cover precedence, invalid replacement atomicity, and a DNS-attributed YouTube flow whose service override supersedes RU country classification. This still does not activate DIRECT or BLOCK packet handling: `kszApplyLiveDecision` remains fail-closed through AWG until those adapters are implemented. The policy snapshot is not yet populated from Android user settings/catalogs at runtime.
