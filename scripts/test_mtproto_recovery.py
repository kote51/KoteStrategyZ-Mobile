#!/usr/bin/env python3
import re
"""Regression checks for MTProto listener recovery and dynamic TUN route recovery."""
from pathlib import Path

native = Path("scripts/prepare-native-routing.py").read_text(encoding="utf-8")
prepare = Path("scripts/prepare-engine.sh").read_text(encoding="utf-8")
server = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt").read_text(encoding="utf-8")
probe = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/Socks5ServiceProbe.kt").read_text(encoding="utf-8")
relay_probe = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyHealthProbe.kt").read_text(encoding="utf-8")

required_native = [
    "configuredServicePorts = mapOf(",
    "configuredServicePorts.values.forEach { port -> TProxyService.TProxySetKszWorkerAvailable(port, false) }",
    "readyServicePorts.values.forEach { port -> TProxyService.TProxySetKszWorkerAvailable(port, true) }",
    "ksz-youtube-port: ${configuredServicePorts[ServiceId.YOUTUBE] ?: 0}",
    "ksz-discord-port: ${configuredServicePorts[ServiceId.DISCORD] ?: 0}",
    "ksz-telegram-port: ${configuredServicePorts[ServiceId.TELEGRAM] ?: 0}",
    "ksz-openai-port: ${configuredServicePorts[ServiceId.OPENAI] ?: 0}",
    "ksz-gemini-port: ${configuredServicePorts[ServiceId.GEMINI] ?: 0}",
    "ksz-claude-port: ${configuredServicePorts[ServiceId.CLAUDE] ?: 0}",
    "ksz-deepseek-port: ${configuredServicePorts[ServiceId.DEEPSEEK] ?: 0}",
    "ksz-threads-port: ${configuredServicePorts[ServiceId.THREADS] ?: 0}",
    "ksz-reddit-port: ${configuredServicePorts[ServiceId.REDDIT] ?: 0}",
    "ksz-vimeo-port: ${configuredServicePorts[ServiceId.VIMEO] ?: 0}",
]
missing = [f"native TUN: {item}" for item in required_native if item not in native]
if missing:
    raise SystemExit("Missing TUN recovery wiring: " + "; ".join(missing))

disabled = native.index("configuredServicePorts.values.forEach { port -> TProxyService.TProxySetKszWorkerAvailable(port, false) }")
enabled = native.index("readyServicePorts.values.forEach { port -> TProxyService.TProxySetKszWorkerAvailable(port, true) }")
if disabled > enabled:
    raise SystemExit("All isolated routes must be disabled before only verified workers are enabled")

if "ksz-youtube-port: ${readyServicePorts[ServiceId.YOUTUBE] ?: 0}" in native:
    raise SystemExit("TUN config must retain the static worker port when initial startup fails")

required_prepare = [
    "private fun restartMtProtoProxy(reason: String)",
    'restartMtProtoProxy("WATCHDOG_LISTENER_DOWN")',
    'scheduleMtProtoRecovery("NETWORK_CHANGED")',
    "delay(2_500)",
    "mtproto_network_changed_relay_disabled",
    'restartMtProtoProxy("NETWORK_CHANGED")',
    "private fun probeMtProtoProxy(): MtProtoRelayProbeResult",
    "mtproto_upstream_unreachable",
    "mtproto_recovery_listener_ready_upstream_failed",
    "keeping the local MTProto listener alive",
    "KSZ MTProto relay recovered and verified",
    "MtProtoProxyHealthProbe.probe(",
    "MtProtoPhysicalNetworkRoute.selectDefaultValidated(connectivity)",
    'routeMode != "AWG_ONLY"',
    'verifyConnected = { socket -> physicalRoute.verifySocketSource(socket) }',
    'resolveHost = { host -> physicalRoute.resolveHost(host) }',
    "@Synchronized\n    private fun probeMtProtoProxy(): MtProtoRelayProbeResult",
    "probeMtProtoProxy()",
    "runCatching { probeMtProtoProxy() }.getOrNull()",
]
missing = [f"MTProto recovery: {item}" for item in required_prepare if item not in prepare]
if missing:
    raise SystemExit("Missing MTProto recovery wiring: " + "; ".join(missing))

if "server.isBound && !server.isClosed && thread.isAlive" not in server:
    raise SystemExit("MTProto listener health does not validate the bound socket and accept thread")

if "mtproto_tcp_fallback_failed" not in server:
    raise SystemExit("MTProto TCP fallback failures are not recorded with endpoint details")

# Partial client init packets must be reported with their actual byte count;
# a short EOF is not the same failure as a complete header with a bad secret.
for item in [
    "private fun readClientHandshake(input: java.io.InputStream): Pair<ByteArray, Boolean>",
    "catch (_: java.net.SocketTimeoutException)",
    "val handshakeRead = readClientHandshake(client.getInputStream())",
    'if (handshakeTimedOut) "timeout_partial" else "invalid_length"',
    '"received_bytes" to handshake.size.toString()',
]:
    if item not in server:
        raise SystemExit(f"MTProto partial handshake diagnostics missing: {item}")
if "DataInputStream(client.getInputStream()).readFully(handshake)" in server:
    raise SystemExit("MTProto client handshake still loses the actual partial-read length")

