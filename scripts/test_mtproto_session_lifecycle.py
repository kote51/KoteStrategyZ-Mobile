#!/usr/bin/env python3
"""Regression guards for MTProto client-session correlation and one-time cleanup."""
# ADR-0005 evidence: keep per-DC lock/waiter semantics aligned with the route scheduler.
from pathlib import Path

root = Path(__file__).resolve().parents[1]
server = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt").read_text(encoding="utf-8")
event_log = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
diagnostics = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnostics.kt").read_text(encoding="utf-8")
activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
awg_activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")
relay_service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
connector = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoTlsWebSocketConnector.kt").read_text(encoding="utf-8")
secret_store = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoSecretStore.kt").read_text(encoding="utf-8")
endpoint_policy = (root / "core/src/main/kotlin/com/kotestrategyz/core/MtProtoEndpointHealthPolicy.kt").read_text(encoding="utf-8")

required_server = (
    "private val sessionSequence = AtomicLong(0L)",
    'val sessionId = "mt${sessionSequence.incrementAndGet()}"',
    "handleClient(client, sessionId, rateLimited)",
    "private fun handleClient(client: Socket, sessionId: String, rateLimited: Boolean = false)",
    "mtproto_client_handshake_accepted",
    "mtproto_client_session_started",
    "mtproto_relay_started",
    "mtproto_relay_direction_failed",
    "mtproto_relay_direction_ended",
    "val sessionClosed = AtomicBoolean(false)",
    "sessionClosed.compareAndSet(false, true)",
    "if (running.get() && !sessionClosed.get())",
)
missing = [token for token in required_server if token not in server]
if missing:
    raise SystemExit("MTProto session correlation/cleanup regression: missing " + ", ".join(missing))
if server.count("closeOnce()") < 2:
    raise SystemExit("Both relay directions must use the shared close-once callback")

# Bounded admission: 5 new sessions per client/IP per second, bounded worker
# pool plus queue, and delayed close instead of immediate reset under overload.
for token in (
    "ThreadPoolExecutor",
    "ArrayBlockingQueue<Runnable>",
    "Semaphore(maxSessionWorkers * 3)",
    "window.count <= 5",
    "Thread.sleep(3_500L)",
    "sessions_per_sec",
):
    if token not in server:
        raise SystemExit(f"Bounded MTProto admission contract missing: {token}")
if 'record("mtproto_client_handshake_received"' in server:
    raise SystemExit("Per-session handshake-received event would reintroduce journal storms")

# Per-DC admission and complete background probes share one fair coordinator.
connect_body = server[server.index("private fun connectRelay("):server.index("private fun openCandidateSession(")]
if "val admission = circuitBreaker.acquire()" not in connect_body:
    raise SystemExit("Circuit breaker admission must run under the per-DC selection coordinator")
if "selectionLock.tryLock(selectionLockWaitMs, TimeUnit.MILLISECONDS)" not in connect_body:
    raise SystemExit("Client route selection must use the bounded per-DC coordinator")
if "val coordinator = selectionLockFor(dcId)" not in server or "private fun probeUpstreamOnceUnderCoordinator(" not in server:
    raise SystemExit("Full req_pq/resPQ probes must hold the same per-DC coordinator")
if "val admissionReason = when {" in server:
    raise SystemExit("A second client admission gate must not race the per-DC coordinator")

# Background health probes are single-flight per DC and share the same fair
# coordinator as client route selection. A transport connect is not recovery:
# the circuit closes only after a nonce-matched encrypted resPQ reply.
# Static source-contract test only; this does not change runtime architecture or behavior.
probe_start = server.index("fun probeUpstream(dcId:")
probe_end = server.index("private fun probeUpstreamOnceUnderCoordinator(", probe_start)
probe_body = server[probe_start:probe_end]
if "private const val PROBE_WAITER_GRACE_MS = 10_000L" not in server:
    raise SystemExit("Per-DC background probe waiter grace must be a named class-level policy")
for token in (
    "backgroundProbeFlights.putIfAbsent(dcId, owner)",
    "active.get(timeoutMillis.toLong() + PROBE_WAITER_GRACE_MS",
    "backgroundProbeFlights.remove(dcId, owner)",
    "val coordinator = selectionLockFor(dcId)",
    "coordinator.tryLock(waitBudgetMs, TimeUnit.MILLISECONDS)",
    "maxOf(MIN_ROUTE_SELECTION_WAIT_MS, timeoutMillis.toLong() + 4_000L)",
    "coordinator.unlock()",
):
    if token not in probe_body:
        raise SystemExit(f"Per-DC background probe single-flight contract missing: {token}")
probe_once = server[probe_end:server.index("fun activeClientCount()", probe_end)]
nonce_check = probe_once.index("MtProtoPlainProbe.isResPq(decoded, transport, nonce)")
circuit_success = probe_once.index("circuitBreakerFor(dcId).onSuccess()")
if circuit_success < nonce_check:
    raise SystemExit("Background probe must not close circuit before nonce-matched resPQ")
if "if (selected != null && probeGenerationCurrent)" not in probe_once:
    raise SystemExit("Superseded background probes must not mutate circuit state")
