#!/usr/bin/env python3
"""Regression checks for exact AmneziaWG binding, relay status and network recovery."""
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
server = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt").read_text(encoding="utf-8")
activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")
connector = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoTlsWebSocketConnector.kt").read_text(encoding="utf-8")
tls_matrix = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/TelegramTlsMatrixProbe.kt").read_text(encoding="utf-8")
route_catalog = (root / "core/src/main/kotlin/com/kotestrategyz/core/MtProtoDcRouteCatalog.kt").read_text(encoding="utf-8")
last_good_store = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoLastGoodRouteStore.kt").read_text(encoding="utf-8")

route_policy = (root / "core/src/main/kotlin/com/kotestrategyz/core/MtProtoRouteModePolicy.kt").read_text(encoding="utf-8")

# A fresh install must be able to start the loopback MTProto relay without AWG.
# Explicitly saved AWG_ONLY remains a valid user choice; only the missing-key
# default changes to AUTO, whose policy still prefers a verified AWG route.
for source_name, source in (("service", service), ("activity", activity)):
    if 'getString("ksz_mtproto_route_mode", com.kotestrategyz.core.MtProtoRouteMode.DEFAULT.name)' not in source:
        raise SystemExit(f"{source_name} must use the shared AUTO default for an unset route preference")
if "val DEFAULT: MtProtoRouteMode = AUTO" not in route_policy:
    raise SystemExit("Fresh-install MTProto route default must be AUTO")
if "MtProtoRouteMode.DEFAULT" not in service:
    raise SystemExit("MTProto service must parse missing route preferences as AUTO")
if "DIRECT_WSS" not in activity or "без обязательного VPN" not in activity:
    raise SystemExit("MTProto route selector must disclose the independent physical WSS option")

for item in (
    'setOnClickListener { startLocalMtProtoAndOpenTelegram() }',
    'AmneziaMtProtoRelayService.start(applicationContext)',
    'withTimeoutOrNull(15_000L)',
    'ksz_mtproto_proxy_running',
    'openLocalMtProtoInTelegram()',
):
    if item not in activity:
        raise SystemExit(f"Telegram local relay tap-to-start flow is incomplete: {item}")

# With no other VPN active, the local proxy owns a normal foreground service.
# Only an already-running ByeDPI VpnService may host the same listener itself.
start_body = service[service.index("fun start(context: android.content.Context)"):service.index("fun reconfigure(context: android.content.Context)")]
if 'Intent(context, AmneziaMtProtoRelayService::class.java).setAction(ACTION_START)' not in start_body:
    raise SystemExit("Local MTProto must start its standalone service when no VPN service owns it")
if "context.startForegroundService(intent)" not in start_body or "context.startService(intent)" not in start_body:
    raise SystemExit("Standalone MTProto service must support foreground startup on Android 8+ and legacy startup")

candidate_probe = (root / "core/src/main/kotlin/com/kotestrategyz/core/MtProtoCandidateProbe.kt").read_text(encoding="utf-8")

handover_start = service.index("private fun onUnderlayNetworkChanged(")
handover_end = service.index("@Synchronized", handover_start)
handover_body = service[handover_start:handover_end]
awg_only_guard = handover_body.find("if (requestedMode == com.kotestrategyz.core.MtProtoRouteMode.AWG_ONLY)")
generation_advance = handover_body.find("underlayChangeGeneration.incrementAndGet()")
if awg_only_guard < 0 or generation_advance < 0 or awg_only_guard > generation_advance:
    raise SystemExit("AWG_ONLY handover must return before invalidating relay generation or restarting listener")
for token in (
    '"mtproto_underlay_change_ignored"',
    '"awg_tunnel_independent_of_physical_underlay"',
    '"mode" to requestedMode.name',
):
    if token not in handover_body:
        raise SystemExit(f"AWG_ONLY handover must be logged without relay restart: {token}")

