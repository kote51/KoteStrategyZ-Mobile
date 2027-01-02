# Prizrak Android VPN service and subscription contract
from pathlib import Path

root = Path(__file__).resolve().parents[1]
service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/PrizrakVpnService.kt").read_text(encoding="utf-8")
control = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/PrizrakControlService.kt").read_text(encoding="utf-8")
activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/PrizrakActivity.kt").read_text(encoding="utf-8")
binder = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszPhysicalNetworkSocketBinder.kt").read_text(encoding="utf-8")
event_log = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
facade = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/PrizrakCoreNative.kt").read_text(encoding="utf-8")
prepare = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")
abi_build = (root / "scripts/build-prizrak-android-abi.sh").read_text(encoding="utf-8")
fd_ownership_patch = (root / "patches/prizrak-core/0006-own-android-tun-fd-on-startup-errors.py").read_text(encoding="utf-8")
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
    'native.start(configText.toByteArray(Charsets.UTF_8), tunFd)',
    'Process.killProcess(Process.myPid())',
    '.putString("last_start_status", "failed")',
    '.putString("last_start_error", diagnosticCause(failure.message ?: failure.javaClass.simpleName))',
    '"cause" to diagnosticCause(startError)',
    '"cause" to diagnosticCause(failure.message)',
    'private fun diagnosticCause(message: String?): String',
    'private const val MAX_DIAGNOSTIC_CAUSE_CHARS = 512',
    'take(MAX_DIAGNOSTIC_CAUSE_CHARS)',

    'take(MAX_DIAGNOSTIC_CAUSE_CHARS)',
    'https?://\\\\S+',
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
if 'safeToken(value, if (key == "cause") 512 else 80)' not in event_log:
    raise SystemExit("Event journal must preserve bounded full Core causes instead of truncating them to 80 characters")
if 'android:process=":prizrak"' not in prepare or 'android.permission.BIND_VPN_SERVICE' not in prepare:
    raise SystemExit("Generated manifest must isolate and protect PrizrakVpnService")
if 'android.net.VpnService' not in prepare:
    raise SystemExit("Generated manifest must register the VpnService action")
if 'external fun start(config: ByteArray, tunFd: Int): String?' not in facade:
    raise SystemExit("JNI facade must pass the profile bytes and detached TUN FD separately")
if 'Java_com_kotestrategyz_android_PrizrakCoreNative_start' not in jni or 'KSZPrizrakCoreStart(bytes, (int) length, (int) tun_fd)' not in jni:
    raise SystemExit("JNI start must forward both config bytes and the Android TUN descriptor to Go")
if 'Java_com_kotestrategyz_android_PrizrakCoreNative_stop' not in jni:
    raise SystemExit("JNI stop must invoke the Go Core shutdown ABI")
if 'if err := executor.Shutdown(); err != nil {' not in runtime:
    raise SystemExit("Core shutdown must propagate TUN close errors")
if 'cfg, err := config.Parse(data)' not in runtime or 'if err := executor.ApplyConfig(cfg, true); err != nil {' not in runtime:
    raise SystemExit("Runtime must propagate Core config/TUN startup errors instead of ignoring ApplyConfig")
if 'if tunFD < 0 {' not in runtime or 'if tunFD <= 0 {' in runtime:
    raise SystemExit("Runtime must accept every non-negative TUN descriptor, including descriptor zero")
if 'shutdownErr := executor.Shutdown()' not in runtime:
    raise SystemExit("Runtime must roll back partially applied Core state when startup fails")
if 'cfg.DNS == nil || !cfg.DNS.Enable' not in runtime:
    raise SystemExit("Android Prizrak must reject profiles without an enabled Core DNS resolver")
if 'if len(tun.DNSHijack) == 0' not in runtime or '[]string{"0.0.0.0:53"}' not in runtime:
    raise SystemExit("Android TUN must retain a DNS hijack fallback when the profile omits dns-hijack")
if '!listener.GetTunConf().Enable' not in runtime:
    raise SystemExit("Prizrak must confirm that Mihomo actually created the TUN before reporting startup success")
for token in ('tun.FileDescriptor = int(tunFD)', 'tun.Stack = constant.TunSystem', 'tun.AutoRoute = false'):
    if token not in runtime:
        raise SystemExit(f"Runtime must override provider TUN settings safely: {token}")
