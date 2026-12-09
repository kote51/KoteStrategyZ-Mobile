#!/usr/bin/env python3
"""Wire service health probes to the actual selected per-service TUN route."""
from pathlib import Path
import sys

root = Path(sys.argv[1]).resolve()
service = root / "app/src/main/java/io/github/dovecoteescapee/byedpi/services/ByeDpiVpnService.kt"
text = service.read_text(encoding="utf-8")

old_probe = """                    val result = Socks5ServiceProbe.probe(
                        service, profileId = profileId, proxyHost = proxyHost, proxyPort = proxyPort
                    )"""
new_probe = """                    // Measure the path that actually carries this service. A shared
                    // proxy probe cannot detect a dead/degraded isolated worker.
                    val isolatedPort = readyServicePorts[service]
                    val profileId = if (isolatedPort != null) {
                        safeStrategyController.activeProfile(service)?.id ?: "isolated"
                    } else {
                        proxyPreferences.getString("ksz_auto_active_profile", "manual") ?: "manual"
                    }
                    val result = Socks5ServiceProbe.probe(
                        service,
                        profileId = profileId,
                        proxyHost = if (isolatedPort == null) proxyHost else "127.0.0.1",
                        proxyPort = isolatedPort ?: proxyPort,
                    )"""
if old_probe in text:
    text = text.replace(old_probe, new_probe, 1)
elif "val isolatedPort = readyServicePorts[service]" in text and "proxyPort = isolatedPort ?: proxyPort" in text:
    pass  # The prepare script already inserted the complete active-route probe.
else:
    raise SystemExit("Service health probe call marker missing or incompatible")
if old_probe not in text:
    raise SystemExit("Service health probe call marker missing")
text = text.replace(old_probe, new_probe, 1)

if "private fun fallbackServiceRoute(" not in text:
    marker = "    private fun startForeground() {"
    helper = """    private fun fallbackServiceRoute(service: ServiceId, reason: String) {
        val port = configuredServicePorts[service] ?: return
        runCatching { TProxyService.TProxySetKszWorkerAvailable(port, false) }
            .onFailure { Log.w(TAG, "Could not disable native route for ${service.name}", it) }
        KSZServiceEngineManager.stop(this, service)
        readyServicePorts = readyServicePorts - service
        Log.w(TAG, "KSZ ${service.name} route rolled back to shared SOCKS: $reason")
    }

"""
    if marker not in text:
        raise SystemExit("VPN foreground marker missing for safe fallback helper")
    text = text.replace(marker, helper + marker, 1)

service.write_text(text, encoding="utf-8")
print("KSZ service health probes now follow the active route")