required_service = [
    "vpnSessionId",
    'vpnSessionId(caps) == "kszawg"',
    "vpnNetworks.size == 1 && AmneziaWgController.isTunnelUp()",
    "single_vpn_fallback",
    "verifyAwgSocketSource",
    "getLinkProperties(awgNetwork)?.linkAddresses",
    "connectivity.allNetworks.forEach",
    "buildSelectedRouteBinding",
    "MtProtoRouteModePolicy.select",
    "prepareSocket = { socket -> prepareAwgSocket(socket) }",
    "verifyConnected = { socket -> verifyAwgSocketSource(socket) }",
    "resolveHost = { host -> resolveAwgHost(host) }",
    "selected.bindSocket(socket)",
    "selected.verifySocketSource(socket)",
    "selected.resolveHost(host)",
    'allowDirectTcpFallback = directTcpAllowed',
    'ksz_mtproto_direct_tcp_fallback_opt_in',
    "MtProtoFallbackPolicy.canAttempt",
    "ROUTE_POLICY_RECONFIGURE_FAILED",
    "relayRestartMutex.withLock",
    "underlayChangeGeneration",
    "underlayRecoveryStateLock",
    "underlayChangeGeneration.incrementAndGet()",
    "delay(1_500)",
    "exactMatches.size > 1 -> null",
    "exactMatches.size == 1 -> exactMatches.single().first",
    "else -> null",
    "awg_network_changed_during_bind",
    "registerNetworkCallback(request, callback)",
    "onUnderlayNetworkChanged(",
    '"RECOVERING"',
    '"ROUTE_ERROR"',
    '"ksz_mtproto_proxy_state"',
    '"ksz_mtproto_proxy_error"',
    '"ksz_mtproto_proxy_clients"',
]
missing = [item for item in required_service if item not in service]
if missing:
    raise SystemExit("Missing AmneziaWG/MTProto safeguards: " + "; ".join(missing))

# Fallback permission must be computed from the explicit preference and route
# admission policy, not hard-coded differently for AWG and physical mode.
for item in [
    "val directTcpAllowed = mode != com.kotestrategyz.core.MtProtoRouteMode.DIRECT_WSS &&",
    "com.kotestrategyz.core.MtProtoFallbackPolicy.canAttempt(",
    "allowDirectTcp = directTcpFallbackEnabled(prefs, mode)",
    "allowDirectTcpFallback = directTcpAllowed",
    "mode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_ONLY ||",
    'prefs.getBoolean("ksz_mtproto_direct_tcp_fallback_opt_in", false)',
]:
    if item not in service:
        raise SystemExit(f"MTProto TCP fallback policy wiring is missing: {item}")
# The UNAVAILABLE binding intentionally hard-disables fallback. Reject only a
# permissive hard-coded TRUE; the route-specific FALSE is the fail-closed sentinel.
if "allowDirectTcpFallback = true" in service:
    raise SystemExit("MTProto TCP fallback must not be hard-coded permissively per route")
waiting_route_start = service.index('routeName = "waiting"')
waiting_route_end = service.index("return binding", waiting_route_start)
if "allowDirectTcpFallback = false" not in service[waiting_route_start:waiting_route_end]:
    raise SystemExit("UNAVAILABLE route must explicitly disable direct TCP fallback")
if "mode != com.kotestrategyz.core.MtProtoRouteMode.DIRECT_WSS" not in service:
    raise SystemExit("DIRECT_WSS must force native TCP fallback off regardless of global opt-in")

# DIRECT_ONLY is explicit user intent and permits native TCP; AUTO keeps the
# preference opt-in, while DIRECT_WSS never falls back to native TCP.
required_fallback_ui = [
    "ksz_mtproto_direct_tcp_fallback_opt_in",
    "showMtProtoDirectTcpFallbackDialog()",
    "Прямой TCP fallback: ",
    "По умолчанию выключено.",
]
missing = [item for item in required_fallback_ui if item not in activity]
if missing:
    raise SystemExit("MTProto direct TCP fallback UI is missing: " + "; ".join(missing))

if 'mapOf("route" to routeLabel) + details' not in server:
    raise SystemExit("Every MTProto transport event must identify its selected upstream route")

if "connectRelay(route, handshake)" not in server:
    raise SystemExit("MTProto transport selection must receive the original client handshake")
selection_start = server.index("private fun connectRelay(")
selection_end = server.index("private data class ConnectedWebSocketCandidate", selection_start)
selection_body = server[selection_start:selection_end]
for item in (
    "val selectionLock = selectionLockFor(route.dcId)",
    "val selectionLockWaitMs = maxOf(MIN_ROUTE_SELECTION_WAIT_MS, connectTimeoutMillis.toLong() + 4_000L)",
    "selectionLock.tryLock(selectionLockWaitMs, TimeUnit.MILLISECONDS)",
    '"reason" to "dc_probe_in_flight_wait_timeout"',
    'throw IOException("MTPROTO_DC_PROBE_WAIT_TIMEOUT")',
):
    if item not in selection_body:
        raise SystemExit(f"MTProto per-DC bounded candidate selection missing: {item}")
if "private const val MIN_ROUTE_SELECTION_WAIT_MS = 12_000L" not in server:
    raise SystemExit("MTProto per-DC route-selection wait must retain its 8-second minimum")
if "relaySelectionLock" in selection_body or "selectionLock.lock()" in selection_body:
    raise SystemExit("MTProto candidate selection must not use a global or unbounded lock")
if "openedTransport.send(session.relayInit)" not in server:
    raise SystemExit("Direct relay must send the 64-byte Obfuscated2 init upstream")