event_log = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
for key in ['"detail"', '"wait_ms"', '"failures"', '"retry_in_ms"', '"suppressed"']:
    if key not in event_log:
        raise SystemExit(f"Event journal drops MTProto diagnostic field: {key}")
# Synthetic readiness is advisory and must not consume/release circuit admission.
# A skipped outcome is valid only after an actual admission was acquired; this
# releases HALF_OPEN if the admitted attempt aborts before a remote verdict.
connect_start = server.index("private fun connectRelay(")
connect_end = server.index("private data class ConnectedWebSocketCandidate", connect_start)
connect_body = server[connect_start:connect_end]
admission_pos = connect_body.find("val admission = circuitBreaker.acquire()")
attempt_started_pos = connect_body.find("upstreamAttemptStarted = true", admission_pos)
skipped_pos = connect_body.find("circuitBreaker.onSkipped()", attempt_started_pos)
if min(admission_pos, attempt_started_pos, skipped_pos) < 0 or not (
    admission_pos < attempt_started_pos < skipped_pos
):
    raise SystemExit("Circuit skip release must be limited to an already-admitted upstream attempt")
if "Route readiness is advisory only" not in connect_body:
    raise SystemExit("Synthetic readiness must remain advisory and must not reject client sessions")
if "if (upstreamAttemptStarted && !selectionSucceeded)" not in connect_body:
    raise SystemExit("Circuit HALF_OPEN reservation must be released only for an admitted, unfinished attempt")
if "recordSessionFailure(error)" not in server or "suppressedSessionFailures++" not in server:
    raise SystemExit("MTProto session failure logging is not rate-limited")
for item in ("recordPreUpstreamClose(clientDcId ?: 0, waited)", "suppressedPreUpstreamCloses++", '"avg_wait_ms" to averageWait.toString()'):
    if item not in server:
        raise SystemExit(f"MTProto pre-upstream close logging is not aggregated: {item}")
if 'record("mtproto_client_session_closed", details = mapOf(' not in server or '"duration_ms"' not in server:
    raise SystemExit("MTProto live sessions must log their duration")

required_backoff = [
    "private val circuitBreakers = ConcurrentHashMap<Int, MtProtoCircuitBreaker>()",
    "val circuitBreaker = circuitBreakerFor(route.dcId)",
    "val admission = circuitBreaker.acquire()",
    "circuitBreaker.onSuccess()",
    "circuitBreaker.onFailure()",
    "mtproto_dc_skipped",
    "remaining_ms",
    "mtproto_relay_circuit_half_open_probe",
    "private val relaySelectionLocks = ConcurrentHashMap<Int, java.util.concurrent.locks.ReentrantLock>()",
    "private fun selectionLockFor(dcId: Int)",
    "val selectionLockWaitMs = maxOf(MIN_ROUTE_SELECTION_WAIT_MS, connectTimeoutMillis.toLong() + 4_000L)",
    "selectionLock.tryLock(selectionLockWaitMs, TimeUnit.MILLISECONDS)",
    "selectionLock.unlock()",
    "lastSelectionFailureAtMs = ConcurrentHashMap<Int, Long>()",
    '"mtproto_dc_probe_coalesced_failure"',
    '"MTPROTO_DC_PROBE_COALESCED_FAILURE"',
    '"reason" to "dc_probe_in_flight_wait_timeout"',
    '"coalescing" to "per_dc_single_flight"',
    "probeWebSocketTargetsSequential(",
    "settings.simpleUpstreamMode",
    "useNegativeCache = true",
    "connectTimeoutMillis = 3_000",
]
missing = [f"MTProto retry control: {item}" for item in required_backoff if item not in server]
if missing:
    raise SystemExit("Missing MTProto reconnect guarantees: " + "; ".join(missing))

if "MtProtoLastGoodRouteStore.load(eventContext, route.dcId)" not in server or "mtproto_client_closed_before_upstream" not in server:
    raise SystemExit("MTProto fast route selection and pre-upstream closure diagnostics are missing")

# A persisted last-good route is still upstream network work: it must never
# bypass an OPEN circuit. Admission and the tunnel gate precede cache access.
connect_start = server.index("private fun connectRelay(")
connect_end = server.index("private data class ConnectedWebSocketCandidate", connect_start)
connect_body = server[connect_start:connect_end]
admission_pos = connect_body.find("val admission = circuitBreaker.acquire()")
cache_pos = connect_body.find("MtProtoLastGoodRouteStore.load(eventContext, route.dcId)")
lock_pos = connect_body.find("selectionLock.tryLock(selectionLockWaitMs, TimeUnit.MILLISECONDS)")
if min(admission_pos, cache_pos, lock_pos) < 0 or not (lock_pos < admission_pos < cache_pos):
    raise SystemExit("MTProto circuit admission must occur under selection lock before last-good cache access")
for token in (
    "val selectionLockWaitMs = maxOf(MIN_ROUTE_SELECTION_WAIT_MS, connectTimeoutMillis.toLong() + 4_000L)",
    'selectionLock.tryLock(selectionLockWaitMs, TimeUnit.MILLISECONDS)',
    '"reason" to "dc_probe_in_flight_wait_timeout"',
    'throw IOException("MTPROTO_DC_PROBE_WAIT_TIMEOUT")',
):
    if token not in connect_body:
        raise SystemExit(f"Bounded route-selection backpressure missing: {token}")