if "circuitBreakerFor(dcId).onFailure()" not in probe_once:
    raise SystemExit("A real post-connect MTProto handshake failure must count against the circuit")

# FakeTLS ClientHello is a local Telegram proxy-configuration warning, not an
# upstream failure. The detector must cover the normal complete 64-byte read
# (the common case) as well as a truncated TLS preface.
for token in (
    'if (firstBytesClass == "tls_clienthello")',
    "ksz_mtproto_client_config_error_active",
    "Telegram настроен с секретом FakeTLS (ee...). Пересоздайте прокси по ссылке из KSZ.",
    '"upstream_failure" to "false"',
):
    if token not in server:
        raise SystemExit(f"FakeTLS client-configuration diagnosis missing: {token}")

# Rejected input logs only safe first-byte and transport classifications.
for token in ("first_bytes_class", "transport_tag_guess", "tls_clienthello", "obfuscated_random"):
    if token not in server:
        raise SystemExit(f"Safe handshake classification missing: {token}")

# DIRECT-only TCP-connect failures are gated after three complete address races.
for token in (
    "directTcpTimeoutCycles.incrementAndGet()",
    "eligible.size == 3",
    "tcpTimeoutCandidates.get() == eligible.size",
    "cycles >= 3L",
    "directUnavailableUntilMs.set(android.os.SystemClock.elapsedRealtime() + 60_000L)",
    "MTPROTO_DIRECT_UNAVAILABLE_COOLDOWN",
    "directUnavailableRemainingMs(now)",
    '"ksz_mtproto_direct_unavailable_until_wall"',
    'putLong("ksz_mtproto_direct_unavailable_until_wall", System.currentTimeMillis() + 60_000L)',
):
    if token not in server:
        raise SystemExit(f"DIRECT unavailable/cooldown contract missing: {token}")
if "Прямое подключение недоступно в этой сети (TCP до Telegram не отвечает)" not in awg_activity:
    raise SystemExit("DIRECT_ONLY unavailable state must show the exact actionable UI line")
if 'mtProtoRouteMode() == "DIRECT_ONLY"' not in awg_activity:
    raise SystemExit("The exact DIRECT_ONLY mode must own the 60-second unavailable UI state")
if '.setPositiveButton("Настроить MTProxy") { _, _ -> showMtProxyDialog() }' not in awg_activity:
    raise SystemExit("DIRECT-unavailable Telegram UI must open the MTProxy configuration dialog")
if "telegramState.text = \"Локальный MTProto: 127.0.0.1:" not in awg_activity:
    raise SystemExit("Telegram UI must display the active local proxy port")
if "settings.telegramDeepLink()" not in awg_activity:
    raise SystemExit("Telegram UI must expose the current tg://proxy link")
if r"\\n$deepLink" in awg_activity:
    raise SystemExit("Telegram proxy link must be displayed on a separate line, not as a literal escape")

if 'record("mtproto_ws_ipv4_attempt"' in connector:
    raise SystemExit("WebSocket address-attempt event must not label IPv6 as IPv4")
if 'record("mtproto_ws_address_attempt"' not in connector:
    raise SystemExit("WebSocket address-attempt event must use a family-neutral name")

# DIRECT cooldown must survive ordinary listener starts/reconfigures and
# reset only after a real underlay change; otherwise WAITING startup erases it.
if 'if (reason == "underlay_network_changed")' not in server:
    raise SystemExit("DIRECT cooldown reset must be scoped to an actual underlay change")
sticky_start = relay_service.index("val stickyPhysicalMode")
sticky_end = relay_service.index("val generation = underlayChangeGeneration.incrementAndGet()", sticky_start)
sticky_body = relay_service[sticky_start:sticky_end]
if "requestedMode == com.kotestrategyz.core.MtProtoRouteMode.AUTO" not in sticky_body:
    raise SystemExit("AUTO must keep its selected physical Network sticky while it remains valid")
if 'event == "lost"' not in sticky_body or "delay(3_000L)" not in sticky_body:
    raise SystemExit("A bound physical Network loss must be debounced for three seconds")
if "pendingUnderlayInvalidationHandles.add(eventHandle)" not in sticky_body:
    raise SystemExit("Repeated loss/capability callbacks must share one invalidation window")
if "isPhysicalUnderlayInvalidationPending(currentBinding)" not in relay_service:
    raise SystemExit("AUTO route evaluation must not bypass the three-second physical Network grace")
if "isPhysicalUnderlayInvalidationPending(selectedRoute)" not in relay_service:
    raise SystemExit("Periodic health probes must respect the physical Network grace window")
for token in (
    "directTcpTimeoutCycles.set(0L)",
    "directUnavailableUntilMs.set(0L)",
    "clearDirectUnavailable()",
    '"mtproto_direct_cooldown_reset"',
):
    if token not in server:
        raise SystemExit(f"DIRECT underlay cooldown reset contract missing: {token}")
if "directUnavailableRemainingMs(prefs)" not in relay_service:
    raise SystemExit("AUTO route selection must consult the DIRECT cooldown")