if "openedProxySession.proxyInit" not in server:
    raise SystemExit("Configured MTProxy candidate must send its Obfuscated2 init upstream")
if "receiveExactly(MtProtoHandshakeInspector.HANDSHAKE_SIZE)" in server:
    raise SystemExit("Live relay must not wait for a 64-byte server handshake before forwarding client data")
if "mtproto_obfuscated2_server_handshake_wait_started" in server:
    raise SystemExit("Obsolete server-handshake wait diagnostic remains in live relay")
if "mtproto_req_pq_sent" in server or "mtproto_transport_protocol_healthy" in server:
    raise SystemExit("Live client relay must not inject a synthetic req_pq health probe")
for item in [
    "for (host in orderedHosts)",
    "route.copy(websocketHosts = listOf(target.host))",
    "lastKnownGoodWebSocketByDc",
    '"candidate_host" to winner.target.host',
    "mtproto_obfuscated2_client_init_sent",
     "mtproto_relay_circuit_opened",
    "mtproto_relay_circuit_recovered",
    "timeout_",
]:
    if item not in server:
        raise SystemExit(f"MTProto handshake/circuit diagnostics are missing: {item}")
if "val session = MtProtoCryptoSession.create(clientHandshake, settings.secretBytes())" not in server:
    raise SystemExit("Each fallback candidate must get a fresh MTProto cipher session")

if "vpnNetworks.firstOrNull" in service[service.index("private fun prepareAwgSocket"):service.index("private fun recordRouteFailure")]:
    raise SystemExit("MTProto must not bind to the first arbitrary VPN network")

if "vpnNetworks.singleOrNull()?.first" in service:
    raise SystemExit("Android 10+ must log and guard the single-VPN fallback using AWG state")

profiles_store = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/SavedAmneziaProfilesStore.kt").read_text(encoding="utf-8")
for item in [
    '"AES/GCM/NoPadding"', '"AndroidKeyStore"', "MAX_PROFILES = 20",
    "MAX_TOTAL_CHARS = 1024 * 1024", "AtomicFile", "noBackupFilesDir",
    "file.startWrite()", "file.finishWrite(output)", "file.failWrite(output)",
    "fun list(context: Context)",
    "fun upsert(context: Context", "fun markSuccessful(context: Context",
    "fun rename(context: Context", "fun delete(context: Context",
    "SavedAmneziaConfigStore.load(context)", "persist(context, listOf(migrated))",
]:
    if item not in profiles_store:
        raise SystemExit(f"Encrypted AmneziaWG multi-profile storage is missing: {item}")
if "getSharedPreferences(" in profiles_store:
    raise SystemExit("Encrypted AWG profile library must use atomic no-backup file storage, not large SharedPreferences blobs")
if 'private const val FILE_NAME = "ksz-awg-profiles-v1.enc"' not in profiles_store:
    raise SystemExit("Encrypted AWG profile storage must declare its AtomicFile name")
if "import kotlinx.coroutines.withTimeoutOrNull" not in service:
    raise SystemExit("MTProto standalone relay handover must import coroutine timeout support")
generator = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgConfigGenerator.kt").read_text(encoding="utf-8")
for item in [
    "KeyPair()", "Key.fromBase64", "AWG_HEADER_VALUES_MUST_BE_UNIQUE",
    "VpnConfigParser.parse(config)", "VpnProtocol.AMNEZIA_WG",
    "AWG_SERVER_PUBLIC_KEY_INVALID", "AWG_GENERATED_CONFIG_INVALID", "PresharedKey",
]:
    if item not in generator:
        raise SystemExit(f"AmneziaWG client config generator validation is missing: {item}")
for item in [
    "updateMtProtoIndicator(mtState, mtHealthy)",
    "KszTheme.success", "KszTheme.warning", "KszTheme.statusError",
    "Состояние MTProto",
]:
    if item not in activity:
        raise SystemExit(f"MTProto connection quality indicator is missing: {item}")
for item in [
    "showProfilesDialog()", "showProfileActions(profile:", "SavedAmneziaProfilesStore.upsert(",
    "SavedAmneziaProfilesStore.markSuccessful(", "SavedAmneziaProfilesStore.rename(",
    "SavedAmneziaProfilesStore.delete(", "showConfigBuilderDialog()",
    "AmneziaWgConfigGenerator.generate(", "awg_profile_generated", "Скопировать public key",
    "PresharedKey · необязательно",
]:
    if item not in activity:
        raise SystemExit(f"AmneziaWG profile manager UI is missing: {item}")