if '(network.hashCode() and Int.MAX_VALUE) != expectedNetworkId' not in binder:
    raise SystemExit("Binder must compare normalized Android Network IDs")
if 'selectedNetwork != network' not in binder:
    raise SystemExit("Binder must compare Network values, not object identity")
if "tun_linux.go" not in abi_build or "TUN_GO_FILES" not in abi_build:
    raise SystemExit("Android ABI gate must prove the FD-owning sing-tun implementation is selected")
if "0006-own-android-tun-fd-on-startup-errors.py" not in abi_build:
    raise SystemExit("Android ABI build must apply the detached TUN FD ownership guard")
for token in ("tunFDTransferred := options.FileDescriptor <= 0", "unix.Close(options.FileDescriptor)", "tunFDTransferred = true"):
    if token not in fd_ownership_patch:
        raise SystemExit(f"Android TUN FD startup ownership contract missing: {token}")
if "Build and package Prizrak Core Android arm64 library" not in android_workflow or "prizrakJniLibs/arm64-v8a/libksz_prizrak.so" not in android_workflow:
    raise SystemExit("Android engine workflow must package the Prizrak JNI library")

for token in (
    'private fun downloadSubscription()',
    'HttpURLConnection',
    'current.protocol.equals("https"',
    'instanceFollowRedirects = false',
    'setRequestProperty("User-Agent", "prizrak-box/1.0")',
    'MAX_REDIRECTS = 3',
    'MAX_CONFIG_BYTES = 2 shl 20',
    'responseCode',
    'getHeaderField("Prizrak-Routing")',
    'Получена подписка из отдельных ключей',
    'сборка routing/template ещё не поддерживается',
    'connection.disconnect()',
    'validateConfig(bytes)',
    'subscription_url',
    'getSharedPreferences(PREFERENCES, MODE_PRIVATE)',
    'Intent.ACTION_OPEN_DOCUMENT',
    'type = "*/*"',
    'PrizrakVpnService.ACTION_START',
    'PrizrakVpnService.ACTION_STOP',
):
    if token not in activity:
        raise SystemExit(f"Prizrak subscription/profile UI contract missing: {token}")
if 'type = "application/json"' in activity or 'JSONObject(bytes)' in activity or any(token in activity for token in ('Log.d(', 'Log.i(', 'Log.w(', 'Log.e(')):
    raise SystemExit("Profile import must accept text YAML/JSON and must not log subscription data")
if 'substringAfter(" cause=", "")' not in activity or "eventCause ?: preferences.getString" not in activity:
    raise SystemExit("Prizrak status UI must display the sanitized Core rejection cause from the shared event journal")
if 'scripts/integrate-prizrak-ui.py "$ENGINE_DIR"' not in prepare:
    raise SystemExit("Generated Android preparation must apply the Prizrak UI integration")
if 'external fun proxyGroups(): String?' not in facade or 'external fun selectProxy(group: String, node: String): String?' not in facade:
    raise SystemExit("Prizrak JNI facade must expose live proxy groups and node selection")
for token in ("KSZPrizrakCoreProxyGroups", "KSZPrizrakCoreSelectProxy", "outboundgroup.SelectAble", "selector.Set(node)", "tunnel.Proxies()"):
    if token not in runtime:
        raise SystemExit(f"Prizrak Core live proxy selection contract missing: {token}")
for token in ("Java_com_kotestrategyz_android_PrizrakCoreNative_proxyGroups", "Java_com_kotestrategyz_android_PrizrakCoreNative_selectProxy"):
    if token not in jni:
        raise SystemExit(f"Prizrak JNI proxy control bridge missing: {token}")
for token in ("ACTION_BIND_CONTROL", "MSG_GET_PROXY_GROUPS", "MSG_SELECT_PROXY", "controlMessenger"):
    if token not in control:
        raise SystemExit(f"Prizrak cross-process proxy control IPC missing: {token}")
for token in ("Серверы подписки · выбрать узел", "showProxyGroups()", "requestProxyControl", "Группы серверов"):
    if token not in activity:
        raise SystemExit(f"Prizrak first-party server picker UI missing: {token}")
print("Prizrak Android lifecycle, HTTPS subscription, and Mihomo config contracts passed.")