if '"mtproto_auto_direct_probe_suppressed"' not in relay_service:
    raise SystemExit("AUTO must log when a known-unavailable physical candidate is suppressed")
if "directCooldownRemainingMs > 0L" not in relay_service or "probeAutoCandidate(awgVpnNetwork!!)" not in relay_service:
    raise SystemExit("AUTO must continue probing AWG while suppressing the physical candidate")

# AUTO must never promote an unverified candidate after every bound probe fails.
if "autoProbeFallback" in relay_service:
    raise SystemExit("AUTO must not publish an unverified last-resort route")
if '"mtproto_auto_route_probe_exhausted"' not in relay_service:
    raise SystemExit("AUTO must record exhausted route probes")
if 'routeName = "waiting"' not in relay_service or 'route = com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE' not in relay_service:
    raise SystemExit("AUTO must keep the loopback listener on an explicit unavailable binding")
if 'binding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE' not in relay_service:
    raise SystemExit("AUTO unavailable binding must put the listener into WAITING_FOR_NETWORK")
restart_start = relay_service.index("private fun restartListener(")
restart_end = relay_service.index("private fun handshakeAge()", restart_start)
restart_body = relay_service[restart_start:restart_end]
if "cacheNetworkHandle = binding.networkHandle" not in restart_body:
    raise SystemExit("Listener replacement must preserve selected Network identity for WSS cache keys")
if "replacement.setWaitingForNetwork(" not in restart_body:
    raise SystemExit("Listener replacement must preserve WAITING_FOR_NETWORK state")

startup_start = relay_service.index("startJob = scope.launch")
startup_end = relay_service.index("private fun restartListener(", startup_start)
startup_body = relay_service[startup_start:startup_end]
if "server.setWaitingForNetwork(" not in startup_body:
    raise SystemExit("Initial AUTO listener must preserve WAITING_FOR_NETWORK state")
if 'if (startupStatePublished && binding.route != com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE)' not in startup_body:
    raise SystemExit("Startup must not probe upstream without a verified route")
if 'candidate.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE' not in relay_service:
    raise SystemExit("Route-mode changes must retain WAITING_FOR_NETWORK without a health probe")
if 'switchedBinding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE' not in relay_service:
    raise SystemExit("AUTO route switches must retain WAITING_FOR_NETWORK without a health probe")
if 'selectedRoute?.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE' not in relay_service:
    raise SystemExit("Periodic health loop must not probe or downgrade an unavailable route")
if '"mtproto_self_check_waiting_for_verified_route"' not in relay_service:
    raise SystemExit("Self-check must preserve WAITING_FOR_NETWORK when AUTO has no verified route")
if 'if (next.route != com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE)' not in relay_service:
    raise SystemExit("Underlay recovery must skip Telegram probes when no route is verified")
if 'if (next.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) "WAITING_FOR_NETWORK"' not in relay_service:
    raise SystemExit("Underlay recovery must publish WAITING_FOR_NETWORK for an unavailable route")

# Route discovery is single-flight per DC. A slow DC must not block other
# DCs, while same-DC waiters use one bounded wait and never launch duplicate races.
connect_start = server.index("private fun connectRelay(")
connect_end = server.index("private data class ConnectedWebSocketCandidate", connect_start)
connect_body = server[connect_start:connect_end]
for token in (
    "val selectionLock = selectionLockFor(route.dcId)",
    "val selectionLockWaitMs = maxOf(MIN_ROUTE_SELECTION_WAIT_MS, connectTimeoutMillis.toLong() + 4_000L)",
    "selectionLock.tryLock(selectionLockWaitMs, TimeUnit.MILLISECONDS)",
    "the bounded WSS/TCP candidate race",
    "connectTimeoutMillis.toLong() + 4_000L",
    '"reason" to "dc_probe_in_flight_wait_timeout"',
    'throw IOException("MTPROTO_DC_PROBE_WAIT_TIMEOUT")',
    '"coalescing" to "per_dc_single_flight"',
):
    if token not in connect_body:
        raise SystemExit(f"Per-DC MTProto route-selection contract missing: {token}")
if "private const val MIN_ROUTE_SELECTION_WAIT_MS = 12_000L" not in server:
    raise SystemExit("MTProto route-selection minimum wait must remain at least 8 seconds")
if "selectionLock.lock()" in connect_body or "relaySelectionLock.lock()" in connect_body:
    raise SystemExit("MTProto client path must not block indefinitely on route selection")
if "lastWebSocketRaceAllTcpTimeouts =" in server or "lastWebSocketRaceAllTcpTimeoutsByDc[route.dcId]" not in server:
    raise SystemExit("WSS all-TCP-timeout verdict must be scoped per DC")
if "lastWebSocketRaceFailureStageByDc[route.dcId]" not in server:
    raise SystemExit("WSS race must retain the actual failure stage per DC")
if "if (observedRemoteFailureStage != null)" not in connect_body:
    raise SystemExit("Circuit breaker may open only after a real upstream transport failure")