recovery_patch = (root / "scripts/patch-dpi-startup-recovery.py").read_text(encoding="utf-8")
for item in [
    "AmneziaMtProtoRelayService.stopStandaloneAndAwait(applicationContext)",
    "runCatching { startMtProtoProxy() }",
    "KszEventLog.record(this, \"dpi_start_succeeded\"",
]:
    if item not in recovery_patch:
        raise SystemExit(f"Final ByeDPI startup patch lost MTProto handover: {item}")
handover_at = recovery_patch.index("AmneziaMtProtoRelayService.stopStandaloneAndAwait(applicationContext)")
status_at = recovery_patch.index("updateStatus(ServiceStatus.Connected)", handover_at)
listener_at = recovery_patch.index("runCatching { startMtProtoProxy() }", status_at)
if not (handover_at < status_at < listener_at):
    raise SystemExit("ByeDPI startup must close standalone relay before opening embedded listener")

prepare_script = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")
if "AmneziaMtProtoRelayService.stop(applicationContext)" in prepare_script:
    raise SystemExit("ByeDPI startup handover must be owned by the final serialized startup patch")
for item in [
    "MtProtoPhysicalNetworkRoute.selectDefaultValidated(connectivity)",
    "verifyConnected = { socket -> physicalRoute.verifySocketSource(socket) }",
    "resolveHost = { host -> physicalRoute.resolveHost(host) }",
    'routeLabel = "direct"',
    "ACTION_RECONFIGURE_MTPROTO", "ACTION_STOP_MTPROTO",
    "AmneziaMtProtoRelayService.start(applicationContext)",
    'routeMode != "AWG_ONLY"',
    'restartMtProtoProxy("NETWORK_CHANGED")',
    'putString("ksz_mtproto_proxy_state", "STOPPED")',
    'putInt("ksz_mtproto_proxy_clients", 0)',
    '"ksz_mtproto_proxy_state", "ROUTE_ERROR"',
    '"ksz_mtproto_proxy_state", "DEGRADED"',
    '"ksz_mtproto_proxy_state", "READY"',
    '"ksz_mtproto_proxy_state", "RECOVERING"',
]:
    if item not in prepare_script:
        raise SystemExit(f"ByeDPI/MTProto single-owner route integration is missing: {item}")
if "MtProtoProxyServer(settings, prepareSocket = { socket -> protectMtProtoSocket(socket) }" in prepare_script:
    raise SystemExit("Legacy direct MTProto relay must use explicit physical Network DNS/socket binding")

relay_service = service
for item in [
    "appStatus.first == AppStatus.Running && appStatus.second == Mode.VPN",
    "ByeDpiVpnService::class.java",
    "ACTION_RECONFIGURE_MTPROTO",
    "ACTION_STOP_MTPROTO", "ACTION_RECOVER",
    "stopStandaloneAndAwait(context: android.content.Context)", "selfCheckAndRepair()",
    "mtproto_self_check_started", "mtproto_self_check_passed", "mtproto_self_repair_completed", "selfRepairJob?.isActive != true",
    "startupComplete", "pendingSelfRepair",
    '"ksz_mtproto_proxy_state", "STARTING"', '"MTPROTO_RELAY_STOP_TIMEOUT"',
]:
    if item not in relay_service:
        raise SystemExit(f"MTProto relay must delegate to the active ByeDPI VPN service: {item}")

self_repair_start = service.index("private suspend fun selfCheckAndRepair")
self_repair_end = service.index("private suspend fun runHealthProbe", self_repair_start)
self_repair = service[self_repair_start:self_repair_end]
for item in [
    "relayRestartMutex.withLock", 'restartListener(settings, "SELF_DIAGNOSTIC_REPAIR", binding)',
    "runHealthProbe(settings, timeoutMillis = 10_000)", "relay = null", "selectedRoute = null",
    'putBoolean("ksz_mtproto_proxy_running", directNetworkUnavailable && relay?.isRunning() == true)',
    'putString("ksz_mtproto_proxy_state", if (directNetworkUnavailable && relay?.isRunning() == true) "WAITING_FOR_NETWORK" else "ROUTE_ERROR")',
    "underlayChangeGeneration.get()", "underlayRecoveryStateLock",
    "mtproto_self_repair_superseded", 'recordSuperseded("health_publish")',
]:
    if item not in self_repair:
        raise SystemExit(f"MTProto self-repair is not generation-fenced and serialized: {item}")
if self_repair.index("val recoveryGeneration = underlayChangeGeneration.get()") > self_repair.index("buildSelectedRouteBinding(prefs)"):
    raise SystemExit("MTProto self-repair must capture its underlay generation before selecting a route")