if "throw IOException(\"MTPROTO_CIRCUIT_OPEN\")" not in connect_body[admission_pos:cache_pos]:
    raise SystemExit("OPEN circuit must reject before attempting a cached last-good upstream route")

# A circuit-open client must not start another DNS/TCP/TLS/HTTP race. The
# single half-open recovery attempt must bypass stale negative-cache entries.
admission_gate = server.find('if (!admission.allowed)')
candidate_scan = server.find('val targets = buildList', admission_gate)
if admission_gate < 0 or candidate_scan < 0 or 'throw IOException("MTPROTO_CIRCUIT_OPEN")' not in server[admission_gate:candidate_scan]:
    raise SystemExit("OPEN/cooldown circuit admission must stop before WSS candidate discovery")
if "bypassNegativeCache = admission.halfOpen" not in server:
    raise SystemExit("MTProto half-open recovery must explicitly bypass stale WSS negative cache")
if "useNegativeCache = !bypassNegativeCache" not in server:
    raise SystemExit("Negative-cache bypass must be limited to the half-open WSS attempt")
if "MtProtoWsFailureCache.clearAll()" not in server:
    raise SystemExit("AWG recovery does not clear the MTProto negative address cache")
service = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
repair_start = service.index("private suspend fun selfCheckAndRepair()")
repair_end = service.index("private suspend fun runHealthProbe(", repair_start)
repair_body = service[repair_start:repair_end]
if "val currentListenerMatches = relay?.isRunning() == true" not in repair_body:
    raise SystemExit("MTProto self-repair must distinguish a live local listener from upstream health")
for identity_guard in (
    "current.routeIdentity == binding.routeIdentity",
    "current.allowIpv6DirectRoute == binding.allowIpv6DirectRoute",
):
    if identity_guard not in repair_body:
        raise SystemExit(f"MTProto self-repair must rebind when the physical Network identity/policy changes: {identity_guard}")
if '"listener_kept" to "true"' not in repair_body or '"mtproto_self_check_upstream_unavailable"' not in repair_body:
    raise SystemExit("MTProto upstream failure must be reported without restarting a healthy local listener")

health_probe_start = service.index("private suspend fun runHealthProbe(")
health_probe_end = service.index("private fun raceAutoRouteCandidates(", health_probe_start)
health_probe_body = service[health_probe_start:health_probe_end]
if "healthProbeMutex" in service:
    raise SystemExit("DC2/DC4 health probes must not share a service-wide mutex")
for token in (
    "coroutineScope",
    "async(Dispatchers.IO) { server.probeUpstream(2, perDcTimeout) }",
    "async(Dispatchers.IO) { server.probeUpstream(4, perDcTimeout) }",
    "val perDcTimeout = timeoutMillis.coerceAtLeast(1_000)",
    ").awaitAll()",
):
    if token not in health_probe_body:
        raise SystemExit(f"DC2/DC4 health probes must execute independently and concurrently: {token}")
if "backgroundProbeFlights" not in server or "putIfAbsent(dcId, owner)" not in server:
    raise SystemExit("Per-DC duplicate background probes must remain single-flight")

# A background health probe must not wait forever behind a slow same-DC
# client route selection. Bound the coordinator wait by the same socket-timeout
# policy and preserve thread interruption.
probe_lock_start = server.index("private fun probeUpstreamOnce(")
probe_lock_end = server.index("private fun probeUpstreamOnceUnderCoordinator", probe_lock_start)
probe_lock_body = server[probe_lock_start:probe_lock_end]
for token in (
    "coordinator.tryLock(waitBudgetMs, TimeUnit.MILLISECONDS)",
    "maxOf(MIN_ROUTE_SELECTION_WAIT_MS, timeoutMillis.toLong() + 4_000L)",
    '"MTPROTO_DC_PROBE_WAIT_INTERRUPTED"',
    '"MTPROTO_DC_PROBE_WAIT_TIMEOUT"',
    "Thread.currentThread().interrupt()",
):
    if token not in probe_lock_body:
        raise SystemExit(f"Background per-DC probe wait must be bounded and interruption-safe: {token}")
if "coordinator.lock()" in probe_lock_body:
    raise SystemExit("Background per-DC probes must not block indefinitely on the selection coordinator")
if repair_body.index("if (currentListenerMatches)") > repair_body.index('restartListener(settings, "SELF_DIAGNOSTIC_REPAIR", binding)'):
    raise SystemExit("MTProto must check and retain a matching listener before considering restart")

for marker in [
    '"underlay_network_changed"',
    '"mtproto_upstream_route_selected"',
    '"mtproto_route_reselected_after_handover"',
    'restartListener(settings, "UNDERLAY_NETWORK_CHANGED", next)',
    "allowIpv6DirectRoute = binding.allowIpv6DirectRoute",
    "val ipv6Supported = selected.supportsIpv6()",
    "allowIpv6DirectRoute = ipv6Supported",

]:
    if marker not in service:
        raise SystemExit(f"MTProto route handover is missing: {marker}")
settings = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxySettings.kt").read_text(encoding="utf-8")
if "val port: Int = 443" not in settings or "fun generate(port: Int = 443)" not in settings:
    raise SystemExit("Local MTProto listener and generated Telegram link must default to port 443")