if "val skipped = circuitBreaker.onSkipped()" not in connect_body:
    raise SystemExit("Skipped half-open probes must release the circuit admission")
if connect_body.index("upstreamAttemptStarted = true") > connect_body.index('record("mtproto_relay_circuit_half_open_probe"'):
    raise SystemExit("Half-open reservation must be marked for cleanup before diagnostics")
if '"no_remote_transport_failure"' not in connect_body:
    raise SystemExit("Local/DNS/policy failures must not be counted as remote DC failures")
negative_skip_start = connect_body.index('if (lastWebSocketRaceSkippedNegativeCacheByDc[route.dcId] == true')
negative_skip_end = connect_body.index("if (observedRemoteFailureStage != null)", negative_skip_start)
negative_skip_body = connect_body[negative_skip_start:negative_skip_end]
if "observedRemoteFailureStage == null" not in negative_skip_body or "MTPROTO_WSS_CANDIDATES_FAILED:$observedRemoteFailureStage" not in negative_skip_body:
    raise SystemExit("Negative-cache skips must not erase a preceding real upstream failure")
if 'message.contains("MTPROTO_TCP_ENDPOINT_COOLDOWN")' not in server or '"endpoint_cooldown"' not in server:
    raise SystemExit("TCP endpoint cooldown must not be misclassified as a real TCP failure")
if "observedRemoteFailure = true" in server:
    raise SystemExit("Circuit failure accumulator must use the per-attempt highest remote stage")
if "This catch surrounds DNS only" not in server or 'else "dns"' not in server:
    raise SystemExit("DNS resolver timeouts must remain DNS-stage failures, not TCP timeouts")
if '"endpoint_cooldown"' in server[server.index("private fun isRemoteCircuitFailureStage"):server.index("private fun failureStage(error")]:
    raise SystemExit("Endpoint cooldown must remain excluded from circuit failure stages")

allowed = event_log.split("private val allowedKeys = setOf(", 1)[1].split(")", 1)[0]
if '"session_id"' not in allowed:
    raise SystemExit("Event journal must preserve the safe MTProto session identifier")
for key in ("sessions_per_sec", "window_ms", "active_sessions", "first_bytes_class", "transport_tag_guess", "retry_in_ms", "consecutive_cycles", "all_addresses_timed_out", "recommendation", "avg_wait_ms"):
    if f'"{key}"' not in allowed:
        raise SystemExit(f"Safe MTProto aggregate/handshake field is not allow-listed: {key}")
for forbidden in ('"private_key"', '"preshared_key"', '"password"', '"token"', '"secret"', '"authorization"'):
    if forbidden in allowed:
        raise SystemExit(f"Sensitive event metadata key must not be allow-listed: {forbidden}")

# Preserve the useful layered TCP diagnostics from the earlier implementation.
for token in (
    "val tcpAttempts: Int = 0",
    "var tcpElapsedTotal = 0L",
    "tcpAttempts++",
    "tcpElapsedTotal += SystemClock.elapsedRealtime() - tcpStart",
    "tcp = DiagnosticStep(false, tcpElapsedTotal, lastTcpError)",
    "tcpAttempts = tcpAttempts",
):
    if token not in diagnostics:
        raise SystemExit(f"Layered TCP diagnostics regressed: {token}")
if '"tcp_attempts" to if (stage == "TCP") item.tcpAttempts.toString() else "0"' not in activity:
    raise SystemExit("Network Lab no longer exports TCP attempt counts")
if '.append(item.tcpAttempts).append(" попыток)")' not in activity:
    raise SystemExit("Network Lab no longer displays TCP attempt counts")

# ADR-0005: guard the bounded MTProto handshake, secret-rotation and recovery lifecycle.
# Obfuscated2 rejection diagnostics expose only safe marker booleans, never bytes or keys.
inspector = (root / "core/src/main/kotlin/com/kotestrategyz/core/MtProtoHandshakeInspector.kt").read_text(encoding="utf-8")
secret_store = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoSecretStore.kt").read_text(encoding="utf-8")
relay_service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
awg_controller = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")
awg_activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")
for token in (
    "fun diagnose(handshake: ByteArray, secret: ByteArray)",
    "abridgedMarkerValid",
    "intermediateMarkerValid",
    "paddedIntermediateMarkerValid",
    "secret_or_obfuscated_header_mismatch",
):
    if token not in inspector:
        raise SystemExit(f"Safe Obfuscated2 handshake diagnosis missing: {token}")
for token in (
    "fun rotate(): String",
    'putString(ENCRYPTED_PREF, encrypted).commit()',
    "MTPROTO_SECRET_STORE_UNAVAILABLE",
):
    if token not in secret_store:
        raise SystemExit(f"Explicit encrypted MTProto secret rotation missing: {token}")
for token in (
    "showRotateMtProtoSecretDialog()",
    "Старая ссылка в Telegram перестанет работать",
    "AmneziaMtProtoRelayService.reconfigure(applicationContext)",
):
    if token not in awg_activity:
        raise SystemExit(f"Telegram secret rotation/relink UI missing: {token}")
