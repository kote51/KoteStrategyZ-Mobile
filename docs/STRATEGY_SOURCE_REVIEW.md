# KSZ strategy source review

Reviewed on 2026-12-08.

## ByeByeDPI — romanvht

Repository: https://github.com/romanvht/ByeByeDPI  
License: GPL-3.0.

KSZ bundles the upstream `proxytest_strategies.list` as attributed data. The
portable parser creates stable per-service profile IDs and excludes entries
containing Linux-only MD5SIG / DROP-SACK flags. The original Android UI and
strategy test implementation are not copied. KSZ's isolated tester and health
gates are independently implemented. The bundled list is not proof that every
entry works on every Android build; every candidate is probed before use.

## zapret-discord-youtube — Flowseal / zapret — bol-van

Repository: https://github.com/Flowseal/zapret-discord-youtube  
The repository LICENSE.txt states MIT and credits bol-van and Flowseal.

Reviewed ideas include service-specific profiles, separate Discord voice
handling, YouTube WS / wssize compensation, strategy test isolation, and
diagnostic separation. The Windows nfqws / WinDivert data plane and zapret2 Lua
runtime are not bundled. They rely on a different packet interception layer
and cannot be executed as-is inside Android VpnService + ByeDPI SOCKS. A true
Android port would need a separate compatible packet engine and explicit
protocol/UDP handling, not a superficial Lua-to-Kotlin translation.

## tg-ws-proxy — Flowseal

Repository: https://github.com/Flowseal/tg-ws-proxy  
License: MIT, copyright Flowseal.

Reviewed the local MTProto-over-WebSocket design, its DC routing, TLS/WebSocket
transport and fallback behavior. The Python implementation is not bundled.
A native Android transport plus a safe TUN-to-MTProto routing adapter is still
required. It is intentionally kept separate from the generic HTTP/TLS health
probe: an API endpoint passing does not certify Telegram media, MTProto
sessions, or calls.

## Current integration boundary

- ByeByeDPI strategy data: bundled, attributed, parsed and used as candidate
  input for isolated Android tests.
- Flowseal Zapret2: architecture reviewed; no incompatible Windows runtime or
  Lua code copied.
- Flowseal tg-ws-proxy: protocol architecture reviewed; no Python runtime or
  code copied into the APK.
- All source licenses and notices are kept in `LICENSES/` and
  `THIRD_PARTY_NOTICES.md`.


## Telegram protocol milestone

Flowseal's tg-ws-proxy implementation confirms that the client init packet
contains a 64-byte obfuscated handshake. The proxy derives an AES-256 key from
SHA-256(pre-key + 16-byte secret), decrypts with AES-CTR, reads the transport
tag and signed DC index, and distinguishes media DC sessions. KSZ now has an
independent Kotlin implementation of this bounded handshake inspection with
unit tests. The Python relay and WebSocket/fallback stack are not ported yet.
