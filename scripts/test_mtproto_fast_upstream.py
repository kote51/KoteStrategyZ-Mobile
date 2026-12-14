import re
#!/usr/bin/env python3
"""Contract tests for the MTProto low-latency upstream path."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
server = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt").read_text(encoding="utf-8")
connector = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoTlsWebSocketConnector.kt").read_text(encoding="utf-8")
store = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoLastGoodRouteStore.kt").read_text(encoding="utf-8")
service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
event_log = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
health = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyHealthProbe.kt").read_text(encoding="utf-8")
physical_route = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoPhysicalNetworkRoute.kt").read_text(encoding="utf-8")

# DIRECT_ONLY prefers Android's active default only when it is a validated
# physical Network. If the active default is a VPN, fallback is permitted only
# when exactly one validated physical underlay exists; never guess Wi-Fi vs SIM.
for required in (
    "fun selectDefaultValidated(connectivity: ConnectivityManager)",
    "val active = connectivity.activeNetwork",
    "isValidatedPhysical(activeCaps)",
    "if (candidates.size != 1) throw java.io.IOException(\"MTPROTO_DIRECT_NETWORK_AMBIGUOUS\")",
    "if (candidates.isEmpty()) throw java.io.IOException(\"MTPROTO_DIRECT_NETWORK_UNAVAILABLE\")",
    "if (candidates.size != 1) throw java.io.IOException(\"MTPROTO_DIRECT_NETWORK_AMBIGUOUS\")",
    "candidates.single()",
    "caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)",
    "!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)",
    "network.getAllByName(host)",
    "network.bindSocket(socket)",
    "connectivity.getLinkProperties(network)",
):
    if required not in physical_route:
        raise SystemExit(f"Physical MTProto route must remain pinned and fail-closed: {required}")
for method, required in (
    ("fun resolveHost(host: String)", "requireStillValidated()"),
    ("fun bindSocket(socket: Socket)", "requireStillValidated()"),
    ("fun verifySocketSource(socket: Socket)", "requireStillValidated()"),
    ("fun isReady()", "requireStillValidated()"),
):
    method_start = physical_route.index(method)
    method_end = physical_route.find("\n    }", method_start)
    method_body = physical_route[method_start:method_end if method_end >= 0 else len(physical_route)]
    if required not in method_body:
        raise SystemExit(f"Physical route must revalidate before {method.split('(')[0]}")

for forbidden in ("InetAddress.getAllByName", "SocketFactory.getDefault"):
    if forbidden in physical_route:
        raise SystemExit(f"Physical MTProto route must not use an unbound default-network API: {forbidden}")

if "MTPROTO_DIRECT_ROUTE_UNAVAILABLE_OR_AMBIGUOUS" not in service:
    raise SystemExit("DIRECT_ONLY must surface unavailable/ambiguous physical-route failure")
if "physicalNetworkBindingVerified = physical != null" not in service:
    raise SystemExit("Route policy must require a concrete physical Network binding")

start = server.index("private fun connectRelay(")
end = server.index("private fun openCandidateSession(", start)
client_path = server[start:end]

for forbidden in ("probeCandidate(", "probeWebSocketTargetsSequential(", "probeWebSocketTargetsStaggered("):
    if forbidden in client_path:
        raise SystemExit(f"Per-client MTProto probe remains in the upstream path: {forbidden}")
for required in (
    "MtProtoLastGoodRouteStore.load(eventContext, route.dcId)",
    "openLastGood(cached)",
    "preconnectedTransport = winner.transport",
    "MtProtoLastGoodRouteStore.save(",
    '"stage" to "last_good_cache"',
    '"stage" to "websocket_upgrade"',
    "preconnectedTransport = winner.transport",
    "MtProtoLastGoodRouteStore.save(",
    '"stage" to "last_good_cache"',
    '"stage" to "websocket_upgrade"',
):
    if required not in client_path:
        raise SystemExit(f"Fast upstream path missing: {required}")

if not re.search(r"raceWebSocketCandidates\(\s*route,\s*targets,\s*bypassNegativeCache\s*=\s*admission\.halfOpen", client_path):
    raise SystemExit("Fast upstream path must retain the bounded half-open WSS cache bypass")
race_start = server.index("private fun raceWebSocketCandidates(")
race_end = server.index("private fun openCandidateSession(", race_start)
race = server[race_start:race_end]
for required in ("take(3)", "index * 250L", "connector.connect(host = target.host", "claimed.compareAndSet(false, true)"):
    if required not in race:
        raise SystemExit(f"Candidate race contract missing: {required}")

if "const val TTL_MS = 10 * 60 * 1000L" not in store or "System.currentTimeMillis()" not in store:
    raise SystemExit("lastGood must persist per DC with a ten-minute wall-clock TTL")
for key in ('"host"', '"ip"', '"transport"', '"time"'):
    if key not in store:
        raise SystemExit(f"lastGood persistence omits {key}")

for required in (
    'stage in setOf("tcp_connect", "tls_handshake")',
    "error is SocketTimeoutException",
    "hostname verification",
    "MtProtoWsFailureCache.isFailed(eventContext, dcId, host, addressText)",
    "remainingTimeout(deadline)",
    "MTPROTO_WS_TOTAL_DEADLINE_EXCEEDED",
    "FAILURE_WINDOW_MS = 60_000L",
    "BLOCK_MS = 120_000L",
    "WSS_FAILURE_THRESHOLD = 3",
    "const val MAX_ENTRIES = 128",
    "fun markSucceeded(context: Context?, dcId: Int, host: String, address: String)",
    "networkKey(context)",
    "underlay-",
):
    if required not in connector:
        raise SystemExit(f"WSS timeout/negative-cache contract missing: {required}")
if 'host.lowercase(java.util.Locale.US)' not in connector or '|dc=$dcId|wss|' not in connector:
    raise SystemExit("Negative cache must key DC+host+IP+network+transport")

for required in (
    'record("mtproto_client_connected"',
    'record("mtproto_client_upstream_ready"',
    'record("mtproto_client_closed_before_upstream"',
    'record("mtproto_client_session_closed", details = mapOf(',
    '"duration_ms" to (android.os.SystemClock.elapsedRealtime() - sessionStartedAtMs)',
    '"wait_ms" to upstreamWaitMs.toString()',
    '"waited_ms" to waited.toString()',
    "client.soTimeout = 0",
):
    if required not in server:
        raise SystemExit(f"Client hold-open / timing log missing: {required}")
if '"waited_ms"' not in event_log or '"wait_ms"' not in event_log:
    raise SystemExit("Event log allow-list must include wait_ms and waited_ms")
if ">= 30_000L" not in service:
    raise SystemExit("Background health probe interval must be 30 seconds")
if "server.probeUpstream(2, perDcTimeout)" not in service or "server.probeUpstream(4, perDcTimeout)" not in service:
    raise SystemExit("Background MTProto resPQ health probes must cover DC2 and DC4")

handover_start = service.index("private fun onUnderlayNetworkChanged(")
handover_end = service.index("@Synchronized", handover_start)
handover = service[handover_start:handover_end]
if "MtProtoLastGoodRouteStore.clearAll(applicationContext)" not in handover:
    raise SystemExit("Underlay handover must invalidate last-good WSS IPs before route reselection")
if '"reason" to "underlay_network_changed"' not in handover:
    raise SystemExit("Last-good route invalidation must be recorded in the event log")
invalidate_at = handover.index("relay?.invalidateUpstreamSessions()") if "relay?.invalidateUpstreamSessions()" in handover else -1
breaker_reset_at = handover.index('relay?.resetUpstreamCircuitBreaker("underlay_network_changed")') if 'relay?.resetUpstreamCircuitBreaker("underlay_network_changed")' in handover else -1
if invalidate_at < 0 or breaker_reset_at < 0 or invalidate_at > breaker_reset_at:
    raise SystemExit("Underlay handover must close existing Telegram sessions before resetting route state")
if "mtproto_handover_sessions_invalidated" not in handover:
    raise SystemExit("Underlay handover must record how many stale Telegram sessions were closed")
invalidate_body_start = server.index("fun invalidateUpstreamSessions()")
invalidate_body_end = server.index("private fun handleClient(", invalidate_body_start)
invalidate_body = server[invalidate_body_start:invalidate_body_end]
if "upstreamInvalidated.set(true)" not in invalidate_body or "upstreamGeneration.incrementAndGet()" not in invalidate_body:
    raise SystemExit("Handover must fence new and in-flight upstream connects before waiting on route selection")
connect_start = server.index("private fun connectRelay(")
connect_end = server.index("private data class ConnectedWebSocketCandidate", connect_start)
connect_body = server[connect_start:connect_end]
if 'if (upstreamInvalidated.get()) throw IOException("MTPROTO_UNDERLAY_RECOVERY_IN_PROGRESS")' not in connect_body:
    raise SystemExit("Old relay must reject new clients until its listener is replaced for the new underlay")
if "relaySelectionLock.lock()" not in invalidate_body or "MtProtoLastGoodRouteStore.clearAll(eventContext)" not in invalidate_body:
    raise SystemExit("Handover must serialize cache invalidation with in-flight route selection")
if "expectedGeneration = upstreamGeneration.get()" not in connect_body or "ensureCurrentGeneration()" not in connect_body:
    raise SystemExit("In-flight upstream connects must reject stale underlay generations before publishing routes")
if handover.index("relay?.invalidateUpstreamSessions()") > handover.index("MtProtoLastGoodRouteStore.clearAll(applicationContext)"):
    raise SystemExit("Persistent last-good cache must be cleared after the relay generation fence")
if "val recoveryGeneration = synchronized(underlayRecoveryStateLock)" not in handover or "underlayChangeGeneration.incrementAndGet()" not in handover:
    raise SystemExit("Every underlay callback must advance the service recovery generation under the shared state lock")
if handover.count("underlayChangeGeneration.get() != recoveryGeneration") < 4:
    raise SystemExit("Stale handover recovery must be rejected before restart and health publication")
if "mtproto_handover_recovery_superseded" not in handover or '"recovery_generation" to recoveryGeneration.toString()' not in handover:
    raise SystemExit("Rapid handover supersession must be visible in the event journal")
if "private val underlayRecoveryStateLock = Any()" not in service:
    raise SystemExit("MTProto handover generation and health publication need a shared state lock")
if "if (relay != null)" not in handover or "Do not overwrite STARTING with RECOVERING before a relay exists" not in handover:
    raise SystemExit("Network callbacks during service startup must preserve the STARTING state")
if "synchronized(underlayRecoveryStateLock)" not in handover:
    raise SystemExit("Underlay callbacks and recovery status publication must be serialized")
if "val healthPublished = synchronized(underlayRecoveryStateLock)" not in handover or '"stage" to "health_publish"' not in handover:
    raise SystemExit("A superseded handover must not publish READY/DEGRADED for an old route")
if "val failurePublished = synchronized(underlayRecoveryStateLock)" not in handover or '"stage" to "failure_publish"' not in handover:
    raise SystemExit("A superseded handover must not publish a stale recovery error")
if "lastUnderlayRecoveryAt" in handover or "lastUnderlayRecoveryAt" in service:
    raise SystemExit("Time-throttle must not discard the newest underlay recovery request")
if "write(init + firstPacket)" not in health or "MtProtoPlainProbe.isResPq(decoded, transport, nonce)" not in health:
    raise SystemExit("Background health probe must send init+req_pq and verify nonce-matched resPQ")
probe_start = server.index("fun probeUpstream(dcId: Int")
probe_end = server.index("fun activeClientCount()", probe_start)
background_probe = server[probe_start:probe_end]
for required in ("MtProtoProbeHandshake.create(", "MtProtoPlainProbe.buildReqPq(", "MtProtoPlainProbe.isResPq(", "mtproto_candidate_probe_succeeded"):
    if required not in background_probe:
        raise SystemExit(f"Background-only upstream protocol verification missing: {required}")

print("MTProto fast upstream, lastGood cache, candidate race and background probe: OK")
