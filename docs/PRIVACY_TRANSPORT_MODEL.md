# Privacy transport and network visibility

Status: policy/model milestone. This document and the pure Kotlin assessment model do not implement a VPN, proxy, censorship-circumvention transport, or anonymity feature.

## Product rule
KSZ must describe the transport that is actually active, not the transport the user selected or requested. Do not display claims such as invisible, untraceable or 100% anonymous.

## Transport choices to evaluate
- Direct networking: no tunnel. HTTPS still protects application payloads but generally does not conceal destination IPs from the access network.
- HTTPS at application level: content is encrypted to the application server, but destination IPs and connection metadata remain visible to the access network. DNS and hostname visibility vary with resolver and TLS configuration.
- WireGuard VPN: encrypts traffic between device and VPN endpoint. The access network sees the VPN endpoint, timing and volume; the VPN operator may see destinations after tunnel exit.
- AmneziaWG: WireGuard-derived encrypted tunnel with traffic-obfuscation features. Obfuscation may affect protocol classification but does not remove endpoint, timing, volume or account-level identifiers and is not anonymity.
- TLS proxy: protects the client-to-proxy leg when correctly configured. The access network sees the proxy endpoint; proxy operator visibility and end-to-end application encryption depend on protocol and configuration.

## White-list disguise / domain fronting
Do not spoof a permitted site's hostname, SNI, certificate identity, HTTP Host or DNS answer. A hostname is not a magic cloak: a valid route requires infrastructure and operator support for the requested fronting behavior. Arbitrary impersonation is unreliable, breaks TLS identity guarantees and can mislead users. KSZ should only offer transports whose endpoint and protocol are genuinely configured and controlled by the user or a provider they trust.

## Implementation guardrails
1. The privacy screen consumes observed active transport state from the tunnel coordinator.
2. Keep content encryption, destination visibility and tunnel endpoint visibility as separate facts.
3. Never infer anonymity from encryption or obfuscation.
4. Never log keys, raw configs, message payloads, DNS query contents or full URLs in diagnostics.
5. Explain that websites, logged-in accounts, browser fingerprinting, VPN providers and timing correlation can still identify activity.
6. Keep DPI-only and VPN-only modes exclusive until a single composed Android VpnService/TUN architecture exists and is tested.
7. Prefer audited protocol implementations; pin source revisions and audit all licenses before bundling.

## Pure policy implementation
PrivacyAssessmentPolicy maps an actually active transport to conservative explanatory facts. It is intentionally not a score and does not make claims about anonymity or defeating traffic analysis.