probe_at = self_repair.index("val probe = runHealthProbe(settings, timeoutMillis = 10_000)")
health_publish_at = self_repair.index("val published = synchronized(underlayRecoveryStateLock)", probe_at)
ready_state_at = self_repair.index('putString("ksz_mtproto_proxy_state", if (probe.passed) "READY"', health_publish_at)
if not (probe_at < health_publish_at < ready_state_at):
    raise SystemExit("MTProto self-repair health publication must be fenced by the shared underlay state lock")

startup_start = service.index("startJob = scope.launch")
startup_end = service.index("startupComplete = true", startup_start)
startup = service[startup_start:startup_end]
for item in [
    "while (true)", "startupGeneration = underlayChangeGeneration.get()",
    "val binding = buildSelectedRouteBinding(prefs)", "server.start()",
    "synchronized(underlayRecoveryStateLock)", "selectedRoute = binding",
    "relay = server", "server.close()", "mtproto_startup_route_superseded",
    "startupStatePublished", "mtproto_startup_probe_superseded",
]:
    if item not in startup:
        raise SystemExit(f"MTProto startup route publication is not generation-fenced: {item}")
if startup.index("server.start()") > startup.index("synchronized(underlayRecoveryStateLock)"):
    raise SystemExit("MTProto startup must verify the generation after opening and before publishing the relay")

event_log_contract = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
for key in ['"source"', '"vpn_address_count"', '"route"', '"network_handle"', '"address_family"']:
    if key not in event_log_contract:
        raise SystemExit(f"Event log must allow-list safe route metadata: {key}")
for item in ['"vpn_ipv4_addresses_unavailable"', '"vpn_socket_source_mismatch"', '"vpn_address_count"', 'filterIsInstance<java.net.Inet4Address>()']:
    if item not in service:
        raise SystemExit(f"MTProto source verification is missing: {item}")
if service.index("connectivity.allNetworks.forEach") > service.index("connectivity.registerNetworkCallback(request, callback)"):
    raise SystemExit("Physical networks must be seeded before callback registration")

capability_callback_start = service.index("override fun onCapabilitiesChanged")
capability_callback_end = service.index("\n            }\n            // Seed existing physical networks", capability_callback_start)
capability_callback = service[capability_callback_start:capability_callback_end]
for item in ["previousDetails != details", '"capabilities_changed"', '"capabilities_lost"']:
    if item not in capability_callback:
        raise SystemExit(f"Physical-network capability transitions must trigger route recovery: {item}")

if "var lastClientCount = 0" not in service or "if (clientCount != lastClientCount)" not in service:
    raise SystemExit("Relay client-count preferences must only be persisted when the count changes")

if "fun activeClientCount(): Int = clients.size" not in server:
    raise SystemExit("MTProto relay does not expose live accepted-client count")

for item in [
    "MtProtoWsFailureCache", "tlsHandshakeTimeoutMillis",
    "probeWebSocketTargetsStaggered", "Thread.sleep(index * 300L)",
    "MtProtoProbeHandshake.create(secret, route.dcId, transport, isMedia)",
    "connectRelay(route, handshake)",
    "connectRelay(route, handshake)",
    "MtProtoPacketSplitter(transport)",
    "MtProtoPlainProbe.isResPq(decoded, transport, nonce)",
    '"stage" to "resPQ_nonce_matched"',
    "mtproto_dc_diagnostic_summary",
]:
    if item not in server + connector + candidate_probe:
        raise SystemExit(f"End-to-end Telegram transport selection is missing: {item}")
if "const val TTL_MS = 10 * 60 * 1000L" not in last_good_store or "transport != \"wss\"" not in last_good_store:
    raise SystemExit("Persistent last-good WSS route cache must retain its bounded ten-minute TTL and transport validation")
if "websocketIpv4Candidates" not in route_catalog:
    raise SystemExit("DC2 WebSocket IP cross-test matrix is missing")

if "MtProtoCandidateProbe.writeUpstream(" not in server:
    raise SystemExit("Candidate probe must use the tested upstream wire writer")
if "send(session.relayInit.copyOf())" not in candidate_probe:
    raise SystemExit("Candidate probe must send the generated no-secret relay init upstream")
if "session.encryptToTelegram(plainReqPq)" not in server or "session.decryptFromTelegram(encryptedReply)" not in server:
    raise SystemExit("Candidate probe must use the production upstream cipher stream")
if "mtproto_ws_close_received" not in connector:
    raise SystemExit("WSS close code/reason diagnostics are missing")


callback_start = service.index("private fun onUnderlayNetworkChanged")
callback_end = service.index("@Synchronized", callback_start)
callback = service[callback_start:callback_end]
if 'val next = buildSelectedRouteBinding(prefs)' not in callback:
    raise SystemExit("Underlay changes must re-select the configured MTProto route")
