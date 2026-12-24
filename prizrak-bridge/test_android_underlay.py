#!/usr/bin/env python3
"""Static contract for the Prizrak Go -> JNI -> Android physical underlay bridge."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
go = (root / "prizrak-bridge/android/runtime.go").read_text(encoding="utf-8")
jni = (root / "prizrak-bridge/android/jni_bridge.c").read_text(encoding="utf-8")
facade = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/PrizrakCoreNative.kt").read_text(encoding="utf-8")
binder = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszPhysicalNetworkSocketBinder.kt").read_text(encoding="utf-8")

for token in (
    "func androidSocketHook(",
    "raw.Control(func(fd uintptr)",
    "C.KSZAndroidProtectBindSocket(C.int(fd))",
    "func androidSocketVerifier(raw syscall.RawConn) error",
    "C.KSZAndroidVerifySocketSource(C.int(fd))",
    "dialer.DefaultSocketHook = androidSocketHook",
    "callbackErr = fmt.Errorf(",
):
    if token not in go:
        raise SystemExit(f"Go socket hook contract missing: {token}")
if "dialer.DefaultSocketHook = nil" not in go:
    raise SystemExit("Core shutdown/startup failure must clear the global socket hook")

for token in (
    "JNI_OnLoad",
    "Java_com_kotestrategyz_android_PrizrakCoreNative_registerUnderlay",
    "Java_com_kotestrategyz_android_PrizrakCoreNative_clearUnderlay",
    '"protectAndBindSocketFd", "(Landroid/net/VpnService;IIJ)I"',
    "int KSZAndroidProtectBindSocket(int fd)",
    "int KSZAndroidVerifySocketSource(int fd)",
    '"verifySocketSourceFd", "(IIJ)I"',
    "CallStaticIntMethod",
    "AttachCurrentThread",
    "g_generation",
    "generation > g_generation",
):
    if token not in jni:
        raise SystemExit(f"JNI bridge contract missing: {token}")
patch = (root / "patches/prizrak-core/0004-verify-connected-socket-source.py").read_text(encoding="utf-8")
build = (root / "scripts/build-prizrak-android-abi.sh").read_text(encoding="utf-8")
for token in ("DefaultSocketVerifier", "syscall.Conn", "rawConn.SyscallConn()", "custom net dialer is not permitted", "DefaultSocketVerifier(raw)"):
    if token not in patch:
        raise SystemExit(f"Post-connect source-verification patch missing: {token}")
if "0004-verify-connected-socket-source.py" not in build:
    raise SystemExit("Android ABI build must apply the post-connect source-verification patch")
packet_patch = (root / "patches/prizrak-core/0005-connected-listenpacket.py").read_text(encoding="utf-8")
for token in (
    "listenConnectedPacket",
    "DefaultSocketVerifier(raw)",
    "connectedPacketConn",
    "WriteTo(p []byte, addr net.Addr)",
    "addr.String() != c.RemoteAddr().String()",
    "TestListenConnectedPacketHooksAndVerifiesBeforePayload",
    "first-packet",
):
    if token not in packet_patch:
        raise SystemExit(f"Connected ListenPacket verification patch missing: {token}")
if "0005-connected-listenpacket.py" not in build or "go test ./component/dialer" not in build:
    raise SystemExit("Android ABI build must apply and test connected ListenPacket verification")
if "bindProcessToNetwork" in jni:
    raise SystemExit("Prizrak must not alter Android process-wide routing")

for token in (
    "external fun registerUnderlay(vpnService: VpnService, networkId: Int, generation: Long)",
    "external fun clearUnderlay(generation: Long)",
    "System.loadLibrary(\"ksz_prizrak\")",
):
    if token not in facade:
        raise SystemExit(f"Kotlin JNI facade contract missing: {token}")

protect = binder.split("fun protectAndBindSocketFd(", 1)[1].split("/**", 1)[0]
if "vpnService.protect(pfd.fd)" not in protect:
    raise SystemExit("Android callback must protect the socket before binding")
if protect.index("vpnService.protect(pfd.fd)") > protect.index("bindSocket("):
    raise SystemExit("Android callback order must be protect() then Network.bindSocket()")
if "ParcelFileDescriptor.fromFd(fd)" not in protect or "duplicate.use" not in protect:
    raise SystemExit("Android callback must duplicate and close only the duplicate FD")
if "Os.getsockname(" in protect or "verifySourceAddress(" in protect:
    raise SystemExit("Source verification must not run in the pre-connect hook")
if "selectedNetwork ?: return@synchronized NETWORK_UNAVAILABLE" not in binder:
    raise SystemExit("Missing selected Network must fail closed")
print("Prizrak Go/JNI/Android underlay bridge contract passed.")