for token in (
    "ACTION_RECONFIGURE_MTPROTO && startJob?.isActive == true",
    '"mtproto_relay_reconfigured"',
    '"SECRET_ROTATION_RECONFIGURE_FAILED"',
    "fun reconfigure(context: android.content.Context)",
    "awaitAwgReadyForCandidateProbe()",
    "currentAwgIsDead",
):
    if token not in relay_service:
        raise SystemExit(f"MTProto readiness/secret reconfiguration contract missing: {token}")

# A live relay may ignore only a duplicate START for the same route mode.
for token in (
    "activeMode != requestedMode",
    "intent?.action == ACTION_START",
    "return onStartCommand(",
    "ACTION_RECONFIGURE_MTPROTO",
    '"duplicate_same_route_mode"',
    '"active_route_mode"',
    '"requested_route_mode"',
):
    if token not in relay_service:
        raise SystemExit(f"Mode-aware MTProto START dedup contract missing: {token}")

# AWG connect must reconfigure an existing relay, not send a duplicate START.
connect_body = awg_controller.split("fun connect(context: Context, configText: String)", 1)[1].split(
    "catch (error: Exception)", 1
)[0]
if "AmneziaMtProtoRelayService.reconfigure(context.applicationContext)" not in connect_body:
    raise SystemExit("AWG connect must reconfigure an existing MTProto relay after TUN_UP")
if "AmneziaMtProtoRelayService.start(context.applicationContext)" in connect_body:
    raise SystemExit("AWG connect must not send a duplicate relay START")

# Direct-unavailable guidance must distinguish an already-running AWG tunnel and
# offer an explicit, logged route switch instead of asking the user to enable it again.
if "AmneziaWG уже включён" not in awg_activity or "Переключить на AWG_ONLY" not in awg_activity:
    raise SystemExit("DIRECT-unavailable UI must offer AWG_ONLY when the AWG tunnel is already up")
if '"reason" to "direct_unavailable_awg_tunnel_up"' not in awg_activity:
    raise SystemExit("AWG route-switch recommendation must carry a stable reason")
if '"mtproto_route_mode_changed"' not in awg_activity or '"from" to previousMode' not in awg_activity or '"to" to mode' not in awg_activity:
    raise SystemExit("User route-mode changes must log from/to mode and reason")
fallback_dialog = awg_activity.split("private fun showMtProtoDirectTcpFallbackDialog()", 1)[1].split(
    "private fun showMtProtoRouteModeDialog()", 1
)[0]
if "AmneziaMtProtoRelayService.reconfigure(applicationContext)" not in fallback_dialog:
    raise SystemExit("Changing direct-TCP fallback policy must reconfigure the active relay")

# AWG connect must compare against the pre-connect peer timestamp. A recent
# pre-existing handshake must not be accepted via a loose negative time window.
connect_flow = awg_activity.split("private fun connect(config: String, displayName: String)", 1)[1].split(
    "private fun disconnect()", 1
)[0]
for token in (
    "val baselineHandshake = AmneziaWgController.lastHandshakeEpochSeconds()",
    "val connectStartedAt = System.currentTimeMillis() / 1000L",
    "waitForPeerHandshake(connectStartedAt, baselineHandshake)",
    "snapshot.handshakeEpochSeconds > baselineHandshake",
    "snapshot.handshakeEpochSeconds >= connectStartedAt",
):
    if token not in connect_flow:
        raise SystemExit(f"AWG connect must require a post-connect peer handshake: {token}")
if "connectStartedAt - 5L" in connect_flow:
    raise SystemExit("AWG connect must not accept a stale handshake from five seconds before startup")
for token in (
    "var handshakeRetryAttempted = false",
    "if (!peerConfirmed)",
    "AmneziaWgController.disconnect(applicationContext)",
    "delay(750L)",
    "AmneziaWgController.connect(this@AmneziaWgActivity, splitConfig)",
    "val finalNetwork = if (peerConfirmed) \"\" else withContext(Dispatchers.IO)",
    'status.text = "Пир не отвечает ($finalNetwork). " +',
    "Пир не отвечает ($finalNetwork)",
    "Попробуйте Wi-Fi или другой профиль AmneziaWG.",
):
    if token not in connect_flow and token not in awg_activity:
        raise SystemExit(f"AWG peer timeout must trigger one clean tunnel retry and actionable network guidance: {token}")
for token in (
    '"awg_peer_handshake_not_confirmed"',
    '"attempt" to "2"',
    '"endpoint" to (snapshot.endpoint ?: "unknown")',
    '"network" to snapshot.network',
):
    if token not in awg_controller:
        raise SystemExit(f"AWG peer timeout diagnostics must include endpoint/network: {token}")
if not (
    connect_flow.index("val baselineHandshake = AmneziaWgController.lastHandshakeEpochSeconds()")
    < connect_flow.index("val connectStartedAt = System.currentTimeMillis() / 1000L")
    < connect_flow.index("AmneziaWgController.connect(this@AmneziaWgActivity, splitConfig)")
):
    raise SystemExit("AWG handshake baseline and connect timestamp must be captured immediately before connect")

