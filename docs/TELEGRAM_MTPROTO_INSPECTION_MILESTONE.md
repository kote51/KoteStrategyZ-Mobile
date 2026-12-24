# Telegram MTProto inspection milestone

Status: the original handshake-inspection-only milestone has been superseded by
[TELEGRAM_MTPROTO_MILESTONE.md](TELEGRAM_MTPROTO_MILESTONE.md).

The current branch includes more than the initial parser:
- bounded 64-byte obfuscated-init inspection and secret validation;
- per-session directional AES-CTR state and relay-init generation;
- abridged/intermediate/padded-intermediate packet splitting;
- TLS WebSocket relay with SNI, hostname and WebSocket upgrade validation;
- loopback-only Android MTProto proxy server and user-triggered Telegram setup link;
- raw TCP fallback to the Telegram DC address catalog.

The implementation remains experimental. Unit tests validate internal protocol
vectors and framing, but no real Telegram login, messaging, media transfer,
reconnect or carrier handover has been verified on a physical device. Telegram
Bot API HTTPS probes are not evidence that the Telegram app's MTProto traffic
works. See the current milestone document for limitations and rollout tests.
