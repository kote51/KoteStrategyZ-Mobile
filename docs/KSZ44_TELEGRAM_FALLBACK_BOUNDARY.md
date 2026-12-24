# KSZ 44 — Telegram fallback transport boundary

## Goal

Add an optional Telegram-only fallback for networks where AmneziaWG is unavailable
or cannot establish a tunnel. This is not a device-wide VPN and cannot create
connectivity where the underlying network has no usable path.

## What the ihtfw implementation contributes

Reviewed source: https://github.com/ihtfw/tg-ws-proxy-android

Candidate mechanisms:
- pooled/pre-opened WebSocket connections with bounded lifetime and refill backoff;
- Cloudflare Worker and Cloudflare Proxy WebSocket alternatives;
- per-DC route diagnostics and MTProto packet/handshake regression tests.

The upstream project also has direct TCP fallback. KSZ must not enable that
implicitly: it can escape the intended route and is not equivalent to WSS.
The Android UI now exposes a separate explicit opt-in (off by default) for this
transport. The same preference gates both AWG and physical-network modes:
- with AWG selected, the TCP socket is bound to the verified AWG Network;
- without AWG, the socket is bound to the selected validated physical Network;
- if the required binding cannot be proven, the route is rejected before connect.
The setting change is applied by rebuilding the existing relay listener; it does
not create a second VPN service or listener.

## KSZ 44 first implementation slice

Added `MtProtoFallbackPolicy`, a pure fail-closed admission policy:
- AWG mode admits routes only while the AWG tunnel is confirmed ready.
- Physical-network mode admits routes only after Android has a validated physical
  Network and the adapter confirms DNS plus sockets are bound to that exact Network.
- Worker and Cloudflare routes are considered only when configured.
- Direct TCP is opt-in and is not part of the default candidate chain.

This policy is groundwork only. It does not yet create a second listener, bind
Android sockets, add Worker settings, or activate Cloudflare routes. Existing
KSZ MTProto listener and its port remain the only listener. Do not start a second
proxy service or listener on the same port.

## Required next implementation steps

1. Introduce a single relay coordinator with explicit AWG and physical-Network
   route contexts; no second VpnService/TUN owner.
2. In physical-network mode, obtain the selected Android `Network`, resolve
   names with `Network.getAllByName`, and create/connect sockets using that
   Network's socket factory. Re-check the active Network on handover.
3. Reuse the current TLS hostname verification, WebSocket upgrade validation,
   Obfuscated2 session setup, packet splitter, and nonce-matched resPQ health
   check. HTTP 101 alone is not healthy.
4. Add configured Worker/CF domain storage with validation and secret-safe logs.
5. Add bounded WebSocket pool and route cooldowns only after the adapter can
   prove the route binding.
6. Test with AWG off on Wi-Fi, mobile data, and restricted/allowlisted networks.
   A route is healthy only after a Telegram MTProto response, not merely DNS,
   TCP, TLS, or WebSocket success.

## User-visible behavior planned

- `AWG-first`: existing AWG route remains primary; eligible WSS alternatives
  are attempted only inside the same AWG route context.
- `Fallback without AWG`: optional Telegram-only relay over a validated
  physical Android Network, with explicit network binding.
- `No route`: if no permitted route passes protocol validation, report
  unavailable; never silently fall back to unbound TCP.

## Limitations

Cloudflare/Worker availability depends on the network, endpoint configuration,
DNS, and filtering policy. A whitelist may allow only some domains or protocols.
A captive portal, total outage, blocked WebSocket upgrade, or unavailable Worker
cannot be bypassed by this proxy alone. This is not a promise of service in every
restricted network.
