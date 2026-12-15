#!/usr/bin/env python3
"""Regression guards for MTProto client-session correlation and one-time cleanup."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
server = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt").read_text(encoding="utf-8")
event_log = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
diagnostics = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnostics.kt").read_text(encoding="utf-8")
activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")

required_server = (
    "private val sessionSequence = AtomicLong(0L)",
    'val sessionId = "mt${sessionSequence.incrementAndGet()}"',
    "handleClient(client, sessionId)",
    "private fun handleClient(client: Socket, sessionId: String)",
    "mtproto_client_handshake_received",
    "mtproto_client_handshake_accepted",
    "mtproto_client_session_started",
    "mtproto_relay_started",
    "mtproto_relay_direction_failed",
    "mtproto_relay_direction_ended",
    "val sessionClosed = AtomicBoolean(false)",
    "sessionClosed.compareAndSet(false, true)",
    "if (running.get() && !sessionClosed.get())",
)
missing = [token for token in required_server if token not in server]
if missing:
    raise SystemExit("MTProto session correlation/cleanup regression: missing " + ", ".join(missing))
if server.count("closeOnce()") < 2:
    raise SystemExit("Both relay directions must use the shared close-once callback")

allowed = event_log.split("private val allowedKeys = setOf(", 1)[1].split(")", 1)[0]
if '"session_id"' not in allowed:
    raise SystemExit("Event journal must preserve the safe MTProto session identifier")
for forbidden in ('"private_key"', '"preshared_key"', '"password"', '"token"', '"secret"', '"authorization"'):
    if forbidden in allowed:
        raise SystemExit(f"Sensitive event metadata key must not be allow-listed: {forbidden}")

# Preserve the useful layered TCP diagnostics from the earlier implementation.
for token in (
    "val tcpAttempts: Int = 0",
    "var tcpElapsedTotal = 0L",
    "tcpAttempts++",
    "tcpElapsedTotal += SystemClock.elapsedRealtime() - tcpStart",
    "tcp = DiagnosticStep(false, tcpElapsedTotal, lastTcpError)",
    "tcpAttempts = tcpAttempts",
):
    if token not in diagnostics:
        raise SystemExit(f"Layered TCP diagnostics regressed: {token}")
if '"tcp_attempts" to if (stage == "TCP") item.tcpAttempts.toString() else "0"' not in activity:
    raise SystemExit("Network Lab no longer exports TCP attempt counts")
if '.append(item.tcpAttempts).append(" попыток)")' not in activity:
    raise SystemExit("Network Lab no longer displays TCP attempt counts")

print("KSZ MTProto session correlation, close-once cleanup, and layered diagnostics: OK")
