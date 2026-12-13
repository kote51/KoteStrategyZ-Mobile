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

readiness_start = host.index("val ready = waitForSocksReady(engineJob)")
readiness_end = host.index("private fun serviceSni()", readiness_start)
readiness_block = host[readiness_start:readiness_end]
if "engine_readiness_timeout" not in readiness_block or "engine?.stopProxy()" not in readiness_block:
    raise SystemExit("A worker that never opens SOCKS must be stopped to enter bounded recovery")
if readiness_block.index("engine_readiness_timeout") > readiness_block.index("engine?.stopProxy()"):
    raise SystemExit("Readiness timeout must be recorded before stopping the native worker")
if "activeProfileId == profileId && !manualStopRequested" not in readiness_block:
    raise SystemExit("Readiness watchdog must not stop a replaced or manually stopped worker")
if "engine_socks_not_ready" not in readiness_block:
    raise SystemExit("A worker that exits before SOCKS readiness must be recorded")

print("KSZ generated service-health failover and bounded engine recovery wiring: OK")
