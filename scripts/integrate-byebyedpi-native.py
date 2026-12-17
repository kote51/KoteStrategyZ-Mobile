#!/usr/bin/env python3
"""Stage pinned ByeByeDPI v1.8.3 native sources as a separate KSZ JNI library."""
from pathlib import Path
import shutil
import sys

if len(sys.argv) != 3:
    raise SystemExit("usage: integrate-byebyedpi-native.py <ByeByeDPI-checkout> <ByeDPIAndroid-checkout>")
upstream = Path(sys.argv[1]).resolve()
generated = Path(sys.argv[2]).resolve()
source = upstream / "app/src/main/cpp"
native = source / "byedpi"
main_header = source / "main.h"
jni_target = generated / "app/src/main/cpp/ksz-byedpi"
cmake = generated / "app/src/main/cpp/CMakeLists.txt"
if not native.is_dir() or not main_header.is_file() or not cmake.is_file():
    raise SystemExit("Pinned v1.8.3 native source or generated CMake project is missing")

jni_target.mkdir(parents=True, exist_ok=True)
target_core = jni_target / "byedpi"
target_core.mkdir(parents=True, exist_ok=True)
for old in target_core.glob("*"):
    if old.is_file():
        old.unlink()
for item in native.iterdir():
    if item.is_file() and item.suffix in {".c", ".h"} and item.name != "win_service.c":
        shutil.copy2(item, target_core / item.name)
shutil.copy2(main_header, jni_target / "main.h")

# The shared native preparation step owns the eventfd patch so both the
# host lifecycle harness and generated Android JNI target compile identical code.
conev = target_core / "conev.c"
conev_text = conev.read_text(encoding="utf-8")
conev_h_text = (target_core / "conev.h").read_text(encoding="utf-8")
for token in ("eventfd(", "ksz_publish_wake_fd", "ksz_unpublish_wake_fd",
              "ksz_wake_event_loop", "while (!pool->brk && !ksz_should_stop())"):
    if token not in conev_text:
        raise SystemExit("Pinned native source is missing the shared eventfd lifecycle patch: " + token)
if "int wake_fd;" not in conev_h_text:
    raise SystemExit("Pinned native event pool is missing its eventfd descriptor field")

jni = r'''#include <errno.h>
#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>

#include "byedpi/error.h"
#include "main.h"

extern int server_fd;
extern void ksz_wake_event_loop(void);
static pthread_mutex_t ksz_proxy_mutex = PTHREAD_MUTEX_INITIALIZER;
static int ksz_proxy_running;
static int ksz_stop_requested;

int ksz_should_stop(void)
{
    pthread_mutex_lock(&ksz_proxy_mutex);
    int stopping = ksz_stop_requested;
    pthread_mutex_unlock(&ksz_proxy_mutex);
    return stopping;
}

void ksz_set_server_fd(int fd)
{
    pthread_mutex_lock(&ksz_proxy_mutex);
    server_fd = fd;
    pthread_mutex_unlock(&ksz_proxy_mutex);
}

int __wrap_daemon(__attribute__((unused)) int nochdir,
                  __attribute__((unused)) int noclose)
{
    LOG(LOG_S, "daemon mode is not supported in the KSZ native worker");
    errno = EPERM;
    return -1;
}

JNIEXPORT jint JNICALL
Java_com_kotestrategyz_android_KSZByeByeDpiNative_startProxy(
        JNIEnv *env, __attribute__((unused)) jobject thiz, jobjectArray args)
{
    pthread_mutex_lock(&ksz_proxy_mutex);
    if (ksz_proxy_running) {
        pthread_mutex_unlock(&ksz_proxy_mutex);
        LOG(LOG_S, "KSZ ByeByeDPI worker already running");
        return -1;
    }
    ksz_proxy_running = 1;
    ksz_stop_requested = 0;
    server_fd = -1;
    pthread_mutex_unlock(&ksz_proxy_mutex);

    int argc = (*env)->GetArrayLength(env, args);
    char **argv = calloc((size_t)argc + 1U, sizeof(char *));
    int result = -1;
    if (!argv) goto cleanup;

    for (int i = 0; i < argc; i++) {
        jstring arg = (jstring)(*env)->GetObjectArrayElement(env, args, i);
        if (!arg) goto cleanup;
        const char *value = (*env)->GetStringUTFChars(env, arg, NULL);
        if (value) {
            argv[i] = strdup(value);
            (*env)->ReleaseStringUTFChars(env, arg, value);
        }
        (*env)->DeleteLocalRef(env, arg);
        if (!argv[i]) goto cleanup;
    }

    ksz_reset_native_state();
    LOG(LOG_S, "starting KSZ ByeByeDPI v1.8.3 worker with %d args", argc);
    result = main(argc, argv);

cleanup:
    if (argv) {
        for (int i = 0; i < argc; i++) free(argv[i]);
        free(argv);
    }
    /* main() calls clear_params() on every normal/error return path. */
    ksz_reset_native_state();
    pthread_mutex_lock(&ksz_proxy_mutex);
    server_fd = -1;
    ksz_stop_requested = 0;
    ksz_proxy_running = 0;
    pthread_mutex_unlock(&ksz_proxy_mutex);
    LOG(LOG_S, "KSZ ByeByeDPI worker returned %d", result);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_kotestrategyz_android_KSZByeByeDpiNative_stopProxy(
        __attribute__((unused)) JNIEnv *env,
        __attribute__((unused)) jobject thiz)
{
    pthread_mutex_lock(&ksz_proxy_mutex);
    ksz_stop_requested = 1;
    int running = ksz_proxy_running;
    pthread_mutex_unlock(&ksz_proxy_mutex);
    if (running) ksz_wake_event_loop();
    return 0;
}
'''
(jni_target / "ksz-byedpi-jni.c").write_text(jni, encoding="utf-8")

