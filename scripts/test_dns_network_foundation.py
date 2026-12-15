#!/usr/bin/env python3
"""Regression checks for DNS health, leak policy, and layered IP diagnostics."""
from pathlib import Path

health = Path("core/src/main/kotlin/com/kotestrategyz/core/DnsResolverHealthController.kt").read_text(encoding="utf-8")
leak = Path("core/src/main/kotlin/com/kotestrategyz/core/DnsLeakProtectionPolicy.kt").read_text(encoding="utf-8")
diagnostics = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnostics.kt").read_text(encoding="utf-8")
activity = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
prepare = Path("scripts/prepare-engine.sh").read_text(encoding="utf-8")
family = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkFamilyAutoProbe.kt").read_text(encoding="utf-8")
network_snapshot = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkSnapshot.kt").read_text(encoding="utf-8")
network_activity = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
health_test = Path("core/src/test/kotlin/com/kotestrategyz/core/DnsResolverHealthControllerTest.kt").read_text(encoding="utf-8")
leak_test = Path("core/src/test/kotlin/com/kotestrategyz/core/DnsLeakProtectionPolicyTest.kt").read_text(encoding="utf-8")

required_health = [
    "failuresBeforeUnhealthy",
    "successesBeforeRecovery",
    "retryAfterMillis",
    "pinnedProviderId",
    "COOLDOWN_EXPIRED_RETRY",
    "resetNetworkState()",
    "activeStatus != ResolverHealthStatus.HEALTHY",
]
missing = [f"DNS health: {item}" for item in required_health if item not in health]
if missing:
    raise SystemExit("Missing DNS health/failover guarantees: " + "; ".join(missing))

required_leak = [
    "tunnel == DnsTunnelState.UP && routeEvidence == DnsRouteEvidence.VERIFIED_AWG",
    "DnsPacketAction.FORWARD_THROUGH_AWG",
    "DnsPacketAction.BLOCK",
    "DnsPacketAction.ALLOW_DEGRADED",
]
missing = [f"DNS leak policy: {item}" for item in required_leak if item not in leak]
if missing:
    raise SystemExit("Missing DNS route guard semantics: " + "; ".join(missing))

if "unhealthyProviderIsRetriedOnlyAfterCooldownAndNeedsRecoverySamples" not in health_test:
    raise SystemExit("DNS health cooldown/recovery regression test is missing")
if "manualPinNeverFallsThroughToAnotherResolver" not in health_test:
    raise SystemExit("DNS manual pin regression test is missing")
if "failClosedBlocksUnknownPhysicalAndUnavailableTunnel" not in leak_test:
    raise SystemExit("DNS fail-closed regression test is missing")

for item in ["network.getAllByName(host)", "network.socketFactory.createSocket()", "DiagnosticStage.DNS", "DiagnosticStage.TCP", "DiagnosticStage.TLS", "failedStage"]:
    if item not in diagnostics:
        raise SystemExit(f"Layered network diagnostics missing: {item}")
if '"failure_stage" to (item.failedStage?.name ?: "NONE")' not in activity:
    raise SystemExit("Diagnostic event log does not preserve the first failed stage")
for item in ["AddressFamily.IPV4", "AddressFamily.IPV6", "ipv4.count { it.tcp.success }", "ipv6.count { it.tcp.success }"]:
    if item not in family:
        raise SystemExit(f"IPv4/IPv6 family diagnostics missing: {item}")
for item in ["Executors.newFixedThreadPool", "executor.invokeAll(probeTasks)", "executor.shutdownNow()"]:
    if item not in family:
        raise SystemExit(f"Parallel bounded IPv4/IPv6 probing missing: {item}")
for token in ("var tcpElapsedTotal = 0L", "tcpElapsedTotal += SystemClock.elapsedRealtime() - tcpStart", "tcpAttempts++", "tcpAttempts = tcpAttempts"):
    if token not in diagnostics:
        raise SystemExit(f"Failed TCP probes must retain cumulative latency and address attempts: {token}")

# Network Lab deliberately probes the physical underlay. Do not silently relabel
# this evidence as proof of the active AWG route.
# Normalize source whitespace so a wrapped KDoc sentence remains readable to this check.
diagnostics_contract = " ".join(diagnostics.replace("*", " ").split())
if "physical network path" not in diagnostics_contract or "does not claim that an app-specific VPN/proxy route works" not in diagnostics_contract:
    raise SystemExit("Network diagnostics must explicitly preserve the physical-underlay boundary")

for item in [
    "Самопроверка и восстановление MTProto",
    "AmneziaMtProtoRelayService.recover(this@NetworkDiagnosticsActivity)",
    "Конфигурации не меняются. В AWG_ONLY прямой обход не включается.",
]:
    if item not in activity:
        raise SystemExit(f"Diagnostics self-repair control is missing: {item}")

for item in [
    "private fun setConnectionIndicator(color: Int, message: String)",
    "successfulTlsHosts", "successfulTcpHosts", "totalTestedHosts",
    "greenThreshold", "warningThreshold",
    "setConnectionIndicator(Color.rgb(22, 163, 74)",
    "setConnectionIndicator(Color.rgb(255, 181, 71)",
    "setConnectionIndicator(Color.rgb(220, 38, 38)",
    "Качество физической сети: ожидает проверки",
]:
    if item not in activity:
        raise SystemExit(f"Physical network health indicator is missing: {item}")

if "private fun appendFamilyReport(" not in activity:
    raise SystemExit("Diagnostic report must render IPv4 and IPv6 with the same per-stage detail")
for item in ['Маршруты AWG не изменялись; автоматического обхода VPN нет.', 'ПЕРВЫЙ СБОЙ:', 'item.dns.elapsedMillis', 'item.tcp.elapsedMillis', 'item.tls.elapsedMillis']:
    if item not in activity:
        raise SystemExit("Diagnostic report is missing latency/failure/route boundary: " + item)

if 'ksz_ip_family_apply_automatically", false' not in activity:
    raise SystemExit("DPI IP-family auto-apply must be opt-in and disabled by default")
if 'Автоприменение только к DPI (AmneziaWG не меняется)' not in activity:
    raise SystemExit("IP-family auto-apply scope must be explicit in the UI")
if 'applyFamilyAutomatically && isSolePhysicalNetwork && selectedFamily != null && result.decision.changed' not in prepare:
    raise SystemExit("Automatic DPI IP-family changes must require explicit user opt-in and a sole validated physical network")
if prepare.count("minSdk = 28") != 2 or "minSdk = 24" in prepare:
    raise SystemExit("Android 9 / API 28 minimum SDK policy regressed")


# Handover monitor contract: observe physical networks only, remove lost networks,
# and never treat diagnostics profile selection as an automatic AWG route change.
for token in [
    "registerNetworkCallback(request, callback)",
    "connectivity.unregisterNetworkCallback(callback)",
    "override fun onAvailable(network: Network) = refresh(network)",
    "override fun onLost(network: Network)",
    "current.remove(network.hashCode())",
    "capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)",
    "if (snapshot.validated && (snapshot.hasIpv4 || snapshot.hasIpv6))",
]:
    if token not in network_snapshot:
        raise SystemExit(f"Physical network handover monitor contract missing: {token}")
if '"apply" to "selection_only_no_route_change"' not in network_activity:
    raise SystemExit("Network profile observation must not silently mutate active AWG routes")
if "startNetworkProfileMonitor()" not in network_activity:
    raise SystemExit("Diagnostics activity must start its physical network monitor")

print("KSZ DNS health, leak policy, and IPv4/IPv6 diagnostics foundation: OK")
