#!/usr/bin/env python3
"""Regression checks for generated Android service-health failover wiring."""
from pathlib import Path

prepare = Path("scripts/prepare-engine.sh").read_text(encoding="utf-8")
health_patch = Path("scripts/patch-native-health-monitor.py").read_text(encoding="utf-8")
manager = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineManager.kt").read_text(encoding="utf-8")
host = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineHost.kt").read_text(encoding="utf-8")

required_prepare = [
    "val isolatedPort = readyServicePorts[service]",
    "proxyPort = isolatedPort ?: proxyPort",
    'fallbackServiceRoute(service, "SERVICE_PROBE_DEGRADED")',
    "if (service in readyServicePorts)",
    "maybeRunAutoStrategyTrial(service)",
]
required_patch = [
    "private fun fallbackServiceRoute(",
    "TProxyService.TProxySetKszWorkerAvailable(port, false)",
    "KSZServiceEngineManager.stop(this, service)",
]
missing = [f"prepare-engine: {item}" for item in required_prepare if item not in prepare]
missing += [f"health patch: {item}" for item in required_patch if item not in health_patch]
if missing:
    raise SystemExit("Missing failover wiring: " + "; ".join(missing))

degraded = prepare.index('fallbackServiceRoute(service, "SERVICE_PROBE_DEGRADED")')
trial = prepare.index("maybeRunAutoStrategyTrial(service)", degraded)
if degraded > trial:
    raise SystemExit("Strategy trial must start only after degraded route is disabled")

if 'python3 scripts/patch-native-health-monitor.py "$ENGINE_DIR"' not in prepare:
    raise SystemExit("Health-monitor patch is not invoked by the build preparation script")

if "val launched = profiles.mapValues { (_, profile) -> start(context, profile) }" not in manager:
    raise SystemExit("Service workers are not launched independently")
if "stopAll(context)" in manager[manager.index("suspend fun startAndVerify"):manager.index("suspend fun applyAndVerify")]:
    raise SystemExit("A failed service worker must not stop all healthy workers")

stop_start = manager.index("    fun stop(context: Context, service: ServiceId): Boolean")
stop_end = manager.index("    fun stopAll(context: Context)", stop_start)
stop_body = manager[stop_start:stop_end]
if "context.stopService(" not in stop_body or "context.startService(" in stop_body:
    raise SystemExit("Stopping a worker must not start an inactive Android service")
if "targets.keys.forEach { stop(context, it) }" not in manager:
    raise SystemExit("stopAll must use stopService so inactive workers are not instantiated")

required_recovery = [
    "ConnectionRecoveryPolicy(maxRetries = 5)",
    "engine_recovery_scheduled",
    "engine_recovery_attempt",
    "engine_recovery_exhausted",
    "ENGINE_RECOVERING",
    "ENGINE_RECOVERY_EXHAUSTED",
]
missing_recovery = [item for item in required_recovery if item not in host]
if missing_recovery:
    raise SystemExit("Missing Android engine recovery wiring: " + "; ".join(missing_recovery))
if "ENGINE_RECOVERING" not in manager or "timeoutMillis: Long = 45_000" not in manager:
    raise SystemExit("Engine manager does not wait for bounded automatic recovery")

if host.count("awaitSocksReadyOrStop(profileId, engineJob)") < 2:
    raise SystemExit("Both initial and duplicate starts must share the SOCKS readiness watchdog")
watchdog_start = host.index("private suspend fun awaitSocksReadyOrStop(")
watchdog_end = host.index("private suspend fun waitForSocksReady(", watchdog_start)
watchdog = host[watchdog_start:watchdog_end]
required_watchdog = [
    "engine_readiness_timeout",
    "engine?.stopProxy()",
    "activeProfileId == profileId && !manualStopRequested",
    "READINESS_TIMEOUT_MS.toString()",
]
missing_watchdog = [item for item in required_watchdog if item not in watchdog]
if missing_watchdog:
    raise SystemExit("Missing guarded SOCKS readiness watchdog behavior: " + "; ".join(missing_watchdog))
wait_start = watchdog_end
wait_end = host.index("private suspend fun stopEngine()", wait_start)
wait_body = host[wait_start:wait_end]
if "READINESS_TIMEOUT_MS" not in wait_body or "elapsedRealtime()" not in wait_body:
    raise SystemExit("SOCKS readiness must use an elapsed-time deadline, not a retry-count approximation")
if "socket.soTimeout = timeoutMs" not in wait_body or "connect(InetSocketAddress(\"127.0.0.1\", listenPort), timeoutMs)" not in wait_body:
    raise SystemExit("SOCKS connect and handshake reads must be bounded by the remaining deadline")
if "private const val READINESS_TIMEOUT_MS = 10_000L" not in host:
    raise SystemExit("SOCKS readiness deadline must remain bounded to 10 seconds")

print("KSZ generated service-health failover and bounded engine recovery wiring: OK")