# A confirmed peer handshake cancels and generation-fences a pending underlay watchdog.
confirmed_body = awg_controller.split("fun recordPeerHandshakeResult(context: Context, confirmed: Boolean)", 1)[1].split(
    "private fun startPhysicalNetworkPublication", 1
)[0]
for token in ("peerCheckGeneration.incrementAndGet()", "peerCheckTask?.cancel(false)", "peerCheckTask = null"):
    if token not in confirmed_body:
        raise SystemExit(f"Confirmed AWG handshake must cancel stale peer watchdog: {token}")
for token in (
    '"stage" to "dns"',
    '"negative_cache" to "false"',
    '"MTPROTO_WS_DNS_FAILED"',
    "|stage=",
    "key(context, dcId, host, address, stage, networkHandle)",
):
    if token not in connector:
        raise SystemExit(f"Stage-separated DNS/TCP/TLS verdict contract missing: {token}")

# The DIRECT no-network state preserves the listener and bounds client waiting.
for token in (
    "fun setWaitingForNetwork(waiting: Boolean)",
    "MTPROTO_WAITING_FOR_NETWORK",
    "client_wait_limit_ms",
):
    if token not in server:
        raise SystemExit(f"DIRECT WAITING_FOR_NETWORK listener contract missing: {token}")


# Secret recovery must commit a replacement before the relay can consume it.
for token in (
    "fun loadOrCreateResult(): LoadResult",
    'return@synchronized regenerateAfterReadFailure(error, "decrypt")',
    'return@synchronized regenerateAfterReadFailure(error, "open")',
    "private fun regenerateAfterReadFailure(error: Exception, stage: String): LoadResult",
    "LoadResult(replacement, true, error.javaClass.simpleName, stage)",
    'preferences.getString(ENCRYPTED_PREF, null)',
    "private fun useEphemeral(error: Exception, stage: String): LoadResult",
    'return useEphemeral(failure, "encrypt_after_$stage")',
    'return useEphemeral(failure, "write_after_$stage")',
    '"memory_only:$stage"',
    "Never downgrade to plaintext",
    "preferences.edit().putString(ENCRYPTED_PREF, encryptedReplacement)",
):
    if token not in secret_store:
        raise SystemExit(f"MTProto secret recovery contract missing: {token}")
for token in (
    "result.regenerated",
    '"mtproto_secret_regenerated"',
    '"store_error_class" to (result.storeErrorClass ?: "unknown")',
    '"stage" to (result.stage ?: "decrypt")',
    "Секрет Telegram-прокси пересоздан, обновите прокси в Telegram по ссылке",
):
    if token not in relay_service:
        raise SystemExit(f"MTProto relay secret recovery UI/logging missing: {token}")

# Route-mode changes are serialized and restart-throttled; unchanged settings
# must not continuously recycle the loopback listener.
for token in (
    "lastModeRestartAtMs",
    "now - lastModeRestartAtMs >= 30_000L",
    'restartListener(activeSettings ?: settings, "ROUTE_MODE_CHANGED", next)',
    "lastModeRestartAtMs = SystemClock.elapsedRealtime()",
):
    if token not in relay_service:
        raise SystemExit(f"MTProto route-mode idempotence contract missing: {token}")


# DIRECT native-TCP negative cache is short and periodically re-probed.
for token in (
    "private val cooldownMs: Long = 25_000L",
    "private val cooldownProbeIntervalMs: Long = 10_000L",
    "fun shouldProbeDuringCooldown(key: MtProtoEndpointKey): Boolean",
    "TCP_CONNECTION_REFUSED(false)",
    "TCP_CONNECT_TIMEOUT(true)",
):
    if token not in endpoint_policy:
        raise SystemExit(f"DIRECT TCP negative-cache policy missing: {token}")
if "tcpEndpointHealth.shouldProbeDuringCooldown(endpointKey)" not in server:
    raise SystemExit("DIRECT TCP negative cache must permit periodic recovery probes")
for token in (
    "lastWebSocketRaceSkippedNegativeCacheByDc",
    "MTPROTO_DC_SKIPPED_NEGATIVE_CACHE",
    '"reason" to "negative_cache"',
    "val negativeCacheSkip = error.message == \"MTPROTO_DC_SKIPPED_NEGATIVE_CACHE\"",
):
    if token not in server:
        raise SystemExit(f"Cached DC skip must not count as a probe failure: {token}")


# Repeated explicit reconfigure requests must not restart a healthy listener when
# the exact Android route binding and Telegram secret are already active.
reconfigure_body = relay_service.split(
    "if (intent?.action == ACTION_RECONFIGURE_MTPROTO && startJob?.isActive == true)", 1
)[1].split("if (intent?.action == ACTION_RECOVER", 1)[0]
for token in (
    "val currentBinding = selectedRoute",
    "relay?.isRunning() == true",
    "activeSettings?.secretHex == secret",
    "isSameRouteBinding(currentBinding, binding)",
    '"mtproto_reconfigure_skipped"',
    '"same_route_and_secret"',
):
    if token not in reconfigure_body:
        raise SystemExit(f"Idempotent MTProto reconfigure contract missing: {token}")

