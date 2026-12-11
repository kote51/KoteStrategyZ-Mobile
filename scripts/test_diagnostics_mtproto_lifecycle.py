#!/usr/bin/env python3
"""Regression guards for layered diagnostics, MTProto health, and engine lifecycle."""
from pathlib import Path

root = Path(".")

diagnostics = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnostics.kt").read_text(encoding="utf-8")
activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
probe = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyHealthProbe.kt").read_text(encoding="utf-8")
relay_service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
engine_host = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineHost.kt").read_text(encoding="utf-8")
server = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt").read_text(encoding="utf-8")

# A failed TCP stage must retain measured time and the number of attempted addresses.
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
if '"tcp_attempts" to item.tcpAttempts.toString()' not in activity:
    raise SystemExit("Network Lab does not export TCP attempt counts")
if "item.tcpAttempts} попыток" not in activity:
    raise SystemExit("Network Lab report does not display TCP attempt counts")

# MTProto is healthy only after a cryptographically checked Telegram resPQ response.
for token in [
    "MtProtoPlainProbe.isResPq(decoded, transport, nonce)",
    "MTPROTO_LOCAL_RELAY_RESPQ_OK",
    "remainingTimeout(deadline)",
]:
    if token not in probe:
        raise SystemExit(f"MTProto end-to-end probe is missing: {token}")

# The relay listener has an independent watchdog and periodic upstream health probe.
for token in [
    "if (relay?.isRunning() != true)",
    'restartListener(settings, "WATCHDOG_LISTENER_DOWN")',
    "SystemClock.elapsedRealtime() - lastProbeAt >= 20_000L",
    "runHealthProbe(settings)",
    "networkCallback?.let { callback -> runCatching { connectivity?.unregisterNetworkCallback(callback) } }",
    "scope.cancel()",
]:
    if token not in relay_service:
        raise SystemExit(f"MTProto relay lifecycle guard is missing: {token}")

# Repeated Android start intents must not create concurrent MTProto listeners.
for token in [
    "startInProgress.compareAndSet(false, true)",
    "START_ALREADY_IN_PROGRESS",
    "finally {",
    "startInProgress.set(false)",
    "shuttingDown = true",
]:
    if token not in relay_service:
        raise SystemExit(f"MTProto duplicate-start/lifecycle guard is missing: {token}")

# Service workers must have bounded recovery, honor manual stop, and clean native state.
for token in [
    "ConnectionRecoveryPolicy(maxRetries = 5)",
    "manualStopRequested",
    "recoveryJob?.cancel()",
    "if (uptimeMs >= 60_000L) recoveryState = RecoveryState()",
    "engine_recovery_exhausted",
    "runCatching { active.stopProxy() }",
    "runCatching { engineJob?.join() }",
    "engine = null",
    "engineJob = null",
]:
    if token not in engine_host:
        raise SystemExit(f"Service engine lifecycle guarantee is missing: {token}")

# Client relay sessions must retain one-time close semantics and correlation.
for token in [
    "val sessionClosed = AtomicBoolean(false)",
    "sessionClosed.compareAndSet(false, true)",
    "closeOnce()",
    "mtproto_client_handshake_accepted",
    "mtproto_relay_started",
]:
    if token not in server:
        raise SystemExit(f"MTProto client-session lifecycle guarantee is missing: {token}")

print("KSZ diagnostics, MTProto end-to-end probe, and lifecycle guards: OK")