if "simpleUpstreamMode: Boolean = true" not in settings:
    raise SystemExit("Simple upstream mode must be enabled by default")
if "rejectClientDuringCooldown()" in server:
    raise SystemExit("Legacy accept-loop half-open admission is still present")
if "MtProtoLastGoodRouteStore.load(eventContext, route.dcId)" not in server:
    raise SystemExit("MTProto client path must use the persistent lastGood fast path")
if not re.search(r"raceWebSocketCandidates\(\s*route,\s*targets,\s*bypassNegativeCache\s*=\s*admission\.halfOpen", server):
    raise SystemExit("MTProto client path must use the bounded WSS race with single half-open cache bypass")
if "probeCandidate(" in server[server.index("private fun connectRelay("):server.index("private fun openCandidateSession(")]:
    raise SystemExit("Per-client upstream selection must not run a req_pq/resPQ candidate probe")
if "probeWebSocketTargetsStaggered(" not in server or "MTPROTO_STAGGERED_DISABLED_IN_SIMPLE_MODE" not in server:
    raise SystemExit("Advanced WSS probing must be isolated behind the non-simple mode guard")
if "simpleUpstreamMode: Boolean = true" not in settings:
    raise SystemExit("Sequential, cache-free upstream mode must remain the default")
if "private val useNegativeCache: Boolean = true" not in Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoTlsWebSocketConnector.kt").read_text(encoding="utf-8"):
    raise SystemExit("WebSocket negative cache cannot be disabled in simple mode")
breaker = Path("core/src/main/kotlin/com/kotestrategyz/core/MtProtoCircuitBreaker.kt").read_text(encoding="utf-8")
for item in ["State.HALF_OPEN", "minimumHalfOpenIntervalMs", "openedAtMs + waitMs", "fun onSkipped()", "fun reset()"]:
    if item not in breaker:
        raise SystemExit(f"Circuit breaker is missing required behavior: {item}")

missing = [f"MTProto retry control: {item}" for item in required_backoff if item not in server]
if missing:
    raise SystemExit("Missing MTProto reconnect backoff: " + "; ".join(missing))

# The Telegram probe now supports both the TLS WebSocket front door and direct DC TCP.
# Assert the actual success paths and cryptographic verification rather than a legacy
# status label that was removed when WebSocket transport was added.
required_probe = [
    "MTPROTO_WEBSOCKET_RESPQ_OK_DC",
    "MTPROTO_DIRECT_DC_RESPQ_OK_DC",
    "MtProtoCryptoSession.create(clientInit, secret)",
    "MtProtoProbeHandshake.create(secret, route.dcId)",
    "MtProtoPlainProbe.buildReqPq",
    "MtProtoPlainProbe.isResPq",
    "decryptFromTelegram",
    "INVALID_WEBSOCKET_MTPROTO_RESPPQ",
    "INVALID_MTPROTO_SERVER_RESPPQ",
    "probeTelegramWebSocket(",
]
missing = [f"Telegram transport: {item}" for item in required_probe if item not in probe]
if missing:
    raise SystemExit("Telegram probe is missing protocol verification: " + "; ".join(missing))

if "MtProtoProbeClient" not in relay_probe or "MtProtoPlainProbe.isResPq" not in relay_probe:
    raise SystemExit("Local MTProto relay health probe does not verify a nonce-matched resPQ")
send_init = relay_probe.find("connected.getOutputStream().write(init + firstPacket)")
read_reply = relay_probe.find("readExact(connected, MtProtoPlainProbe.minReplySize(transport), deadline)")
if send_init < 0 or read_reply < 0 or send_init > read_reply:
    raise SystemExit("MTProto probe must send obfuscated2 init + reqPQ before waiting for resPQ")
if "MtProtoHandshakeInspector" in relay_probe or "mtproto_probe_server_handshake_received" in relay_probe:
    raise SystemExit("MTProto probe must not wait for a server handshake before sending client init")
if "client.decrypt(encrypted)" not in relay_probe:
    raise SystemExit("MTProto probe does not decrypt the encrypted resPQ response")
if "MTPROTO_LOCAL_RELAY_RESPQ_OK" not in relay_probe:
    raise SystemExit("Local MTProto relay health probe has no positive resPQ result")
if "mtProtoRelayFailures >= 3" not in prepare:
    raise SystemExit("MTProto watchdog must tolerate transient probe failures")

# Listener ownership must be serialized across service instances and always released.
for item in [
    "listenerLifecycleLock",
    "listenerOwners",
    'closeInternal("replaced_by_new_owner")',
    "running.getAndSet(false)",
    "workerPool.awaitTermination(2, TimeUnit.SECONDS)",
    "mtproto_listener_start_failed",
]:
    if item not in server:
        raise SystemExit(f"MTProto listener lifecycle is missing: {item}")
if "if (!running.compareAndSet(true, false)) return" in server:
    raise SystemExit("MTProto close must release the socket even after running was cleared")


# A configured classic MTProxy is a real upstream transport, not just a stored UI setting.
mtproxy_pos = connect_body.find("if (mtProxyEndpoint != null)")
mtproxy_open_pos = connect_body.find("TelegramTransportId.MTPROXY", mtproxy_pos)
if mtproxy_pos < 0 or mtproxy_open_pos < 0 or not (mtproxy_pos < mtproxy_open_pos < cache_pos):
    raise SystemExit("Configured MTProxy must be attempted before cached Telegram WSS routes")