binding_compare = relay_service.split("private fun isSameRouteBinding(", 1)[1].split(
    "private fun restartListener(", 1
)[0]
for token in (
    "current.mode == requested.mode",
    "current.route == requested.route",
    "current.routeName == requested.routeName",
    "current.routeIdentity == requested.routeIdentity",
    "current.allowDirectTcpFallback == requested.allowDirectTcpFallback",
    "current.allowIpv6DirectRoute == requested.allowIpv6DirectRoute",
):
    if token not in binding_compare:
        raise SystemExit(f"MTProto route-binding identity comparison missing: {token}")


# AUTO route admission must prove real TCP reachability over the exact bound
# Android Network; a fresh AWG peer handshake alone is not data-plane proof.
auto_route_selection = relay_service.split(
    "private fun buildSelectedRouteBinding(", 1
)[1].split("private suspend fun selfCheckAndRepair(", 1)[0]
for token in (
    "raceAutoRouteCandidates(awgVpnNetwork!!, physical!!, handshakeFresh)",
    "probeAutoCandidate(awgVpnNetwork!!)",
    "probeAutoCandidate(candidate, candidate::isReady)",
    "selectedAutoRoute == com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG",
    "selectedAutoRoute == com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK",
    '"mtproto_auto_route_probe_completed"',
    "physicalNetworkValidated = physicalRouteAdmitted",
    "autoProbeWinner == null",
    "selectedAutoRoute = autoProbeWinner",
    '"mtproto_auto_route_probe_exhausted"',
    '"data_plane_verified" to "false"',
    '"listener_policy" to "waiting_for_verified_route"',
    'routeName = "waiting"',
    'routeIdentity = "unavailable:AUTO"',
    'route = com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE',
    'allowDirectTcpFallback = false',
):
    if token not in auto_route_selection:
        raise SystemExit(f"AUTO route must be gated by a verified bound TCP probe: {token}")
# Scope this guard to the route-policy availability object. The separate
# DIRECT-TCP fallback policy legitimately receives physicalReady as an
# eligibility input; that must not be mistaken for AUTO route admission.
route_availability = auto_route_selection.split(
    "MtProtoRouteAvailability(", 1
)[1].split("),", 1)[0]
if "physicalNetworkValidated = physicalReady," in route_availability:
    raise SystemExit("AUTO must not admit DIRECT based on physical validation alone")
if "awgNetworkReady = awgIdentityReady" in auto_route_selection:
    raise SystemExit("AUTO must not admit AWG based on handshake/network identity alone")
if "awgNetworkReady = current.route != com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG && awgIdentityReady" not in auto_route_selection:
    raise SystemExit("AUTO must not retain AWG admission after its route probe fails")


if '"mtproto_awg_upstream_ready"' in relay_service:
    raise SystemExit("A peer handshake must not be logged as proven AWG upstream readiness")
if '"mtproto_awg_route_identity_ready"' not in relay_service:
    raise SystemExit("AWG handshake/network identity must have a distinct diagnostic event")

# A route binding is committed only after the replacement listener has started.
mode_change = relay_service.split(
    "if (now - lastModeEvaluationAtMs", 1
)[1].split("if (candidate != null)", 1)[0]
if mode_change.index('restartListener(activeSettings ?: settings, "ROUTE_MODE_CHANGED", next)') > mode_change.index("selectedRoute = next"):
    raise SystemExit("Route-mode transition must publish only the started binding")
for token in (
    "val generation = underlayChangeGeneration.get()",
    'throw java.io.IOException("MTPROTO_ROUTE_MODE_CHANGE_SUPERSEDED")',
    "underlayChangeGeneration.get() != generation",
):
    if token not in mode_change:
        raise SystemExit(f"Route-mode transition must be generation-fenced: {token}")

repair = relay_service.split("private suspend fun selfCheckAndRepair()", 1)[1].split(
    "private suspend fun runHealthProbe(", 1
)[0]
repair_restart = repair.index('restartListener(settings, "SELF_DIAGNOSTIC_REPAIR", binding)')
repair_publish = repair.index("selectedRoute = binding", repair_restart)
repair_generation_check = repair.index("if (!isCurrentGeneration())", repair_restart)
if repair_publish < repair_generation_check:
    raise SystemExit("Self-repair must not publish a route before its generation fence")

handover = relay_service.split("private fun processUnderlayNetworkChanged(", 1)[1]
handover_restart = handover.index('restartListener(settings, "UNDERLAY_NETWORK_CHANGED", next)')
handover_publish = handover.index("selectedRoute = next")
handover_generation_check = handover.index("if (underlayChangeGeneration.get() != recoveryGeneration)", handover_restart)
if handover_publish < handover_generation_check:
    raise SystemExit("Underlay recovery must not publish a route before its generation fence")

