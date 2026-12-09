#!/usr/bin/env python3
"""Regression checks for the generated Android service-health failover wiring."""
from pathlib import Path

source = Path("scripts/prepare-engine.sh").read_text(encoding="utf-8")

required = [
    "val isolatedPort = readyServicePorts[service]",
    "proxyPort = isolatedPort ?: proxyPort",
    'fallbackServiceRoute(service, "SERVICE_PROBE_DEGRADED")',
    "if (service in readyServicePorts)",
    "maybeRunAutoStrategyTrial(service)",
    "TProxyService.TProxySetKszWorkerAvailable(port, false)",
    "KSZServiceEngineManager.stop(this, service)",
]
missing = [item for item in required if item not in source]
if missing:
    raise SystemExit("Missing failover wiring: " + "; ".join(missing))

degraded = source.index('fallbackServiceRoute(service, "SERVICE_PROBE_DEGRADED")')
trial = source.index("maybeRunAutoStrategyTrial(service)", degraded)
if degraded > trial:
    raise SystemExit("Strategy trial must start only after degraded route is disabled")

print("KSZ generated service-health failover wiring: OK")
