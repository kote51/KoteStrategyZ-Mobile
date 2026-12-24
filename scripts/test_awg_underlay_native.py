# ADR: ADR-0004 — verify physical socket binding lifecycle and pre-connect enforcement.
#!/usr/bin/env python3
"""Static contract for Android-to-Go AWG underlay invalidation."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_awg_underlay_native.py <awg tunnel root>")

root = Path(sys.argv[1])
backend = (root / "src/main/java/org/amnezia/awg/backend/GoBackend.java").read_text(encoding="utf-8")
api = (root / "tools/libwg-go/api-android.go").read_text(encoding="utf-8")
jni = (root / "tools/libwg-go/jni.c").read_text(encoding="utf-8")
facade = (root / "src/main/java/org/amnezia/awg/GoBackend.java").read_text(encoding="utf-8")
backend_java = (root / "src/main/java/org/amnezia/awg/backend/GoBackend.java").read_text(encoding="utf-8")
device = (root / "tools/libwg-go/amneziawg-go/device/device.go").read_text(encoding="utf-8")
physical_bridge = (root / "tools/libwg-go/amneziawg-go/device/ksz_physical_socket_bridge.go").read_text(encoding="utf-8")
physical_bridge_test = (root / "tools/libwg-go/amneziawg-go/device/ksz_physical_socket_bridge_test.go").read_text(encoding="utf-8")
proxy = (root / "tools/libwg-go/amneziawg-go/device/ksz_doh_proxy.go").read_text(encoding="utf-8")
physical_tcp_dial = (root / "tools/libwg-go/amneziawg-go/device/ksz_physical_tcp_dial.go").read_text(encoding="utf-8")
physical_tcp_dial_test = (root / "tools/libwg-go/amneziawg-go/device/ksz_physical_tcp_dial_test.go").read_text(encoding="utf-8")
controller = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")
relay_service = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
prepare_engine = Path("scripts/prepare-engine.sh").read_text(encoding="utf-8")
# The generated module uses explicit plugin IDs; it does not depend on a version catalog.
binder = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszPhysicalNetworkSocketBinder.kt").read_text(encoding="utf-8")

for token in (
    "private volatile int currentTunnelHandle = -1",
    "awgNotifyUnderlayChanged(backend.currentTunnelHandle)",
    "if (validated == 0)",
    "!event.equals(\"TUN_UP\")",
    "AWG_BIND_REFRESH_DEFERRED",
    "AWG_BIND_REFRESH_FAILED",
    "AWG_BIND_REFRESHED",
    "networkIds.add(network.hashCode() + \":\" + caps.hashCode() + \":\" + (links == null ? 0 : links.hashCode()))",
    "final Network defaultNetwork = defaultUnderlayNetwork",
    "defaultNetwork.hashCode()",
    "defaultCapabilities.hashCode()",
    "activeInfo.getType()",
    "snapshot.equals(lastUnderlaySnapshot)",
):
    if token not in backend:
        raise SystemExit(f"Android AWG backend does not publish stable underlay transitions: {token}")
if "public static native int awgNotifyUnderlayChanged(int handle)" not in facade:
    raise SystemExit("Java native facade is missing awgNotifyUnderlayChanged")
for token in (
    "var tunnelHandlesMu sync.RWMutex",
    "func awgNotifyUnderlayChanged(tunnelHandle int32) int32",
    "if err := handle.device.NotifyUnderlayChanged(); err != nil { return -1 }",
):
    if token not in api:
        raise SystemExit(f"Go Android API is missing synchronized underlay callback: {token}")
if "Java_org_amnezia_awg_GoBackend_awgNotifyUnderlayChanged" not in jni or "extern int awgNotifyUnderlayChanged(int handle);" not in jni or "return awgNotifyUnderlayChanged(handle);" not in jni:
    raise SystemExit("JNI bridge is missing the AWG underlay callback result")
for token in (
    "kszUnderlayCtx context.Context",
    "kszUnderlayCancel context.CancelFunc",
    "kszUnderlayBindMu sync.Mutex",
    "kszDoHUnderlayGeneration atomic.Uint64",
    "device.kszDoHStopUnderlay()",
):
    if token not in device:
        raise SystemExit(f"AWG Device is missing underlay lifecycle state: {token}")
for token in (
    "func (device *Device) NotifyUnderlayChanged() error",
    "err := device.BindUpdate()",
    "go device.kszRetryUnderlayBind(underlayCtx, generation)",
    "func (device *Device) kszRetryUnderlayBind(ctx context.Context, generation uint64)",
    "delays := [...]time.Duration{time.Second, 2 * time.Second, 4 * time.Second}",
    "generation != device.kszDoHUnderlayGeneration.Load()",
    "KSZ underlay UDP bind retry %d/3 failed",
    "KSZ underlay UDP bind refresh retries exhausted",
    "device.log.Verbosef(\"KSZ underlay changed; UDP bind refreshed without cycling TUN\")",
    "device.kszTunWriteMu.Lock()",
    "device.kszDoHRouteProof.reset()",
    "context.AfterFunc(underlayCtx, cancel)",
    "generation != device.kszDoHUnderlayGeneration.Load()",
    "func (device *Device) kszDoHStopUnderlay()",
):
    if token not in proxy:
        raise SystemExit(f"Native DoH handover invalidation is incomplete: {token}")
for token in (
    'event == "LOST" || event.endsWith("_LOST")',
    '"AWG_BIND_REFRESHED"',
    '"AWG_BIND_REFRESH_FAILED"',
    '"AWG_BIND_REFRESH_DEFERRED"',
    "UDP-сокеты AWG перепривязаны",
    "scheduleUnderlayPeerHandshakeCheck(context.applicationContext)",
    "fun scheduleUnderlayPeerHandshakeCheck(context: Context)",
    "val baseline = lastHandshakeEpochSeconds()",
    "val current = lastHandshakeEpochSeconds()",
    "current > baseline",
    "awg_peer_handshake_confirmed_after_underlay",
    "awg_peer_handshake_not_confirmed_after_underlay",
    "peerCheckGeneration.incrementAndGet()",
    "peerCheckTask?.cancel(false)",
):
    if token not in controller:
        raise SystemExit(f"AWG recovery outcome is not connected to diagnostics: {token}")


patcher = Path("scripts/patch-awg-underlay-native.py").read_text(encoding="utf-8")
for token in (
    'extern int kszBindPhysicalSocket(int fd, int network_id, unsigned long long generation);',
    'extern int kszVerifyPhysicalSocketSource(int fd, int network_id, unsigned long long generation);',
    'cgo physical socket JNI declarations',
):
    if token not in patcher:
        raise SystemExit(f"Go cgo preamble is missing physical socket declarations: {token}")
writes = [i for i in range(len(patcher)) if patcher.startswith('facade_path.write_text(facade, encoding="utf-8")', i)]
backend_write = patcher.rfind('backend_path.write_text(backend, encoding="utf-8")')
if len(writes) != 1 or writes[0] < patcher.rfind("backend = once(backend,") or writes[0] < backend_write:
    raise SystemExit("AWG JNI patcher must persist the final Java facade after adding all declarations and writing the backend")

for token in (
    "awgRegisterPhysicalBinder(Class<?> binderClass)",
    "awgPublishPhysicalNetwork(int handle, int networkId, long generation)",
):
    if token not in facade:
        raise SystemExit(f"Java JNI facade is missing physical binder registration/publication: {token}")
for token in (
    "KszPhysicalNetworkSocketBinder.class",
    "awgRegisterPhysicalBinder(KszPhysicalNetworkSocketBinder.class)",
    "publishPhysicalNetworkSelection(final int networkId, final long generation)",
    "awgPublishPhysicalNetwork(handle, networkId, generation)",
):
    if token not in backend_java:
        raise SystemExit(f"Android GoBackend does not register/publish the physical binder: {token}")
for token in (
    'GetStaticMethodID(env, binder_class, "bindSocketFd", "(IIJ)I")',
    'GetStaticMethodID(env, binder_class, "verifySocketSourceFd", "(IIJ)I")',
    "kszVerifyPhysicalSocketSource",

    "NewGlobalRef(env, binder_class)",
    "AttachCurrentThread(vm, &env, NULL)",
    "CallStaticIntMethod(env, binder_class, method",
    "ExceptionCheck(env)",
    "ExceptionClear(env)",
    "DetachCurrentThread(vm)",
    "int kszBindPhysicalSocket(int fd, int network_id, unsigned long long generation)",
    "Java_org_amnezia_awg_GoBackend_awgRegisterPhysicalBinder",
    "Java_org_amnezia_awg_GoBackend_awgPublishPhysicalNetwork",
):
    if token not in jni:
        raise SystemExit(f"JNI Go-to-Kotlin physical binder callback is incomplete: {token}")
for token in (
    "func awgPublishPhysicalNetwork(tunnelHandle int32, networkID int32, generation int64) int32",
    "device.SetPhysicalSocketBinder(func(fd int, networkID int32, generation uint64) int32",
    "device.SetPhysicalSocketVerifier(func(fd int, networkID int32, generation uint64) int32",

    "func awgBindPhysicalSocket(tunnelHandle int32, fd int32) int32",
    "handle.device.BindPhysicalNetworkSocket(int(fd))",
    "device.SetPhysicalSocketBinder(func(fd int, networkID int32, generation uint64) int32",
    "C.kszBindPhysicalSocket(C.int(fd), C.int(networkID), C.ulonglong(generation))",

):
    if token not in api:
        raise SystemExit(f"Go physical socket bridge is missing selection/FD contract: {token}")
publish_start = api.index("func awgPublishPhysicalNetwork(")
publish_end = api.index("// Go data-plane entry point", publish_start)
publish_api = api[publish_start:publish_end]
for token in ("device.SetPhysicalSocketBinder(func(fd int, networkID int32, generation uint64) int32", "device.SetPhysicalSocketVerifier(func(fd int, networkID int32, generation uint64) int32"):
    if token not in publish_api:
        raise SystemExit(f"Physical socket callbacks must be initialized during underlay publication: {token}")
if "AWG_BINDER_DST=\"$ENGINE_DIR/awg-tunnel/src/main/java/com/kotestrategyz/android/KszPhysicalNetworkSocketBinder.kt\"" not in prepare_engine or "rm -f \"$ANDROID_ADAPTER_DST/KszPhysicalNetworkSocketBinder.kt\"" not in prepare_engine or 'id("org.jetbrains.kotlin.android")' not in prepare_engine or 'kotlinOptions { jvmTarget = "17" }' not in prepare_engine:
    raise SystemExit("Kotlin JNI binder must be compiled in :awg-tunnel to avoid an app/library dependency cycle")
if "object KszPhysicalNetworkSocketBinder {" not in binder:
    raise SystemExit("Kotlin binder must be public across the app and AWG library module boundary")

for token in (
    "kszPhysicalNetwork struct",
):
    if token not in device:
        raise SystemExit(f"AWG Device does not own its physical Network selection: {token}")
for token in (
    "func SetPhysicalSocketBinder(",
    "func (device *Device) SetPhysicalNetworkSelection(",
    "func (device *Device) BindPhysicalNetworkSocket(fd int) error",
    "func (device *Device) VerifyPhysicalNetworkSocket(conn net.Conn) error",
    "func (device *Device) VerifyPhysicalNetworkSocketForSelection(conn net.Conn, networkID int32, generation uint64) error",
    "func (device *Device) BindPhysicalNetworkSocketForSelection(fd int, networkID int32, generation uint64) error",
    "func (device *Device) physicalNetworkSelection() (int32, uint64, error)",
    "verifyPhysicalSocketSource(int(fd), networkID, generation)",
    "func SetPhysicalSocketVerifier(verifier func(fd int, networkID int32, generation uint64) int32)",

    "binder(fd, networkID, generation)",
    "if !device.selectionIsCurrent(networkID, generation) { return errKSZPhysicalNetworkStale }",
    "the original exactly once",
):
    if token not in physical_bridge:
        raise SystemExit(f"Per-Device physical socket bridge is incomplete: {token}")
for token in (
    "TestKSZPhysicalSocketBindRequiresSelection",
    "TestKSZPhysicalSocketBindUsesPublishedIdentityAndRetainsFD",
    "TestKSZPhysicalSocketBindRejectsStaleGeneration",
    "TestKSZPhysicalSocketBindRejectsHandoverDuringCallback",
):
    if token not in physical_bridge_test:
        raise SystemExit(f"Missing Go physical socket bridge regression test: {token}")

if "backend?.publishPhysicalNetworkSelection(" not in controller:
    raise SystemExit("Android lifecycle does not publish selected network identity/generation to Go")

for token in (
    "private fun physicalNetworkSelectionReason(result: Int)",
    '"reason" to physicalNetworkSelectionReason(result)',
    '"result_code" to result.toString()',
    'NETWORK_UNAVAILABLE -> "network_unavailable"',
    'STALE_GENERATION -> "stale_generation"',
    'NETWORK_NOT_VALIDATED -> "network_not_validated"',
):
    if token not in controller:
        raise SystemExit(f"Physical underlay diagnostics need stable reason enums: {token}")
bind_entry = api.split("func awgBindPhysicalSocket(", 1)[1].split("//export awgGetSocketV4", 1)[0]
if "unix.Close(" in bind_entry:
    raise SystemExit("Go bridge helper must not close the caller-owned FD; the flow owner closes it exactly once")
if "ParcelFileDescriptor.fromFd(fd)" not in binder or "duplicate.use" not in binder:
    raise SystemExit("Kotlin binder must duplicate and close only its copy of the caller FD")

for token in (
    'func (device *Device) DialPhysicalNetworkContext(ctx context.Context, network, address string) (net.Conn, error)',
    "device.VerifyPhysicalNetworkSocketForSelection(conn, networkID, generation)",

    'Control: func(_, _ string, raw syscall.RawConn) error',
    'raw.Control(func(fd uintptr)',
    'device.BindPhysicalNetworkSocketForSelection(int(fd), networkID, generation)',
    'networkID, generation, err := device.physicalNetworkSelection()',
    'device.BindPhysicalNetworkSocketForSelection(int(fd), networkID, generation)',
    'conn, err := dialer.DialContext(ctx, network, address)',
    'if err != nil {\n\t\treturn nil, err\n\t}',
    'if err := device.VerifyPhysicalNetworkSocketForSelection(conn, networkID, generation); err != nil {',
    'return conn, nil',
):
    if token not in physical_tcp_dial:
        raise SystemExit(f"Physical TCP dial helper is missing pre-connect binding: {token}")
for token in (
    "TestKSZPhysicalTCPDialBindsBeforeConnect",
    "TestKSZPhysicalTCPDialRejectsUnsupportedNetwork",
    "TestKSZPhysicalTCPDialRejectsUnverifiedSourceAddress",
    "TestKSZPhysicalTCPDialUsesCapturedGenerationForPostConnectVerification",

):
    if token not in physical_tcp_dial_test:
        raise SystemExit(f"Missing physical TCP dial regression test: {token}")

for token in (
    "private const val PRE_BIND_RETRY_ATTEMPTS = 3",
    "private const val PRE_BIND_RETRY_DELAY_MS = 500L",
    "private const val PRE_BIND_READINESS_WINDOW_MS = 500L",
    "awaitAwgReadyForCandidateProbe(PRE_BIND_READINESS_WINDOW_MS)",
    '"mtproto_awg_pre_bind_retry_scheduled"',
    '"delay_ms" to PRE_BIND_RETRY_DELAY_MS.toString()',
    '"retry_attempts" to PRE_BIND_RETRY_ATTEMPTS.toString()',
):
    if token not in relay_service:
        raise SystemExit(f"Transient AWG pre-bind retry contract is incomplete: {token}")


# The JNI underlay refresh runs inside publishUnderlaySnapshot(), which is
# invoked only through the guarded entry point from Android system callbacks.
for token in (
    "private void safePublishUnderlaySnapshot(final String event)",
    "catch (final VirtualMachineError | ThreadDeath fatal)",
    "catch (final Throwable failure)",
    'safePublishUnderlaySnapshot("AVAILABLE")',
    'safePublishUnderlaySnapshot("PHYSICAL_AVAILABLE")',
):
    if token not in backend:
        raise SystemExit(f"Generated AWG callback guard is missing: {token}")
snapshot_start = backend.index("private synchronized void publishUnderlaySnapshot(final String event)")
snapshot_end = backend.index("public void notifyTunnelStateChanged", snapshot_start)
if "awgNotifyUnderlayChanged(backend.currentTunnelHandle)" not in backend[snapshot_start:snapshot_end]:
    raise SystemExit("JNI underlay refresh is no longer inside the guarded AWG snapshot path")

print("Android-to-Go AWG underlay invalidation and physical TCP pre-connect bind contract passed.")
