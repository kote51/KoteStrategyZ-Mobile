# Telegram kws2 browser control result

Date: 2026-12-11  
Network path: Android phone → AmneziaWG tunnel  
Client: mobile browser  
URL: https://kws2.web.telegram.org/  
Observed result: HTTP 403 Forbidden

## Interpretation

- The hostname resolved sufficiently for the browser to reach an HTTP server.
- The browser completed enough of the HTTPS exchange to receive an HTTP 403 response. This is evidence that browser TCP/TLS/HTTP access to this host works through the tested AmneziaWG path.
- HTTP 403 is an application-layer denial; it is not evidence that the endpoint is unavailable.
- This result does not prove that WebSocket Upgrade or MTProto traffic works.
- It does not prove that the Android app's TLS/socket path is equivalent to the browser's path.

## Diagnostic use

Keep this as a control observation when comparing the app's TLS matrix against browser behavior. If the app continues to time out during TLS handshake while the browser receives HTTP 403, investigate differences in client TLS behavior and socket routing (including SNI, ALPN, TLS extensions, and VPN binding) before concluding that the host is unreachable.

## Follow-up

Compare this observation with the expanded app matrix:
- kws2.web.telegram.org across VPN binding yes/no and default/TLS 1.2 profiles.
- www.cloudflare.com as a control using the same probe implementation.
- Alternate Telegram frontend host probes.

Do not interpret a browser HTTP 403 as a successful WebSocket or MTProto connection.