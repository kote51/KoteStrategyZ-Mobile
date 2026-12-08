#!/usr/bin/env python3
"""Add isolated-engine active health checks and safe route rollback."""
from pathlib import Path
import sys

root = Path(sys.argv[1]).resolve()
service = root / "app/src/main/java/io/github/dovecoteescapee/byedpi/services/ByeDpiVpnService.kt"
text = service.read_text(encoding="utf-8")

property_marker = "    private var readyServicePorts: Map<ServiceId, Int> = emptyMap()"
if "serviceEngineFailureCounts" not in text:
    if property_marker not in text:
        raise SystemExit("Service route readiness property missing")
    text = text.replace(
        property_marker,
        property_marker + "\n    private val serviceEngineFailureCounts = ConcurrentHashMap<ServiceId, Int>()",
        1,
    )

loop_marker = "            while (true) {\n                for (service in ServiceId.values()) {"
loop_insert = """            while (true) {
                for ((service, routePort) in readyServicePorts.toMap()) {
                    val workerProbe = Socks5ServiceProbe.probe(
                        service = service,
                        profileId = "isolated-${service.name.lowercase()}",
                        proxyHost = "127.0.0.1",
                        proxyPort = routePort,
                        timeoutMillis = 3_500,
                    )
                    if (workerProbe.passed) {
                        serviceEngineFailureCounts.remove(service)
                    } else {
                        val failures = (serviceEngineFailureCounts[service] ?: 0) + 1
                        serviceEngineFailureCounts[service] = failures
                        Log.w(TAG, "KSZ isolated engine ${service.name} probe $failures/2: ${workerProbe.detail}")
                        if (failures >= 2) {
                            KSZServiceEngineManager.stop(this@ByeDpiVpnService, service)
                            readyServicePorts = readyServicePorts - service
                            serviceEngineFailureCounts.remove(service)
                            Log.w(TAG, "KSZ ${service.name} route rolled back to shared SOCKS")
                        }
                    }
                }
                for (service in ServiceId.values()) {"""
if "KSZ isolated engine" not in text:
    if loop_marker not in text:
        raise SystemExit("Service probe loop marker missing")
    text = text.replace(loop_marker, loop_insert, 1)

service.write_text(text, encoding="utf-8")
print("KSZ isolated-engine health rollback patch applied")
