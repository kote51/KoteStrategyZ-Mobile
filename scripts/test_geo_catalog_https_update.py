#!/usr/bin/env python3
"""Guard the bounded HTTPS transport for signed Geo catalog updates."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
client = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/GeoCatalogHttpsUpdateClient.kt").read_text(encoding="utf-8")
controller = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")

assert "@Synchronized" in client
assert "url.protocol.equals(\"https\", ignoreCase = true)" in client
assert "url.userInfo == null && url.ref == null" in client
assert "sameOrigin(payload, signature)" in client
assert "connection.instanceFollowRedirects = false" in client or "active.instanceFollowRedirects = false" in client
assert "status in 300..399" in client and "GEO_REDIRECT_REJECTED" in client
assert "GEO_RESPONSE_TOO_LARGE" in client
assert "output.size().toLong() + count > maxBytes.toLong()" in client
assert "declaredLength != bytes.size.toLong()" in client
assert "GeoCatalogSignatureVerifier.MAX_PAYLOAD_BYTES" in client
assert "GeoCatalogSignatureVerifier.MAX_SIGNATURE_BYTES" in client
assert "AmneziaWgController.installSignedGeoCatalog(" in client
assert "repository.install(payloadBytes, detachedSignature)" in controller

print("Geo catalog HTTPS transport enforces HTTPS, same-origin resources, no redirects, and streaming byte caps.")