if 'selectedRoute = next' not in callback or 'restartListener(settings, "UNDERLAY_NETWORK_CHANGED", next)' not in callback:
    raise SystemExit("Underlay changes must rebuild the listener with the newly selected Network binding")
if 'val previousRouteName = selectedRoute?.routeName ?: "none"' not in callback or '"previous_route" to previousRouteName' not in callback or '"route" to next.routeName' not in callback:
    raise SystemExit("Route handover must record both the previous (or cleared) and newly selected route")

if "verifyConnected.invoke(socket)" not in server or "VPN_SOCKET_LEAK_BLOCKED" not in server:
    raise SystemExit("TCP fallback must verify the connected VPN source before use")

if "resolveHost: (String) -> Array<InetAddress>" not in server:
    raise SystemExit("MTProto server does not accept a network-scoped DNS resolver")
if "resolveHost = resolveHost" not in server:
    raise SystemExit("MTProto server does not pass its DNS resolver to the connector")
if "resolveHost(connectAddress)" not in connector:
    raise SystemExit("WebSocket endpoint lookup bypasses the injected VPN DNS resolver")
physical_route = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoPhysicalNetworkRoute.kt").read_text(encoding="utf-8")
if "resolveAwgHost(host)" not in service or "network.getAllByName(host)" not in service + physical_route:
    raise SystemExit("MTProto DNS is not resolved through the selected Android Network")
for item in [
    "requireStillSelectedAndValidated()",
    "sourceMatches",
    "Re-check after reading LinkProperties",
    "DNS can complete after Android has switched its default physical route.",
    "fun diagnosticDetails(): Map<String, String>",
    "MtProtoDirectNetworkSelectionPolicy.select(",
    "preferredNetworkHandle",
    "if (!isValidatedPhysical(caps))",
    "val networkIdentity: String get() = network.networkHandle.toString()",
]:
    if item not in physical_route:
        raise SystemExit(f"DIRECT sticky physical Network binding is missing: {item}")
if "MTPROTO_DIRECT_DEFAULT_NETWORK_CHANGED" in physical_route or "MTPROTO_DIRECT_NETWORK_AMBIGUOUS" in physical_route:
    raise SystemExit("DIRECT binding must not invalidate a selected Network merely because another default/candidate appears")
for item in [
    '"mtproto_direct_network_selection_failed"',
    '"mtproto_direct_network_selected"',
    '"mtproto_direct_socket_bound"',
    '"mtproto_direct_socket_bind_failed"',
    '"mtproto_direct_source_verified"',
    '"mtproto_direct_source_rejected"',
    "selected.diagnosticDetails()",
]:
    if item not in service:
        raise SystemExit(f"DIRECT route binding observability is missing: {item}")

activity_route = [
    'private fun showMtProtoRouteModeDialog()',
    'arrayOf("AUTO", "AWG_ONLY", "DIRECT_ONLY", "DIRECT_WSS")',
    '"ksz_mtproto_route_mode"',
    'AmneziaMtProtoRelayService.start(applicationContext)',
]
for item in activity_route:
    if item not in activity:
        raise SystemExit(f"MTProto route selector UI is missing: {item}")
for item in (
    'val deepLink = settings.telegramDeepLink()',
    'telegramState.text = "Локальный MTProto: 127.0.0.1:${settings.port}',
    "Прямое подключение недоступно в этой сети (TCP до Telegram не отвечает)",
    '.setPositiveButton("Настроить MTProxy") { _, _ -> showMtProxyDialog() }',
):
    if item not in activity:
        raise SystemExit(f"Telegram local proxy status/link UI is missing: {item}")

controller = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")
for item in [
    'routeMode == "AUTO" || routeMode == "DIRECT_ONLY" || routeMode == "DIRECT_WSS"',
    'if (routeMode == "AWG_ONLY")',
    '"mtproto_relay_kept_after_awg_disconnect"',
    '"ksz_mtproto_awg_routes_all_ipv4"',
]:
    if item not in controller:
        raise SystemExit(f"MTProto route mode lifecycle integration is missing: {item}")

if "AWG_VPN_NETWORK_UNAVAILABLE_FOR_DNS" not in service:
    raise SystemExit("MTProto DNS must fail closed instead of silently using physical-network DNS")

if "verifyConnected.invoke(candidate)" not in connector or connector.index("verifyConnected.invoke(candidate)") > connector.index("createSocket(candidate"):
    raise SystemExit("WebSocket source must be verified before TLS starts")

# The compact AmneziaWG card presents the same live state with a concise MTProto label.
# Keep this contract aligned with the actual UI instead of requiring removed legacy wording.
for item in [
    'telegramState.text = "MTProto · ${mtLabel} · клиентов: ${mtClients}"',
    'if (mtError.isNotBlank())',
    '"RECOVERING" -> "Восстановление"',
]:
    if item not in activity:
        raise SystemExit(f"AmneziaWG compact MTProto status is missing: {item}")