for item in [
    "upstream.mtProxySession?.encryptToProxy(plainReqPq)",
    "upstream.mtProxySession?.decryptFromProxy(encryptedReply)",
    "MtProxyEndpointStore(prefs).load()",
    "mtProxyEndpoint = mtProxyEndpoint",
]:
    if item not in server and item not in service:
        raise SystemExit(f"Classic MTProxy upstream integration is incomplete: {item}")
if "endpoint?.forcesPaddedIntermediate == true" not in server:
    raise SystemExit("dd-prefixed MTProxy health probe must use padded-intermediate framing")
endpoint_model = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProxyEndpoint.kt").read_text(encoding="utf-8")
if 'dd[0-9a-f]{32}' not in endpoint_model:
    raise SystemExit("Classic MTProxy endpoint validation must retain dd-prefixed secrets")
activity = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")
if "AmneziaMtProtoRelayService.reconfigure(applicationContext)" not in activity:
    raise SystemExit("Saving/removing an MTProxy endpoint must reconfigure an already-running relay")
if "в DIRECT_ONLY работает без AmneziaWG" not in activity:
    raise SystemExit("MTProxy settings must explain that DIRECT_ONLY does not require AmneziaWG")


if '"recommendation" to if (mtProxyEndpoint != null) "check_mtproxy_endpoint" else "configure_mtproxy_endpoint"' not in server:
    raise SystemExit("DIRECT-unavailable diagnostics must not imply AmneziaWG is mandatory")
if 'allowIpv6DirectRoute && routeLabel.startsWith("direct") && com.kotestrategyz.core.MtProtoIpv6AddressPolicy.isGlobalUnicast(it)' not in server:
    raise SystemExit("Configured MTProxy must use verified DIRECT IPv6 when the selected physical route permits it")

print("KSZ MTProto watchdog and TUN route recovery wiring: OK")

# AWG route admission requires a fresh peer handshake and the exact KSZ TUN.
# DNS is only used for endpoint discovery after a last-good cache miss.
service = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
ready_start = service.index("private fun awaitAwgReadyForCandidateProbe(")
ready_end = service.index("private fun findAwgVpnNetwork()", ready_start)
ready = service[ready_start:ready_end]
for item in [
    "AmneziaWgController.isTunnelUp()",
    "findAwgVpnNetwork()",
    "AWG_HANDSHAKE_MAX_AGE_SECONDS",
    '"dns_probe" to "deferred_until_cache_miss"',
]:
    if item not in ready:
        raise SystemExit(f"AWG route identity readiness missing: {item}")
if "network.getAllByName(AWG_DNS_READINESS_HOST)" in ready or "stableSamples >= 2" in ready:
    raise SystemExit("Synthetic DNS/stability checks must not block AWG upstream attempts")
route_start = service.index("private fun buildSelectedRouteBinding(")
route_end = service.index("private suspend fun selfCheckAndRepair()", route_start)
route_binding = service[route_start:route_end]
for token in [
    "val awgVpnNetwork = if (awgNetworkReady) findAwgVpnNetwork() else null",
    "handshakeFresh && awgVpnNetwork != null",
    "handshakeFresh && awgVpnNetwork != null",
    "resolveHost = { host -> resolveAwgHost(host) }",
    "raceAutoRouteCandidates(awgVpnNetwork!!, physical!!, handshakeFresh)",
    "probeAutoCandidate(awgVpnNetwork!!)",
    "probeAutoCandidate(candidate, candidate::isReady)",
    "selectedAutoRoute = autoProbeWinner",
    '"mtproto_auto_route_probe_completed"',
    '"mtproto_auto_route_probe_exhausted"',
    '"data_plane_verified" to "false"',
    '"listener_policy" to "waiting_for_verified_route"',
    'routeName = "waiting"',
    'routeIdentity = "unavailable:AUTO"',
    'route = com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE',
    'allowDirectTcpFallback = false',
]:
    if token not in route_binding:
        raise SystemExit(f"AUTO fail-closed route contract missing: {token}")
if "autoProbeFallback" in route_binding or "mtproto_auto_route_probe_last_resort" in route_binding:
    raise SystemExit("AUTO must never promote an unverified physical/AWG fallback after all data-plane probes fail")
if "AUTO is AWG-first" in route_binding:
    raise SystemExit("AUTO must not claim AWG readiness from handshake identity alone")
if "awgVpnNetwork.getAllByName(AWG_DNS_READINESS_HOST)" in route_binding:
    raise SystemExit("AUTO must not use DNS as data-plane proof")
network_selector = service[service.index("private fun findAwgVpnNetwork()"):service.index("private fun hasUsableAwgNetwork()")]
if 'vpnSessionId(caps) == "kszawg"' not in network_selector or "exactMatches.size > 1 -> null" not in network_selector:
    raise SystemExit("AWG readiness must select the unique KSZ VPN Network and fail closed on ambiguity")