text = cmake.read_text(encoding="utf-8")
anchor = "target_link_libraries(byedpi PRIVATE android log)"
block = r'''
# Pinned romanvht/ByeByeDPI v1.8.3 engine. Kept in a separate shared library
# while the KSZ adapter is validated; it never owns Android VPN/TUN.
set(KSZ_BYEBYEDPI_DIR "${CMAKE_CURRENT_SOURCE_DIR}/ksz-byedpi")
file(GLOB KSZ_BYEBYEDPI_SRC CONFIGURE_DEPENDS
    "${KSZ_BYEBYEDPI_DIR}/byedpi/*.c")
list(REMOVE_ITEM KSZ_BYEBYEDPI_SRC
    "${KSZ_BYEBYEDPI_DIR}/byedpi/win_service.c")
add_library(kszbyedpi SHARED
    ${KSZ_BYEBYEDPI_SRC}
    "${KSZ_BYEBYEDPI_DIR}/ksz-byedpi-jni.c")
target_include_directories(kszbyedpi PRIVATE
    "${KSZ_BYEBYEDPI_DIR}"
    "${KSZ_BYEBYEDPI_DIR}/byedpi")
target_compile_options(kszbyedpi PRIVATE
    -std=c99 -O2 -Wall -Wno-unused -Wextra -Wno-unused-parameter -pedantic)
target_compile_definitions(kszbyedpi PRIVATE ANDROID_APP)
target_link_libraries(kszbyedpi PRIVATE android log dl)
target_link_options(kszbyedpi PRIVATE "-Wl,--wrap=daemon" "-Wl,-z,max-page-size=16384")
'''
block = block.replace(r"\${", "${")
if block.strip() not in text:
    if text.count(anchor) != 1:
        raise SystemExit("Could not safely add v1.8.3 native target to generated CMakeLists.txt")
    text = text.replace(anchor, anchor + "\n" + block, 1)
cmake.write_text(text, encoding="utf-8")
# Instrumented Android test exercises the actual JNI bridge on an Android runtime.
android_test = generated / "app/src/androidTest/java/com/kotestrategyz/android/KSZByeByeDpiNativeLifecycleTest.kt"
android_test.parent.mkdir(parents=True, exist_ok=True)
android_test.write_text(r"""package com.kotestrategyz.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class KSZByeByeDpiNativeLifecycleTest {
    @Test
    fun nativeJniStartsStopsAndRestartsOnAndroid() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            repeat(2) { cycle ->
                val port = ServerSocket(0).use { it.localPort }
                val args = arrayOf("ciadpi", "-i", "127.0.0.1", "-p", port.toString(), "-x", "0")
                val started = executor.submit<Int> { KSZByeByeDpiNative.startProxy(args) }

                var listening = false
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (System.nanoTime() < deadline && !started.isDone) {
                    try {
                        Socket().use { socket ->
                            socket.connect(InetSocketAddress("127.0.0.1", port), 150)
                            listening = true
                        }
                    } catch (_: Exception) {
                        Thread.sleep(50)
                    }
                    if (listening) break
                }
                if (!listening) {
                    val outcome = if (started.isDone) {
                        runCatching { "native_return=${started.get(1, TimeUnit.SECONDS)}" }
                            .getOrElse { "native_exception=${it.javaClass.simpleName}:${it.message}" }
                    } else {
                        "native_worker_still_running_after_8s"
                    }
                    KSZByeByeDpiNative.stopProxy()
                    assertTrue("native JNI listener did not start in cycle ${cycle + 1}: $outcome", listening)
                }
                // Explicitly request shutdown after confirming the listener accepts connections.
                KSZByeByeDpiNative.stopProxy()
                assertEquals("native worker did not exit cleanly in cycle ${cycle + 1}",
                    0, started.get(8, TimeUnit.SECONDS))
            }
        } finally {
            runCatching { KSZByeByeDpiNative.stopProxy() }
            executor.shutdownNow()
        }
    }
}
""", encoding="utf-8")

# The upstream wrapper changes applicationId for KSZ; its original package-name
# assertion is stale after integration. Preserve a meaningful instrumentation smoke test.
sample_test = generated / "app/src/androidTest/java/io/github/dovecoteescapee/byedpi/ExampleInstrumentedTest.kt"
if sample_test.is_file():
    sample_test.write_text("""package io.github.dovecoteescapee.byedpi

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun useAppContext() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("KSZ target application id must not be blank", appContext.packageName.isNotBlank())
    }
}
""", encoding="utf-8")

print("Staged pinned ByeByeDPI v1.8.3 native sources and isolated libkszbyedpi target.")