probe = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyHealthProbe.kt").read_text(encoding="utf-8")
upgrade_builder = (root / "core/src/main/kotlin/com/kotestrategyz/core/WebSocketUpgradeRequest.kt").read_text(encoding="utf-8")
if re.search(r"\\\\[rn]", connector) or re.search(r"\\\\[rn]", upgrade_builder):
    raise SystemExit("Kotlin sources must not contain double-escaped CR/LF sequences")
if "WebSocketUpgradeRequest.buildUpgradeRequest(path, host, key)" not in connector:
    raise SystemExit("WSS connector must use the tested HTTP Upgrade request builder")
if "write(init + firstPacket)" not in probe:
    raise SystemExit("MTProto health probe must send obfuscated2 init and req_pq before reading")
if probe.index("write(init + firstPacket)") > probe.index("readExact(connected"):
    raise SystemExit("MTProto health probe reads before sending its initial bytes")
if "MtProtoHandshakeInspector" in probe or "mtproto_probe_server_handshake_received" in probe:
    raise SystemExit("MTProto probe must not wait for a server handshake before client init")

mtproxy_crypto = (root / "core/src/main/kotlin/com/kotestrategyz/core/MtProxyCryptoSession.kt").read_text(encoding="utf-8")
mtproxy_endpoint = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProxyEndpoint.kt").read_text(encoding="utf-8")
mtproxy_store = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProxyEndpointStore.kt").read_text(encoding="utf-8")
last_good_store = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoLastGoodRouteStore.kt").read_text(encoding="utf-8")
for item in [
    "private fun openCandidateSession", "mtProxySession?.encryptToProxy(plain)",
    "mtProxySession?.decryptFromProxy(encrypted)", "connectMtProxy(endpoint, route)",
]:
    if item not in server:
        raise SystemExit(f"MTProto end-to-end transport selection is missing: {item}")
for item in [
    "MtProtoTransport.PREFERRED_PADDED_INTERMEDIATE", "SHA-256",
    "encryptedInit.copyOfRange(56, 64)", "fun encryptToProxy", "fun decryptFromProxy",
]:
    if item not in mtproxy_crypto:
        raise SystemExit(f"MTProxy obfuscation implementation is missing: {item}")
for item in [
    "IDN.toASCII", "secretHex.matches", "forcesPaddedIntermediate",
]:
    if item not in mtproxy_endpoint:
        raise SystemExit(f"MTProxy endpoint validation is missing: {item}")
for item in [
    "AES/GCM/NoPadding", "AndroidKeyStore", "PREF_KEY",
]:
    if item not in mtproxy_store:
        raise SystemExit(f"MTProxy credentials are not protected at rest: {item}")
if "MtProxyEndpointStore(prefs).load()" not in service:
    raise SystemExit("Relay service does not load the user-configured MTProxy endpoint")
if "private fun showMtProxyDialog()" not in activity or '.setTitle("Внешний Telegram MTProxy")' not in activity:
    raise SystemExit("External MTProxy configuration dialog implementation is missing")

event_log = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
for item in ["coroutineScope", "timeoutMillis: Int = 25_000", "perDcTimeout = timeoutMillis.coerceAtLeast(1_000)", "async(Dispatchers.IO)", ").awaitAll()", "physicalNetworkDetails", '"kind" to details.first', '"validated" to details.second.toString()']:
    if item not in service:
        raise SystemExit(f"MTProto concurrent probe / underlay diagnostics missing: {item}")
if not re.search(r"raceWebSocketCandidates\(\s*route,\s*targets,\s*bypassNegativeCache\s*=\s*admission\.halfOpen", server):
    raise SystemExit("MTProto candidate race must bypass stale negative cache only during half-open recovery")
for item in ["mtproto_transport_attempt_started", "mtproto_tcp_fallback_connected", '"stage" to "tcp_connect"', '"stage" to "first_byte"']:
    if item not in server:
        raise SystemExit(f"MTProto sequential fallback / TCP stage diagnostics missing: {item}")
for item in ['failureStage = "tcp_connect"', 'failureStage = "tls_handshake"', 'failureStage = "websocket_upgrade"', 'mtproto_ws_tls_ready', 'mtproto_ws_upgrade_succeeded']:
    if item not in connector:
        raise SystemExit(f"WebSocket stage diagnostics missing: {item}")
if "val deadline = started + timeoutMillis" not in probe or "remainingTimeout(deadline)" not in probe:
    raise SystemExit("MTProto local health probe does not enforce one total timeout deadline")