dns_start = service.index("private fun resolveAwgHost(")
dns_end = service.index("private fun prepareAwgSocket(", dns_start)
dns = service[dns_start:dns_end]
for item in ["for (attempt in 1..3)", "AWG_NETWORK_CHANGED_DURING_DNS", '"mtproto_awg_dns_failed"']:
    if item not in dns:
        raise SystemExit(f"AWG DNS retry/fencing contract missing: {item}")
prep_start = service.index("private fun prepareAwgSocket(")
prep_end = service.index("private fun verifyAwgSocketSource(", prep_start)
prep = service[prep_start:prep_end]
if "awaitAwgReadyForCandidateProbe(PRE_BIND_READINESS_WINDOW_MS)" not in prep or prep.index("awaitAwgReadyForCandidateProbe(PRE_BIND_READINESS_WINDOW_MS)") > prep.index("awgNetwork.bindSocket(socket)"):
    raise SystemExit("AWG socket bind must verify tunnel/handshake/network identity immediately before bind")
if "awg_network_changed_during_bind" not in prep:
    raise SystemExit("AWG socket bind must reject a Network handover during bind")

# Both MTProto caches are bounded: volatile WSS failures use an LRU cap,
# while persistent last-good routes are limited to Telegram DC 1..5 and TTL.
connector = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoTlsWebSocketConnector.kt").read_text(encoding="utf-8")
for item in [
    "const val MAX_ENTRIES = 128",
    "FAILURE_WINDOW_MS = 60_000L",
    "BLOCK_MS = 25_000L",
    "WSS_FAILURE_THRESHOLD = 3",
    "LinkedHashMap<String, FailureRecord>(16, 0.75f, true)",
    "while (failures.size > MAX_ENTRIES)",
    "eldest.remove()",
    "fun markSucceeded(context: Context?, dcId: Int, host: String, address: String, networkHandle: Long? = null)",
    'val classifiedTcpTimeout = error is SocketTimeoutException && stage == "tcp_connect"',
    "RECOVERY_PROBE_INTERVAL_MS = 10_000L",
    "record.nextProbeAtMs = now + RECOVERY_PROBE_INTERVAL_MS",
    "|dc=$dcId|wss|",
    "networkKey(context, networkHandle)",
    "if (networkHandle != null && networkHandle > 0L) return \"network-$networkHandle\"",
    "cacheNetworkHandle",
    "active.networkHandle",
    "underlay-",
]:
    if item not in connector:
        raise SystemExit(f"MTProto WSS route-failure cache contract missing: {item}")
if "private fun pruneExpired(now: Long)" not in connector:
    raise SystemExit("MTProto WSS route-failure cache does not prune expired records")
if "record.blockedUntilMs <= now" not in connector or "now - current.windowStartedAtMs > FAILURE_WINDOW_MS" not in connector:
    raise SystemExit("MTProto WSS cache must require 3 failures in a rolling 60-second window")
if "MtProtoWsFailureCache.markFailed(eventContext, dcId, host, addressText, failureStage, error, cacheNetworkHandle)" not in connector:
    raise SystemExit("TLS/TCP failure stage is not passed into the route-failure cache")
if "MtProtoWsFailureCache.markSucceeded(eventContext, dcId, host, addressText, cacheNetworkHandle)" not in connector:
    raise SystemExit("A successful TLS+HTTP 101 route does not clear its negative verdict")
if "tlsHandshakeTimeoutMillis: Int = 3_000" not in connector:
    raise SystemExit("The connector's compatibility timeout default must remain unchanged")
for item in [
    "MtProtoWsFailureCache.isFailed(eventContext, route.dcId, target.host, target.address, networkHandle = cacheNetworkHandle)",
    "MtProtoWsFailureCache.remainingMillis(eventContext, route.dcId, target.host, target.address, networkHandle = cacheNetworkHandle)",
    "tlsHandshakeTimeoutMillis = 2_000",
    "dcId = route.dcId",
]:
    if item not in server:
        raise SystemExit(f"MTProto route selector is not using the DC-scoped cache: {item}")

last_good = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoLastGoodRouteStore.kt").read_text(encoding="utf-8")
for item in [
    "if (dcId !in 1..5)",
    "private fun prune(",
    "now - savedAt !in 0..TTL_MS",
    'transport != "wss"',
]:
    if item not in last_good:
        raise SystemExit(f"Persistent MTProto route cache lacks bound/validation: {item}")


# A failed current-generation underlay re-selection must fail closed. Keeping
# the previous listener/binding would allow new clients to use stale Network state.
handover_start = service.index("private fun processUnderlayNetworkChanged(")
handover_end = service.index("private fun restartListener(", handover_start)
handover = service[handover_start:handover_end]
for item in [
    "UNDERLAY_ROUTE_RESELECT_FAILED",
    'putString("ksz_mtproto_proxy_state", "ROUTE_ERROR")',
    'putBoolean("ksz_mtproto_proxy_running", false)',
    "relay = null",
    "selectedRoute = null",
]:
    if item not in handover:
        raise SystemExit(f"MTProto failed handover must fail closed: {item}")
failure_handler = handover[handover.index("}.onFailure { error ->"):]
if failure_handler.find("underlayChangeGeneration.get() != recoveryGeneration") < 0:
    raise SystemExit("Stale handover failure must not close a newer route")
if failure_handler.find("relay = null") < 0 or failure_handler.find("selectedRoute = null") < 0:
    raise SystemExit("Current handover failure leaves a stale relay binding active")



