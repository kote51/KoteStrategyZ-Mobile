#!/usr/bin/env python3
"""Regression checks for DNS health, leak policy, and layered IP diagnostics."""
from pathlib import Path

health = Path("core/src/main/kotlin/com/kotestrategyz/core/DnsResolverHealthController.kt").read_text(encoding="utf-8")
leak = Path("core/src/main/kotlin/com/kotestrategyz/core/DnsLeakProtectionPolicy.kt").read_text(encoding="utf-8")
diagnostics = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnostics.kt").read_text(encoding="utf-8")
activity = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
family = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkFamilyAutoProbe.kt").read_text(encoding="utf-8")
doh = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/DnsOverHttpsTransport.kt").read_text(encoding="utf-8")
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

for item in ["network.getAllByName(host)", "network.socketFactory.createSocket()", "DiagnosticStage.DNS", "DiagnosticStage.TCP", "DiagnosticStage.TLS", "failedStage", "tcpElapsedTotal", "tcpAttempts"]:
    if item not in diagnostics:
        raise SystemExit(f"Layered network diagnostics missing: {item}")
if '"failure_stage" to (item.failedStage?.name ?: "NONE")' not in activity:
    raise SystemExit("Diagnostic event log does not preserve the first failed stage")
for item in ["AddressFamily.IPV4", "AddressFamily.IPV6", "ipv4.count { it.tcp.success }", "ipv6.count { it.tcp.success }"]:
    if item not in family:
        raise SystemExit(f"IPv4/IPv6 family diagnostics missing: {item}")

# Network Lab deliberately probes the physical underlay. Do not silently relabel
# this evidence as proof of the active AWG route.
# Normalize source whitespace so a wrapped KDoc sentence remains readable to this check.
diagnostics_contract = " ".join(diagnostics.replace("*", " ").split())
if "physical network path" not in diagnostics_contract or "does not claim that an app-specific VPN/proxy route works" not in diagnostics_contract:
    raise SystemExit("Network diagnostics must explicitly preserve the physical-underlay boundary")

required_doh = [
    "network.socketFactory.createSocket()",
    'endpointIdentificationAlgorithm = "HTTPS"',
    "DOH_BOOTSTRAP_MUST_BE_IP_LITERAL",
    "DOH_TLS_IDENTITY_REJECTED",
    "DOH_DNS_RESPONSE_MISMATCH",
    "MAX_RESPONSE_BYTES = 65_535",
    "application/dns-message",
]
missing = [f"DoH transport: {item}" for item in required_doh if item not in doh]
if missing:
    raise SystemExit("Missing network-bound DoH safeguards: " + "; ".join(missing))
if "InetAddress.getAllByName" in doh or "KszEventLog" in doh or "Log." in doh:
    raise SystemExit("DoH bootstrap must not use ambient DNS or log query content")

awg_route_policy = Path("core/src/main/kotlin/com/kotestrategyz/core/AwgDnsRoutePolicy.kt").read_text(encoding="utf-8")
awg_controller = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")
if "AwgDnsRoutePolicy.assess(" not in awg_controller or "check(dnsRoute.ready)" not in awg_controller:
    raise SystemExit("AWG connect path does not fail closed when DNS servers are not routed through AllowedIPs")
for token in ["NO_DNS_SERVERS", "DNS_SERVER_NOT_ROUTED", "INVALID_DNS_SERVER", "routes.none { contains(it, address) }"]:
    if token not in awg_route_policy:
        raise SystemExit(f"AWG DNS route policy missing: {token}")

print("KSZ DNS health, leak policy, and IPv4/IPv6 diagnostics foundation: OK")
