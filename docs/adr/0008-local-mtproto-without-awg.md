# ADR-0008: Start the local MTProto relay independently of AmneziaWG

- **Status:** Accepted
- **Date:** 2026-12-17
- **Owners:** KSZ maintainers
- **Related roadmap items:** MTProto local transport, route-mode selection, network handover
- **Supersedes:** None
- **Superseded by:** None

## Context

KSZ already contains a loopback MTProto listener, MTProto obfuscation/crypto handling, TLS WebSocket transport, per-DC route selection, a validated physical Android Network binder, and an AmneziaWG route. The relay is not inherently dependent on a VPN tunnel: the Android foreground service can own the loopback listener while upstream sockets are explicitly bound to a validated physical Network.

The current persisted preference fallback is `AWG_ONLY`. On a fresh install this selects no route unless AmneziaWG is running, creating the impression that Telegram requires AmneziaWG even though a physical-network WSS route exists. The existing `AUTO` policy already prefers a ready AWG route and selects a validated/bound physical Network when AWG is unavailable.

## Decision

1. Use `AUTO` as the default only when the user has not explicitly saved a route-mode preference.
2. In `AUTO`, prefer AmneziaWG only when its peer/readiness checks pass; otherwise select the validated physical Network and bind DNS and every upstream socket to that exact Network.
3. Preserve explicit `AWG_ONLY`, `DIRECT_ONLY`, and `DIRECT_WSS` selections. Do not silently rewrite an existing user's saved preference.
4. Keep the loopback listener independent of VPN ownership. When ByeDPI's VpnService already owns the foreground lifecycle, reuse its existing MTProto listener rather than opening a second listener or second VPN.
5. Keep native direct TCP fallback opt-in. The new default path is WSS/TLS and does not relax socket binding, source verification, TLS verification, or network-generation fencing.
6. Do not import a second TG-WS proxy implementation wholesale: the current KSZ relay already implements the required local MTProto/WSS architecture. Upstream code may be used for targeted parity fixes with attribution and tests.
7. When the user configures a classic upstream MTProxy (host, port, secret), try it before Telegram WSS/native-TCP candidates. Use the same selected Android Network binding as the active route mode; DIRECT_ONLY must work with AmneziaWG fully disabled. If the configured endpoint cannot be connected, retain the existing WSS/TCP fallback policy. Keep the endpoint secret encrypted with Android Keystore and never include it in diagnostics.

## Alternatives considered

- Keep `AWG_ONLY` as the fresh-install default — rejected because it makes the existing physical WSS route inaccessible until the user discovers and changes a setting.
- Force `DIRECT_WSS` for every user — rejected because it would ignore a healthy AWG route and override explicit routing preference.
- Copy a second Android TG-WS application into KSZ — rejected because it duplicates the existing listener, MTProto crypto, WebSocket, lifecycle, and diagnostics implementations.

## Consequences

- Fresh installs can start Telegram's local MTProto relay without first connecting AmneziaWG, provided Android exposes one validated physical Network and its WSS path is reachable.
- Existing installations with a saved route mode retain that mode.
- AUTO continues to prefer a verified AWG route when available.
- A configured classic MTProxy is an optional upstream transport, not a VPN. DIRECT_ONLY binds it to the validated physical Network; AWG_ONLY binds it to the AWG Network; AUTO follows its verified route choice. WSS and native TCP remain fallback candidates when the configured MTProxy endpoint cannot be connected.
- The MTProxy endpoint secret remains encrypted at rest and is excluded from logs and event details.
- This decision does not certify Telegram connectivity on any carrier/device; real-device tests on Wi-Fi and cellular remain required.
- Ambiguous physical networks, unvalidated networks, failed binding, and source-address mismatch remain fail-closed.

## Verification

- Unit tests cover AUTO preferring AWG when ready and selecting the verified physical route when AWG is unavailable.
- Static contract tests verify the shared default is AUTO and the UI/service use it consistently.
- The recovery contract verifies that a configured MTProxy is attempted before Telegram WSS, that the selected physical/AWG socket binding is retained, and that health probes use the MTProxy cipher state; core tests cover standard and `dd` padded-intermediate obfuscation.
- Android Engine CI and physical-device tests must separately verify service startup, classic MTProxy interoperability, Telegram WSS fallback, and Wi-Fi/mobile handover without AmneziaWG.

## Change history

- 2026-12-17 — Accepted AUTO as the fresh-install default and added independent tap-to-start for the loopback MTProto relay. Existing explicit route preferences remain unchanged.
- 2026-12-20 — Activated the optional configured classic MTProxy as the preferred upstream, retained WSS/TCP fallback, applied saved endpoint changes to a running relay, and documented route-bound operation without requiring AmneziaWG in DIRECT_ONLY.
