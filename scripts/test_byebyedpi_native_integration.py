#!/usr/bin/env python3
"""Static integration contract for the staged ByeByeDPI v1.8.3 JNI engine."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_byebyedpi_native_integration.py <generated-ByeDPIAndroid>")
root = Path(sys.argv[1])
cpp = root / "app/src/main/cpp"
native = cpp / "ksz-byedpi"
jni = (native / "ksz-byedpi-jni.c").read_text(encoding="utf-8")
cmake = (cpp / "CMakeLists.txt").read_text(encoding="utf-8")
kotlin = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZByeByeDpiNative.kt").read_text(encoding="utf-8")
adapter = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZByeDpiProxy.kt").read_text(encoding="utf-8")
prepare = Path("scripts/prepare-engine.sh").read_text(encoding="utf-8")
manager = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineManager.kt").read_text(encoding="utf-8")
host = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineHost.kt").read_text(encoding="utf-8")
strategy_test = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZStrategyTestService.kt").read_text(encoding="utf-8")
strategy_client = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZStrategyTestClient.kt").read_text(encoding="utf-8")
android_test = (root / "app/src/androidTest/java/com/kotestrategyz/android/KSZByeByeDpiNativeLifecycleTest.kt").read_text(encoding="utf-8")

if not (native / "main.h").is_file():
    raise SystemExit("Missing staged v1.8.3 JNI main.h header")
for filename in ("main.c", "proxy.c", "params.h", "error.h", "packets.c"):
    if not (native / "byedpi" / filename).is_file():
        raise SystemExit("Missing staged v1.8.3 native source: " + filename)
for token in ("add_library(kszbyedpi SHARED", "ksz-byedpi-jni.c", "target_link_libraries(kszbyedpi PRIVATE android log dl)", "-Wl,-z,max-page-size=16384"):
    if token not in cmake:
        raise SystemExit("Generated CMake does not compile the KSZ v1.8.3 JNI target: " + token)
for token in ("Java_com_kotestrategyz_android_KSZByeByeDpiNative_startProxy",
              "Java_com_kotestrategyz_android_KSZByeByeDpiNative_stopProxy",
              "ksz_stop_requested", "ksz_reset_native_state()", "pthread_mutex_lock"):
    if token not in jni:
        raise SystemExit("KSZ v1.8.3 JNI lifecycle contract missing: " + token)
for token in ("ksz_wake_event_loop(void)", "ksz_should_stop(void)",
              "ksz_proxy_running"):
    if token not in jni:
        raise SystemExit("KSZ v1.8.3 Android worker cancellation contract missing: " + token)
if "ksz_wake_event_loop()" not in jni or "eventfd(" not in (native / "byedpi" / "conev.c").read_text(encoding="utf-8"):
    raise SystemExit("Android cancellation must wake the native epoll loop through eventfd")
conev = (native / "byedpi" / "conev.c").read_text(encoding="utf-8")
if "while (!pool->brk && !ksz_should_stop())" not in conev or "ksz_publish_wake_fd" not in conev or "ksz_unpublish_wake_fd" not in conev:
    raise SystemExit("Upstream event loop does not observe the KSZ eventfd stop latch")
for token in ("System.loadLibrary(\"kszbyedpi\")", "external fun startProxy(args: Array<String>): Int",
              "external fun stopProxy(): Int"):
    if token not in kotlin:
        raise SystemExit("Kotlin v1.8.3 JNI bridge incomplete: " + token)
for token in ("ByeByeDpiV183Adapter", "KSZByeByeDpiNative.startProxy(args)",
              "KSZByeByeDpiNative.stopProxy()", "Dispatchers.IO"):
    if token not in adapter:
        raise SystemExit("Kotlin v1.8.3 worker lifecycle adapter incomplete: " + token)
if "fun create(): KSZByeDpiProxy = ByeByeDpiV183Adapter()" not in adapter:
    raise SystemExit("KSZ live and candidate workers have not switched to the v1.8.3 adapter")
if "profile.engineArgs.drop(1).toTypedArray()" not in manager:
    raise SystemExit("Service manager must omit the catalog program-name token before host argv assembly")
if "profile.engineArgs.drop(1).toTypedArray()" not in strategy_client:
    raise SystemExit("Candidate tester must omit the catalog program-name token before native argv assembly")
for source, label in ((host, "live worker"), (strategy_test, "candidate worker")):
    if 'listOf("ciadpi", "-i", "127.0.0.1", "-p"' not in source:
        raise SystemExit(label + " does not build the native argv program name/listener prefix")
if "integrate-byebyedpi-native.py" not in prepare:
    raise SystemExit("Generated Android preparation does not stage the v1.8.3 native library")
for token in ("KSZByeByeDpiNative.startProxy(args)", "KSZByeByeDpiNative.stopProxy()", "repeat(2)"):
    if token not in android_test:
        raise SystemExit("Android JNI lifecycle instrumentation is incomplete: " + token)
for token in ("ServerSocket(0)", "InetSocketAddress(\"127.0.0.1\", port)", "started.get(8, TimeUnit.SECONDS)"):
    if token not in android_test:
        raise SystemExit("Android instrumentation does not verify native listener and clean worker exit: " + token)
workflow = Path(".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")
for token in (
    ":app:assembleDebugAndroidTest",
    "adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk",
    "adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
    "shell am instrument -w -r",
    "com.kotestrategyz.mobile.test/androidx.test.runner.AndroidJUnitRunner",
):
    if token not in workflow:
        raise SystemExit("Android workflow does not execute the JNI lifecycle instrumentation through the explicit streaming adb install path: " + token)
if "install --no-streaming" in workflow:
    raise SystemExit("Android emulator installs must use streaming adb install to avoid Package Manager transport failures")
# Native process-global state is safe only while each engine component has its
# own Android process; verify that this architecture remains explicit.
if "android:process=\"{process_name}\"" not in prepare or "KSZYoutubeEngineService" not in prepare or "KSZDiscordEngineService" not in prepare or "KSZTelegramEngineService" not in prepare or "KSZStrategyTestService" not in prepare or ":ksz_strategy_test" not in prepare:
    raise SystemExit("Per-service Android process isolation contract missing")
if "ksz_proxy_running = 0;" not in jni or "ksz_set_server_fd(-1);" not in (native / "byedpi" / "proxy.c").read_text(encoding="utf-8"):
    raise SystemExit("Native worker does not reset listener/running state after exit")
print("ByeByeDPI v1.8.3 native JNI integration contract passed (active adapter and Android instrumentation staged).")