# AUTO must try usable addresses rather than trusting DNS answer order.
awg_probe = relay_service.split(
    "private fun probeAutoCandidate(\n        network: Network", 1
)[1].split("private fun probeAutoCandidate(\n        physical:", 1)[0]
for token in (
    "filterIsInstance<java.net.Inet4Address>()",
    "for (address in addresses)",
    "AUTO_ROUTE_RACE_TIMEOUT_MS",
    "verifyAwgSocketSource(socket) && stillValid()",
):
    if token not in awg_probe:
        raise SystemExit(f"AWG AUTO probe must try bounded IPv4 candidates: {token}")
if "firstOrNull()" in awg_probe:
    raise SystemExit("AWG AUTO probe must not trust the first DNS answer")

physical_probe = relay_service.split(
    "private fun probeAutoCandidate(\n        physical:", 1
)[1].split("private fun awaitAwgReadyForCandidateProbe(", 1)[0]
for token in (
    "physical.supportsIpv6()",
    "it is java.net.Inet4Address || (ipv6Supported && com.kotestrategyz.core.MtProtoIpv6AddressPolicy.isGlobalUnicast(it))",
    "sortedBy { if (it is java.net.Inet4Address) 0 else 1 }",
    "for (address in addresses)",
    "AUTO_ROUTE_RACE_TIMEOUT_MS",
    "physical.verifySocketSource(socket) && stillValid()",
):
    if token not in physical_probe:
        raise SystemExit(f"Physical AUTO probe must try supported bounded address candidates: {token}")
if "firstOrNull()" in physical_probe:
    raise SystemExit("Physical AUTO probe must not trust the first DNS answer")

# Every upstream candidate failure must expose the transport/protocol phase,
# not collapse post-connect timeouts into an unhelpful "unknown" stage.
proxy_server = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt").read_text(encoding="utf-8")
for token in (
    '"stage" to stage',
    'return "dns"',
    'return "tcp_connect"',
    'return "tls_handshake"',
    'return "mtproto_handshake"',
    '(?:MTPROTO_WEBSOCKET_ROUTE_FAILED|MTPROTO_WSS_CANDIDATES_FAILED|MTPROTO_WSS_NO_CANDIDATES):([a-z_]+)',
    'throw IOException("MTPROTO_WEBSOCKET_ROUTE_FAILED", lastError)',
    'MTPROTO_HANDSHAKE_FAILED',
    'val failedStage = if (selected != null) "mtproto_handshake" else failureStage(error)',
):
    if token not in proxy_server:
        raise SystemExit(f"MTProto failure-stage classification missing: {token}")
if '"stage" to "connect"' in proxy_server:
    raise SystemExit("TCP connect failures must use stage=tcp_connect")
if "val resolvedAddresses = try {" not in proxy_server or "MTPROXY_NO_ALLOWED_ADDRESS" not in proxy_server:
    raise SystemExit("MTProxy IPv6 policy rejection must remain distinct from DNS resolution failure")
if 'message.contains("MTPROXY_NO_IP_ADDRESS")' not in proxy_server:
    raise SystemExit("An empty DNS answer must remain classified as DNS, not unknown")
if 'message.contains("MTPROXY_NO_ALLOWED_ADDRESS")' not in proxy_server or 'return "candidate_policy"' not in proxy_server:
    raise SystemExit("MTProxy candidates rejected by route/IP-family policy must classify as candidate_policy")
if 'if (current is javax.net.ssl.SSLException) return "tls_handshake"' not in proxy_server or proxy_server.index('if (current is javax.net.ssl.SSLException) return "tls_handshake"') > proxy_server.index('current is SocketTimeoutException'):
    raise SystemExit("TLS read timeouts must not be mislabeled as TCP connect failures")
if 'var failureStage = "socket_prepare"' not in proxy_server or '"stage" to failureStage' not in proxy_server:
    raise SystemExit("Local socket preparation/binding failures must retain their own diagnostic stage")

print("KSZ MTProto session correlation, handshake diagnostics, secret rotation, staged cache, layered diagnostics, and AUTO route probe contract: OK")

# The connector must preserve the stage at which each WSS candidate failed.
# These are distinct failure domains and must remain visible to diagnostics.
# In particular, HTTP Upgrade failures happen after TCP and TLS have succeeded.
for token in (
    'failureStage = "tcp_connect"',
    'failureStage = "tls_handshake"',
    'failureStage = "websocket_upgrade"',
    'record("mtproto_ws_tls_handshake_failed"',
    'record("mtproto_ws_upgrade_response_received"',
    'record("mtproto_ws_upgrade_succeeded"',
    'throw IOException("MTPROTO_WEBSOCKET_ROUTE_FAILED:$lastFailureStage", lastError)',
    'lastFailureStage = "negative_cache"',
    '"reason" to "negative_cache"',
):
    if token not in connector:
        raise SystemExit(f"MTProto WSS stage boundary regression: missing {token}")
negative_cache_branch = connector.split(
    "if (useNegativeCache && MtProtoWsFailureCache.isFailed(eventContext, dcId, host, addressText, networkHandle = cacheNetworkHandle))",
    1,
)[1].split("val candidate = Socket()", 1)[0]
if 'lastFailureStage = "negative_cache"' not in negative_cache_branch:
    raise SystemExit("Exhausting WSS candidates through the TCP negative cache must not be mislabeled as DNS")
