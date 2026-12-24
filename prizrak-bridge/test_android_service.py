
# Prizrak Android VPN service contract
from pathlib import Path

root = Path(__file__).resolve().parents[1]
service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/PrizrakVpnService.kt").read_text(encoding="utf-8")
binder = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszPhysicalNetworkSocketBinder.kt").read_text(encoding="utf-8")
facade = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/PrizrakCoreNative.kt").read_text(encoding="utf-8")
prepare = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")
abi_build = (root / "scripts/build-prizrak-android-abi.sh").read_text(encoding="utf-8")
android_workflow = (root / ".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")
jni = (root / "prizrak-bridge/android/jni_bridge.c").read_text(encoding="utf-8")
runtime = (root / "prizrak-bridge/android/runtime.go").read_text(encoding="utf-8")

for token in (
    'class PrizrakVpnService : VpnService()',
    'ACTION_START',
    'EXTRA_CONFIG_JSON',
    'VpnService.prepare(this)',
    'assertNoExistingVpnOwner()',
    'connectivity.allNetworks.any',
    'NetworkCapabilities.TRANSPORT_VPN',
    '.establish()',
    'tun.detachFd()',
    'native.start(config)',
    'Process.killProcess(Process.myPid())',
    'native.clearUnderlay(nextGeneration)',
    'native.registerUnderlay(this, networkId, nextGeneration)',
    'private val underlayLock = Any()',
    'synchronized(underlayLock)',
    'private fun hasUsableLinks(network: Network): Boolean',
    'updateCandidate(network)',
    'native.stop()',
    'addRoute(java.net.InetAddress.getByName("0.0.0.0"), 0)',
    'addRoute(java.net.InetAddress.getByName("::"), 0)',
    'check(!vpnPresent)',
):
    if token not in service:
        raise SystemExit(f"Prizrak service lifecycle contract missing: {token}")
if 'android:process=":prizrak"' not in prepare or 'android.permission.BIND_VPN_SERVICE' not in prepare:
    raise SystemExit("Generated manifest must isolate and protect PrizrakVpnService")
if 'android.net.VpnService' not in prepare:
    raise SystemExit("Generated manifest must register the VpnService action")
if 'external fun registerUnderlay(vpnService: VpnService, networkId: Int, generation: Long): Int' not in facade:
    raise SystemExit("Kotlin JNI facade must expose underlay registration result")
if 'JNIEXPORT jint JNICALL\nJava_com_kotestrategyz_android_PrizrakCoreNative_registerUnderlay' not in jni:
    raise SystemExit("JNI underlay registration must return an explicit status")
if 'if err := executor.Shutdown(); err != nil {' not in runtime:
    raise SystemExit("Core shutdown must propagate TUN close errors")
if '(network.hashCode() and Int.MAX_VALUE) != expectedNetworkId' not in binder:
    raise SystemExit("Binder must compare normalized Android Network IDs")
if 'selectedNetwork != network' not in binder:
    raise SystemExit("Binder must compare Network values, not object identity")
if "tun_linux.go" not in abi_build or "TUN_GO_FILES" not in abi_build:
    raise SystemExit("Android ABI gate must prove the FD-owning sing-tun implementation is selected")
if "Build and package Prizrak Core Android arm64 library" not in android_workflow or "jniLibs/arm64-v8a/libksz_prizrak.so" not in android_workflow:
    raise SystemExit("Android engine workflow must package the Prizrak JNI library")
print("Prizrak Android VPN service contract passed.")


# User-facing profile import and lifecycle entry point.
activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/PrizrakActivity.kt").read_text(encoding="utf-8")
ui_patch = (root / "scripts/integrate-prizrak-ui.py").read_text(encoding="utf-8")
for token in (
    'class PrizrakActivity : Activity()',
    'Intent.ACTION_OPEN_DOCUMENT',
    'type = "application/json"',
    'MAX_CONFIG_BYTES = 1 shl 20',
    'JSONObject(json)',
    'getSharedPreferences(PREFERENCES, MODE_PRIVATE)',
    'VpnService.prepare(this)',
    'PrizrakVpnService.ACTION_START',
    'PrizrakVpnService.ACTION_STOP',
    'startForegroundService(intent)',
):
    if token not in activity:
        raise SystemExit(f"Prizrak profile UI contract missing: {token}")
if 'config_json' not in activity or 'Log.' in activity:
    raise SystemExit("Prizrak profile must be persisted privately and never written to logs")
if 'scripts/integrate-prizrak-ui.py "$ENGINE_DIR"' not in prepare:
    raise SystemExit("Generated Android preparation must apply the Prizrak UI integration")
if 'binding.prizrakButton.setOnClickListener' not in ui_patch:
    raise SystemExit("Generated main screen must expose the Prizrak entry point")
print("Prizrak profile import and main-screen integration contract passed.")
