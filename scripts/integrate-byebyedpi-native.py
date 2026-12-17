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

# Android epoll_wait() must be woken explicitly; closing/shutting down the
# listening socket and pthread-directed signals are not reliable cancellation.
# Add one eventfd sentinel to the upstream epoll set and publish it safely to JNI.
conev = target_core / "conev.c"
conev_text = conev.read_text(encoding="utf-8")
header_anchor = '#include "conev.h"\n'
if conev_text.count(header_anchor) != 1:
    raise SystemExit("Could not safely add Android eventfd includes to conev.c")
wake_code = r"""
#include <stdint.h>
#include <pthread.h>
#include <sys/eventfd.h>
#include <unistd.h>
extern int ksz_should_stop(void);

static pthread_mutex_t ksz_wake_mutex = PTHREAD_MUTEX_INITIALIZER;
static int ksz_active_wake_fd = -1;

void ksz_publish_wake_fd(int fd)
{
    pthread_mutex_lock(&ksz_wake_mutex);
    ksz_active_wake_fd = fd;
    if (fd >= 0 && ksz_should_stop()) {
        uint64_t one = 1;
        (void)write(fd, &one, sizeof(one));
    }
    pthread_mutex_unlock(&ksz_wake_mutex);
}

void ksz_unpublish_wake_fd(int fd)
{
    pthread_mutex_lock(&ksz_wake_mutex);
    if (ksz_active_wake_fd == fd) ksz_active_wake_fd = -1;
    pthread_mutex_unlock(&ksz_wake_mutex);
}

void ksz_wake_event_loop(void)
{
    pthread_mutex_lock(&ksz_wake_mutex);
    if (ksz_active_wake_fd >= 0) {
        uint64_t one = 1;
        (void)write(ksz_active_wake_fd, &one, sizeof(one));
    }
    pthread_mutex_unlock(&ksz_wake_mutex);
}
"""
conev_text = conev_text.replace(header_anchor, header_anchor + wake_code, 1)
pool_anchor = "    pool->efd = efd;\n"
pool_patch = """    pool->efd = efd;
    pool->wake_fd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    if (pool->wake_fd < 0) {
        close(efd);
        free(pool);
        return 0;
    }
    struct epoll_event wake_ev = { .events = EPOLLIN, .data = { .ptr = 0 } };
    if (epoll_ctl(pool->efd, EPOLL_CTL_ADD, pool->wake_fd, &wake_ev)) {
        close(pool->wake_fd);
        close(pool->efd);
        free(pool);
        return 0;
    }
    ksz_publish_wake_fd(pool->wake_fd);
"""
if conev_text.count(pool_anchor) != 1:
    raise SystemExit("Could not safely register the Android eventfd in the upstream epoll pool")
conev_text = conev_text.replace(pool_anchor, pool_patch, 1)
pool_init_anchor = "    pool->max = count;\n"
if conev_text.count(pool_init_anchor) != 1:
    raise SystemExit("Could not initialize the eventfd descriptor sentinel")
conev_text = conev_text.replace(pool_init_anchor, "    pool->wake_fd = -1;\n" + pool_init_anchor, 1)
destroy_anchor = "    #ifndef NOEPOLL\n    if (pool->efd)\n        close(pool->efd);\n"
destroy_patch = """    #ifndef NOEPOLL
    if (pool->wake_fd >= 0) {
        ksz_unpublish_wake_fd(pool->wake_fd);
        close(pool->wake_fd);
        pool->wake_fd = -1;
    }
    if (pool->efd)
        close(pool->efd);
"""
if conev_text.count(destroy_anchor) != 1:
    raise SystemExit("Could not safely add eventfd cleanup to destroy_pool")
conev_text = conev_text.replace(destroy_anchor, destroy_patch, 1)
event_anchor = "        struct eval *val = pool->pevents[i].data.ptr;\n        *offs = i - 1;\n"
event_patch = """        struct eval *val = pool->pevents[i].data.ptr;
        *offs = i - 1;
        if (!val) {
            uint64_t counter;
            while (read(pool->wake_fd, &counter, sizeof(counter)) > 0) { }
            pool->brk = true;
            *offs = -1;
            return 0;
        }
"""
if conev_text.count(event_anchor) != 1:
    raise SystemExit("Could not safely handle the eventfd wake event")
conev_text = conev_text.replace(event_anchor, event_patch, 1)
loop_anchor = "while (!pool->brk)"
if conev_text.count(loop_anchor) != 1:
    raise SystemExit("Could not safely patch the pinned ByeDPI event-loop stop condition")
conev_text = conev_text.replace(loop_anchor, "while (!pool->brk && !ksz_should_stop())", 1)
old_null = "        if (!val) {\n            if (get_e() == EINTR)"
new_null = "        if (!val) {\n            if (pool->brk || ksz_should_stop()) break;\n            if (get_e() == EINTR)"
if conev_text.count(old_null) != 1:
    raise SystemExit("Could not safely add event-loop cancellation exit")
conev_text = conev_text.replace(old_null, new_null, 1)
conev.write_text(conev_text, encoding="utf-8")
conev_h = target_core / "conev.h"
conev_h_text = conev_h.read_text(encoding="utf-8")
field_anchor = "    int efd;\n"
if conev_h_text.count(field_anchor) != 1:
    raise SystemExit("Could not add the wake descriptor to the upstream pool structure")
conev_h_text = conev_h_text.replace(field_anchor, field_anchor + "    int wake_fd;\n", 1)
conev_h.write_text(conev_h_text, encoding="utf-8")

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