if 'selectedRoute?.routeName ?: "none"' not in handover:
    raise SystemExit("A later underlay callback must recover even after an earlier failed handover cleared selectedRoute")
if 'selectedRoute\n                        ?: throw java.io.IOException("MTPROTO_ROUTE_NOT_SELECTED")' in handover:
    raise SystemExit("A missing previous route must not permanently block recovery after fail-closed reset")

# AUTO route changes are fenced by the underlay generation and publish the
# selected binding only after the replacement listener has started.
auto_start = service.index("// AUTO continuously prefers AWG")
auto_end = service.index("if (relay?.isRunning() != true)", auto_start)
auto_block = service[auto_start:auto_end]
for item in [
    "val generation = underlayChangeGeneration.get()",
    'throw java.io.IOException("MTPROTO_AUTO_ROUTE_SUPERSEDED")',
    'restartListener(activeSettings ?: settings, "AUTO_ROUTE_SWITCH", next)',
    "selectedRoute = next",
    "AUTO_ROUTE_SWITCH_FAILED",
]:
    if item not in auto_block:
        raise SystemExit(f"AUTO route switch must be generation-fenced: {item}")
if auto_block.index('restartListener(activeSettings ?: settings, "AUTO_ROUTE_SWITCH", next)') > auto_block.index("selectedRoute = next"):
    raise SystemExit("AUTO must publish selectedRoute only after listener restart succeeds")
for identity_guard in (
    "next.routeIdentity != latest.routeIdentity",
    "next.allowIpv6DirectRoute != latest.allowIpv6DirectRoute",
):
    if identity_guard not in auto_block:
        raise SystemExit(f"AUTO must detect a changed physical Network binding: {identity_guard}")


if 'relay == null && prefs.getString("ksz_mtproto_proxy_state", "STOPPED") == "STARTING"' not in handover:
    raise SystemExit("MTProto must allow a later underlay callback to recover after relay invalidation")

if "next to generation" not in auto_block or "switchedGeneration" not in auto_block or "mtproto_auto_route_probe_superseded" not in auto_block:
    raise SystemExit("AUTO health probe must not publish readiness for a superseded underlay")

# AUTO admits only a data-plane-probed route. When both AWG and physical
# candidates are available, compare their bound TCP probes instead of assuming
# a fresh AWG handshake proves Telegram upstream reachability.
if "raceAutoRouteCandidates(awgVpnNetwork!!, physical!!, handshakeFresh)" not in route_binding:
    raise SystemExit("AUTO must probe both AWG and DIRECT candidates before choosing a route")
if "AUTO is AWG-first" in route_binding:
    raise SystemExit("Legacy AWG-first readiness shortcut must not bypass data-plane probing")

# A DNS/readiness status must never veto a valid local Obfuscated2 client.
connect_body = server[server.index("private fun connectRelay("):server.index("private fun openCandidateSession(")]
if "val admission = circuitBreaker.acquire()" not in connect_body:
    raise SystemExit("Per-DC coordinator must own circuit admission inside connectRelay")
if "selectionLock.tryLock(selectionLockWaitMs, TimeUnit.MILLISECONDS)" not in connect_body:
    raise SystemExit("Per-DC coordinator must serialize client admission and route selection")
if "private fun probeUpstreamOnceUnderCoordinator(" not in server or "val coordinator = selectionLockFor(dcId)" not in server:
    raise SystemExit("Background req_pq/resPQ probes must hold the same per-DC coordinator through verification")
if "val admissionReason = when {" in server:
    raise SystemExit("A separate client admission gate can race the per-DC circuit coordinator")
if "awaitUpstreamReady" in server[server.index("private fun handleClient"):server.index("private fun connectRelay(")]:
    raise SystemExit("Synthetic upstream readiness must not block client admission")
if 'mtproto_client_wait_exceeded' not in server or 'upstreamWaitMs > 3_000L' not in server:
    raise SystemExit("MTProto clients must report upstream waits exceeding three seconds")

# A warm WSS last-good IP must be attempted before any endpoint DNS lookup.
connect_start = server.index("private fun connectRelay(")
connect_end = server.index("private fun openCandidateSession(", connect_start)
connect_body = server[connect_start:connect_end]
cache_index = connect_body.index("MtProtoLastGoodRouteStore.load(eventContext, route.dcId)")
dns_index = connect_body.index("resolveHost(host)")
if cache_index > dns_index:
    raise SystemExit("MTProto must try the persisted last-good IP before endpoint DNS discovery")


# Rejected client handshakes are summarized at a bounded five-second cadence.
if server.count("recordHandshakeRejected(mapOf(") != 2 or "private fun recordHandshakeRejected(" not in server:
    raise SystemExit("MTProto rejected handshakes must use the aggregate recorder")
if '"rejected_count" to count.toString()' not in server or '"window_ms" to elapsed.toString()' not in server:
    raise SystemExit("MTProto handshake rejection summaries must expose bounded aggregate counts")


