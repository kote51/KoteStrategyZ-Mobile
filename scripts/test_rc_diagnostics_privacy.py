#!/usr/bin/env python3
"""Focused regression checks for the RC diagnostics/privacy slice."""
from pathlib import Path

root = Path(".")
log = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
diagnostics = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnostics.kt").read_text(encoding="utf-8")
activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")

for token in [
    "MAX_BYTES = 128 * 1024",
    "KEEP_BYTES = 96 * 1024",
    "proxy-authorization|api.?key|access.?key",
    "Bearer=[REDACTED]",
    "[LOCAL_IP]",
    '"tcp_attempts"',
    '"failure_stage"',
]:
    if token not in log:
        raise SystemExit(f"Event journal privacy/evidence regression: missing {token}")

for token in [
    "val tcpAttempts: Int = 0",
    "var tcpElapsedTotal = 0L",
    "tcpAttempts++",
    "tcpElapsedTotal += SystemClock.elapsedRealtime() - tcpStart",
    "tcp = DiagnosticStep(false, tcpElapsedTotal, lastTcpError)",
    "tcpAttempts = tcpAttempts",
]:
    if token not in diagnostics:
        raise SystemExit(f"Layered diagnostics lost TCP failure evidence: {token}")

for token in [
    'text = "Security Center"',
    "VpnService.prepare(this)",
    "AmneziaWgController.isTunnelUp()",
    "keyguard?.isDeviceSecure == true",
    "ApplicationInfo.FLAG_DEBUGGABLE",
    "logBytes <= 128L * 1024L",
    "DNS leak protection: NOT VERIFIED",
    "AWG split routing: NOT VERIFIED",
    '"tcp_attempts" to item.tcpAttempts.toString()',
    "item.tcpAttempts} попыток",
    "Предыдущий отчёт заменён",
]:
    if token not in activity:
        raise SystemExit(f"Security Center / Network Lab regression: missing {token}")

if 'lines.joinToString("\\n")' in activity:
    raise SystemExit("Security Center must render actual line breaks")

print("KSZ RC diagnostics/privacy checks passed")
