
# Prizrak Android VPN service contract
from pathlib import Path

root = Path(__file__).resolve().parents[1]
service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/PrizrakVpnService.kt").read_text(encoding="utf-8")
binder = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszPhysicalNetworkSocketBinder.kt").read_text(encoding="utf-8")
facade = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/PrizrakCoreNative.kt").read_text(encoding="utf-8")
prepare = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")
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
print("Prizrak Android VPN service contract passed.")
