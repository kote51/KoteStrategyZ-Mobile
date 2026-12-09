#!/usr/bin/env python3
"""Regression checks for generated Android service-health failover wiring."""
from pathlib import Path

prepare = Path("scripts/prepare-engine.sh").read_text(encoding="utf-8")
health_patch = Path("scripts/patch-native-health-monitor.py").read_text(encoding="utf-8")
manager = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineManager.kt").read_text(encoding="utf-8")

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

print("KSZ generated service-health failover wiring: OK")
