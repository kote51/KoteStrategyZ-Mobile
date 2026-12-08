# Telegram MTProto handshake inspection milestone

KSZ now contains a bounded Kotlin parser for the 64-byte obfuscated MTProto
proxy initialization packet documented by Flowseal/tg-ws-proxy.

The parser follows the upstream handshake derivation:
- extracts the 32-byte encrypted pre-key and 16-byte IV from the init packet;
- derives the AES-256 key as SHA-256(pre-key + 16-byte MTProto secret);
- decrypts the handshake with AES-CTR;
- recognizes abridged, intermediate and padded-intermediate transport tags;
- reads the signed little-endian DC index and marks media DC sessions.

The parser rejects wrong packet sizes, wrong secret lengths, unsupported
transport tags and unknown DC identifiers. Unit tests generate deterministic
valid encrypted handshakes and cover normal DC, media DC, wrong secret and
malformed inputs.

## Scope boundary

This is protocol inspection only. It is not yet a running MTProto proxy:
KSZ does not yet expose a local MTProto listener, generate/configure a
Telegram proxy secret in the Telegram app, open WebSocket connections to
Telegram DC domains, or relay/re-encrypt MTProto frames. The original
Flowseal Python runtime is not bundled. The next implementation step is a
small native Android relay with per-session AES-CTR state and TLS WebSocket
transport, plus explicit user-controlled Telegram proxy setup.

The upstream project is MIT-licensed and authored by Flowseal:
https://github.com/Flowseal/tg-ws-proxy
The Kotlin parser is an independent implementation of the protocol behavior;
it does not copy the Python source. Keep Flowseal's attribution and MIT
license notice for any future port or derived code.
