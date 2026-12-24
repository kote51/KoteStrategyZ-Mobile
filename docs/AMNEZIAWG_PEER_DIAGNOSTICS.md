# AmneziaWG peer diagnostics

KoteStrategyZ reports the Android VPN interface state separately from the WireGuard peer state.

## Signals collected

- Android backend tunnel state (UP / DOWN).
- Last peer handshake timestamp from the native AmneziaWG backend.
- Peer RX/TX byte counters from native backend statistics.
- Public peer endpoint (host and UDP port only; private keys are never copied into diagnostics).
- Physical underlay network transport and Android's validated-Internet capability.
- AmneziaWG backend version.

The physical underlay lookup deliberately excludes the VPN transport itself. On devices exposing more than one physical network, this first version reports the first validated non-VPN network and does not change routes.

## Interpretation

- Tunnel UP + no handshake + TX > 0 + RX = 0: the client is sending but has not received a peer response. Investigate endpoint DNS, UDP reachability, network filtering, peer key/configuration, and server-side availability.
- Tunnel UP + TX = 0: no peer packets have been counted yet; generate traffic or inspect whether the native backend is active.
- A recent handshake proves peer communication, not that every destination is reachable. RX/TX counters and an inside-tunnel HTTPS check are still needed.
- Android's VPN interface being UP is not evidence that the peer has completed a handshake.

The app does not claim that a generic UDP socket probe can prove WireGuard reachability: arbitrary UDP payloads are not valid WireGuard handshakes and a silent UDP endpoint is inconclusive.

## Cloudflare WARP endpoint notes

For Cloudflare WireGuard/WARP, the published default UDP port is 2408; documented fallback ports include 500, 1701, and 4500. The supplied profile uses port 4500, which is a fallback rather than the default. This is diagnostic information only: KSZ does not silently rewrite the user's imported profile or rotate ports without a controlled handshake test.

Reference: https://developers.cloudflare.com/cloudflare-one/team-and-resources/devices/cloudflare-one-client/deployment/firewall/

## Security

Never include PrivateKey, the AmneziaWG obfuscation payloads, or a full imported configuration in logs, screenshots, telemetry, or support bundles. If a private key has been shared outside the trusted client, replace the profile at its issuer before further use.
