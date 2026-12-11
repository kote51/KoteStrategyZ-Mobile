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

# Verify the generated native TUN/SOCKS5 patch dispatches TCP flows
# through DNS-derived service workers, while UDP remains on the shared safe route.
native_patch = Path("scripts/prepare-native-routing.py").read_text(encoding="utf-8")
native_route = Path("scripts/native-routing/ksz-route.c").read_text(encoding="utf-8")
for token in [
    "ksz_route_dns_response_from (saddr, buf->payload, (size_t)res)",
    "self->data.route_port = ksz_route_port_for_sockaddr (addr)",
    "upstream_port = (unsigned short)iface->get_route_port (self)",
    "if (!ksz_route_is_worker_port (upstream_port))",
    "ksz_route_mark_unavailable (upstream_port)",
    "hev_socks5_session_udp_get_route_port",
    "ksz_route_clear ();",
]:
    if token not in native_patch:
        raise SystemExit(f"Native service-routing integration missing: {token}")
udp_start = native_patch.index("static int\\nhev_socks5_session_udp_get_route_port")
udp_end = native_patch.index("static HevTask *\\nhev_socks5_session_udp_get_task", udp_start)
if "return 0;" not in native_patch[udp_start:udp_end]:
    raise SystemExit("UDP/QUIC must retain the shared safe-default route until a real UDP relay exists")
for token in ["worker_forced_unavailable[index]", "KSZ_DNS_TTL_MAX_SECONDS", "KSZ_SERVICE_AMBIGUOUS"]:
    if token not in native_route:
        raise SystemExit(f"Native route safety guard missing: {token}")

print("KSZ generated service-health failover and bounded engine recovery wiring: OK")