if "for (address in addresses.distinctBy" not in connector or "failureStage = \"tls_handshake\"" not in connector:
    raise SystemExit("WSS must retry the complete TCP/TLS/Upgrade chain for every permitted address family")
if "it is Inet4Address || (allowIpv6 && com.kotestrategyz.core.MtProtoIpv6AddressPolicy.isGlobalUnicast(it))" not in connector:
    raise SystemExit("WSS address filtering must keep IPv4 and admit only global-unicast IPv6 behind the route policy")
for item in [
    "mtproto_ws_tls_client_hello_started",
    "mtproto_ws_tls_handshake_failed",
    "mtproto_ws_upgrade_response_received",
    "mtproto_ws_upgrade_succeeded",
]:
    if item not in connector:
        raise SystemExit(f"WSS TLS/HTTP Upgrade diagnostics are missing: {item}")
if "runWebSocketUpgradeProbe" not in tls_matrix or "network.getAllByName(name)" not in tls_matrix:
    raise SystemExit("Telegram alternate endpoints must be tested through VPN-scoped WebSocket Upgrade")
if 'val sibling = "kws${data.websocketDc}-1.web.telegram.org"' not in route_catalog:
    raise SystemExit("DC-specific WSS sibling fallback is missing")
if 'append("GET ").append(path).append(" HTTP/1.1\\r\\n")' not in upgrade_builder:
    raise SystemExit("WebSocket Upgrade builder must emit real CRLF delimiters")
if "buildsHttpUpgradeWithRealCrLfTerminators" not in (root / "core/src/test/kotlin/com/kotestrategyz/core/WebSocketUpgradeRequestTest.kt").read_text(encoding="utf-8"):
    raise SystemExit("WebSocket Upgrade request must have a CRLF unit test")
if "candidate.close()" not in connector or "mtproto_ws_tls_ready" not in connector:
    raise SystemExit("WSS TLS retry must close failed sockets and log TLS completion")
if "mtproto_route_reselected_after_handover" not in service or "buildSelectedRouteBinding(prefs)" not in service:
    raise SystemExit("Route handover must reselect and bind DNS/sockets to the new route before probing")
if "for (attempt in 1..3)" not in service or "timeoutMillis = 8_000" not in service:
    raise SystemExit("AWG handover must retry short protocol probes on fresh sockets")

# Cancellation is a control-flow signal, not a Relay failure. Explicit reconfigure
# must not label a routine route reset as secret rotation.
if service.count("if (error is CancellationException) throw error") < 3:
    raise SystemExit("Relay coroutine cancellation must be rethrown at each failure boundary")
if 'relay?.resetUpstreamCircuitBreaker("secret_rotated")' in service:
    raise SystemExit("Ordinary MTProto reconfigure must not claim that the secret was rotated")
if "private const val MIN_ROUTE_SELECTION_WAIT_MS = 12_000L" not in server:
    raise SystemExit("DC waiter budget must exceed the 8-second upstream probe timeout")


# TLS diagnostics: four-cell matrix, control hostname and alternate Telegram frontends.
tls_matrix = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/TelegramTlsMatrixProbe.kt").read_text(encoding="utf-8")
for item in [
    "ProbeCase(bindToVpn = false, tls12Only = false)",
    "ProbeCase(bindToVpn = false, tls12Only = true)",
    "ProbeCase(bindToVpn = true, tls12Only = false)",
    "ProbeCase(bindToVpn = true, tls12Only = true)",
    "network.bindSocket(socket)", "SOURCE_NOT_AWG_VPN",
    "secureSocket.enabledProtocols = arrayOf(\"TLSv1.2\")",
    "mtproto_tls_matrix_result", "remainingTimeout(started)",
    "TLS_MATRIX_DEADLINE_EXCEEDED", '"yes" else "no"',
    'private const val CONTROL_HOST = "www.cloudflare.com"',
    '"kws1.web.telegram.org"', '"kws3.web.telegram.org"',
    '"kws4.web.telegram.org"', '"kws5.web.telegram.org"',
    '"kws2-1.web.telegram.org"', '"zws2.web.telegram.org"', '"venus.web.telegram.org"',
    '"kind" to kind', '"host" to host', '"address" to addressText',
    'runTarget(context, network, vpnIpv4, CONTROL_HOST, "control", matrixCases)',
]:
    if item not in tls_matrix:
        raise SystemExit(f"TLS diagnostics are missing: {item}")
event_log = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
if '"host"' not in event_log:
    raise SystemExit("TLS diagnostic event log must preserve the tested hostname")
# TLS diagnostics are intentionally not part of the compact AmneziaWG screen.
# Their UI and event output are verified by the Diagnostics screen contract.

print("AmneziaWG source verification, MTProto status, recovery and TLS matrix: OK")
