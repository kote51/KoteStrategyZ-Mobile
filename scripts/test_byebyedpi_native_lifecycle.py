#!/usr/bin/env python3
"""Host-side start/stop/restart test for the pinned ByeByeDPI v1.8.3 native core."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_byebyedpi_native_lifecycle.py <ByeByeDPI-checkout>")
root = Path(sys.argv[1]).resolve()
cpp = root / "app/src/main/cpp"
native = cpp / "byedpi"
for name in ("main.c", "proxy.c", "conev.c", "desync.c", "extend.c", "packets.c", "mpool.c"):
    if not (native / name).is_file():
        raise SystemExit("Missing native source for lifecycle harness: " + name)
if not (cpp / "main.h").is_file():
    raise SystemExit("Missing patched native main.h")

cc = shutil.which("cc")
if not cc:
    raise SystemExit("Host C compiler is required for native lifecycle test")

harness = r"""
#include <errno.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>

void ksz_reset_native_state(void);
void ksz_wake_event_loop(void);

extern int server_fd;
extern int optind;
int ksz_native_main(int argc, char **argv);

static pthread_mutex_t lifecycle_mutex = PTHREAD_MUTEX_INITIALIZER;
static int stop_requested;
static int worker_result = -999;

int ksz_should_stop(void)
{
    pthread_mutex_lock(&lifecycle_mutex);
    int stopping = stop_requested;
    pthread_mutex_unlock(&lifecycle_mutex);
    return stopping;
}

void ksz_set_server_fd(int fd)
{
    pthread_mutex_lock(&lifecycle_mutex);
    server_fd = fd;
    pthread_mutex_unlock(&lifecycle_mutex);
}

int __wrap_daemon(int nochdir, int noclose)
{
    (void)nochdir;
    (void)noclose;
    errno = EPERM;
    return -1;
}

static void *run_native(void *opaque)
{
    char **argv = (char **)opaque;
    worker_result = ksz_native_main(7, argv);
    return NULL;
}

static int choose_port(void)
{
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return -1;
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    addr.sin_port = 0;
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        close(fd);
        return -1;
    }
    socklen_t len = sizeof(addr);
    if (getsockname(fd, (struct sockaddr *)&addr, &len) < 0) {
        close(fd);
        return -1;
    }
    int port = ntohs(addr.sin_port);
    close(fd);
    return port;
}

static int wait_for_listener(int port)
{
    for (int i = 0; i < 100; i++) {
        int fd = socket(AF_INET, SOCK_STREAM, 0);
        if (fd < 0) return 0;
        struct sockaddr_in addr;
        memset(&addr, 0, sizeof(addr));
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        addr.sin_port = htons((unsigned short)port);
        int result = connect(fd, (struct sockaddr *)&addr, sizeof(addr));
        close(fd);
        if (result == 0) return 1;
        usleep(50000);
    }
    return 0;
}

static int run_cycle(int cycle)
{
    int port = choose_port();
    if (port <= 0) {
        fprintf(stderr, "cycle %d: could not reserve an ephemeral port\n", cycle);
        return 1;
    }
    char port_text[16];
    snprintf(port_text, sizeof(port_text), "%d", port);
    char *argv[] = {"ciadpi", "-i", "127.0.0.1", "-p", port_text, "-x", "0", NULL};

    pthread_mutex_lock(&lifecycle_mutex);
    stop_requested = 0;
    pthread_mutex_unlock(&lifecycle_mutex);
    optind = 1;
    ksz_reset_native_state();
    worker_result = -999;

    pthread_t worker;
    if (pthread_create(&worker, NULL, run_native, argv) != 0) {
        fprintf(stderr, "cycle %d: pthread_create failed\n", cycle);
        return 1;
    }

    int ready = wait_for_listener(port);
    pthread_mutex_lock(&lifecycle_mutex);
    stop_requested = 1;
    pthread_mutex_unlock(&lifecycle_mutex);
    ksz_wake_event_loop();

    pthread_join(worker, NULL);
    pthread_mutex_lock(&lifecycle_mutex);
    stop_requested = 0;
    pthread_mutex_unlock(&lifecycle_mutex);
    ksz_reset_native_state();

    if (!ready) {
        fprintf(stderr, "cycle %d: native listener never became ready\n", cycle);
        return 1;
    }
    if (worker_result != 0) {
        fprintf(stderr, "cycle %d: native main returned %d\n", cycle, worker_result);
        return 1;
    }
    if (server_fd != -1) {
        fprintf(stderr, "cycle %d: listener descriptor was not reset\n", cycle);
        return 1;
    }
    return 0;
}

int main(void)
{
    if (run_cycle(1) != 0) return 1;
    if (run_cycle(2) != 0) return 1;
    puts("ByeByeDPI v1.8.3 native listener start/stop/restart cycles passed");
    return 0;
}
"""
with tempfile.TemporaryDirectory(prefix="ksz-byedpi-lifecycle-") as temp:
    temp_path = Path(temp)
    harness_path = temp_path / "lifecycle_harness.c"
    harness_path.write_text(harness, encoding="utf-8")
    main_obj = temp_path / "main.o"
    objects = [main_obj]
    common = [
        cc, "-std=c99", "-O2", "-D_DEFAULT_SOURCE", "-D_XOPEN_SOURCE=500",
        "-Wno-unused", "-Wextra", "-Wno-unused-parameter", "-pedantic",
        "-pthread", "-I", str(cpp), "-I", str(native),
    ]
    subprocess.run(common + ["-Dmain=ksz_native_main", "-c", str(native / "main.c"), "-o", str(main_obj)], check=True)
    for name in ("proxy.c", "conev.c", "desync.c", "extend.c", "packets.c", "mpool.c"):
        obj = temp_path / (name + ".o")
        subprocess.run(common + ["-c", str(native / name), "-o", str(obj)], check=True)
        objects.append(obj)
    binary = temp_path / "lifecycle-test"
    subprocess.run(
        common + [str(harness_path), *map(str, objects), "-Wl,--wrap=daemon", "-lm", "-o", str(binary)],
        check=True,
    )
    subprocess.run([str(binary)], check=True, timeout=20)