# DIRECT physical network selection is sticky and deterministic across concurrent underlays.
physical_route = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoPhysicalNetworkRoute.kt").read_text(encoding="utf-8")
core_direct_policy = Path("core/src/main/kotlin/com/kotestrategyz/core/MtProtoDirectNetworkSelectionPolicy.kt").read_text(encoding="utf-8")
for item in [
    "preferredNetworkHandle: Long? = null",
    "preferredNetworkHandle?.let",
    "suitable.firstOrNull { it.active }",
    "MtProtoPhysicalTransport.WIFI -> 0",
    "MtProtoPhysicalTransport.CELLULAR -> 1",
    "MtProtoPhysicalTransport.ETHERNET -> 2",
    "INVALID_NETWORK_GRACE_MS: Long = 3_000L",
]:
    if item not in core_direct_policy:
        raise SystemExit(f"DIRECT physical selection policy missing: {item}")
if "MtProtoDirectNetworkSelectionPolicy.select(" not in physical_route:
    raise SystemExit("Android DIRECT selection must use the tested core policy")
if "MTPROTO_DIRECT_NETWORK_AMBIGUOUS" in physical_route:
    raise SystemExit("DIRECT physical selection must never fail just because multiple validated networks exist")
if "MTPROTO_DIRECT_DEFAULT_NETWORK_CHANGED" in physical_route:
    raise SystemExit("A live sticky DIRECT Network must not be invalidated by a different activeNetwork")

# Other networks cannot supersede a live DIRECT binding; loss is debounced for 3 seconds.
for item in [
    "sticky_physical_network_binding",
    "bound_network_remains_validated",
    "delay(3_000L)",
    'onUnderlayNetworkChanged("invalidated", network, knownDetails)',
    "MtProtoPhysicalNetworkRoute.selectDefaultValidated(connectivity, stickyDirectHandle)",
]:
    if item not in service:
        raise SystemExit(f"DIRECT sticky handover guard missing: {item}")

if "MTPROTO_DIRECT_NETWORK_AMBIGUOUS" in service or "MTPROTO_DIRECT_ROUTE_UNAVAILABLE_OR_AMBIGUOUS" in service:
    raise SystemExit("DIRECT route must not expose an ambiguity failure for multiple validated physical Networks")
if "additional validated Wi-Fi/cellular candidate is not a handover" not in service:
    raise SystemExit("DIRECT sticky Network callback policy is not documented at the callback boundary")
process_body = service[service.index("private fun processUnderlayNetworkChanged("):service.index("private fun restartListener(", service.index("private fun processUnderlayNetworkChanged("))]
if "(requestedMode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_ONLY" not in process_body:
    raise SystemExit("process handover failure must use the requested route mode")

# DIRECT route loss must preserve the loopback listener and bound client wait.
for item in [
    "fun setWaitingForNetwork(waiting: Boolean)",
    "val waitDeadline = android.os.SystemClock.elapsedRealtime() + 3_000L",
    "MTPROTO_WAITING_FOR_NETWORK",
    '"ksz_mtproto_proxy_state", "WAITING_FOR_NETWORK"',
    "relay?.setWaitingForNetwork(true)",
]:
    if item not in server and item not in service:
        raise SystemExit(f"DIRECT WAITING_FOR_NETWORK behavior missing: {item}")
if "else if (directNetworkUnavailable && relay?.isRunning() == true)" not in service or "relay?.setWaitingForNetwork(true)" not in service:
    raise SystemExit("DIRECT network-unavailable recovery must preserve and gate the existing listener")

if "Прямое подключение недоступно в этой сети (TCP до Telegram не отвечает)" not in activity:
    raise SystemExit("DIRECT TCP timeout must be presented as one actionable user-facing message")
if 'state == "WAITING_FOR_NETWORK"' not in activity:
    raise SystemExit("Telegram local relay UI must recognize WAITING_FOR_NETWORK while retaining the listener")


# DIRECT selection policy has executable fake-ConnectivityManager and virtual-clock tests.
direct_policy_test = Path("core/src/test/kotlin/com/kotestrategyz/core/MtProtoDirectNetworkSelectionPolicyTest.kt").read_text(encoding="utf-8")
for item in [
    "boundWifiSurvivesCellCapabilitiesChangeWithoutRestart",
    "lostWifiHandsOverToValidatedCellWithoutAmbiguity",
    "noNetworksKeepsBindingOnlyForThreeSecondGrace",
    "simultaneousNetworksUseWifiBeforeCellularWhenNoPhysicalDefaultExists",
    "activePhysicalNetworkOutranksTransportPreference",
    "class VirtualClock",
    "class FakeConnectivityManager",
]:
    if item not in direct_policy_test:
        raise SystemExit(f"DIRECT virtual-clock/network selection regression missing: {item}")
if "MtProtoDirectNetworkSelectionPolicy.select(" not in Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoPhysicalNetworkRoute.kt").read_text(encoding="utf-8"):
    raise SystemExit("Android DIRECT selector is not using the tested core network policy")


# The route recovery contract also verifies that native TCP is opt-in in DIRECT_ONLY.
fallback_gate = service[service.index("private fun directTcpFallbackEnabled("):service.index("private fun readRouteMode(")]
if "prefs.getBoolean(\"ksz_mtproto_direct_tcp_fallback_opt_in\", false)" not in fallback_gate:
    raise SystemExit("DIRECT native TCP fallback must remain explicit opt-in")
if "mode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_ONLY ||" in fallback_gate:
    raise SystemExit("DIRECT_ONLY must not implicitly enable native TCP fallback")
