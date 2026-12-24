#!/usr/bin/env python3
"""Port KSZ IP-family policy and restart-safe lifecycle to pinned ByeByeDPI v1.8.3."""
from pathlib import Path
import sys


def replace_once(path: Path, source: str, old: str, new: str, label: str) -> str:
    if old not in source and new in source:
        return source
    count = source.count(old)
    if count != 1:
        raise SystemExit(f"{path}: expected one {label} anchor, found {count}")
    return source.replace(old, new, 1)


def patch_file(root: Path, relative: str, edits: list[tuple[str, str, str]]) -> None:
    path = root / relative
    if not path.is_file():
        raise SystemExit(f"Missing upstream native source: {path}")
    source = path.read_text(encoding="utf-8")
    for old, new, label in edits:
        source = replace_once(path, source, old, new, label)
    path.write_text(source, encoding="utf-8")



def patch_eventfd_lifecycle(native: Path) -> None:
    """Add an explicit, race-safe eventfd wakeup to the pinned Linux epoll loop."""
    conev = native / "conev.c"
    source = conev.read_text(encoding="utf-8")
    if "ksz_publish_wake_fd" not in source:
        include_anchor = '#include "conev.h"\n'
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
        if source.count(include_anchor) != 1:
            raise SystemExit("Could not safely add eventfd lifecycle helpers to conev.c")
        source = source.replace(include_anchor, include_anchor + wake_code, 1)
        init_anchor = "    pool->efd = efd;\n"
        init_patch = """    pool->efd = efd;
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
        if source.count(init_anchor) != 1:
            raise SystemExit("Could not safely register the eventfd with epoll")
        source = source.replace(init_anchor, init_patch, 1)
        max_anchor = "    pool->max = count;\n"
        if source.count(max_anchor) != 1:
            raise SystemExit("Could not initialize the eventfd descriptor field")
        source = source.replace(max_anchor, "    pool->wake_fd = -1;\n" + max_anchor, 1)
        cleanup_anchor = "    #ifndef NOEPOLL\n    if (pool->efd)\n        close(pool->efd);\n"
        cleanup_patch = """    #ifndef NOEPOLL
    if (pool->wake_fd >= 0) {
        ksz_unpublish_wake_fd(pool->wake_fd);
        close(pool->wake_fd);
        pool->wake_fd = -1;
    }
    if (pool->efd)
        close(pool->efd);
"""
        if source.count(cleanup_anchor) != 1:
            raise SystemExit("Could not safely add eventfd cleanup")
        source = source.replace(cleanup_anchor, cleanup_patch, 1)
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
        if source.count(event_anchor) != 1:
            raise SystemExit("Could not safely handle the eventfd epoll event")
        source = source.replace(event_anchor, event_patch, 1)
        loop_anchor = "while (!pool->brk)"
        if source.count(loop_anchor) != 1:
            raise SystemExit("Could not safely patch the upstream event-loop condition")
        source = source.replace(loop_anchor, "while (!pool->brk && !ksz_should_stop())", 1)
        null_anchor = "        if (!val) {\n            if (get_e() == EINTR)"
        null_patch = "        if (!val) {\n            if (pool->brk || ksz_should_stop()) break;\n            if (get_e() == EINTR)"
        if source.count(null_anchor) != 1:
            raise SystemExit("Could not safely add event-loop cancellation exit")
        source = source.replace(null_anchor, null_patch, 1)
        conev.write_text(source, encoding="utf-8")

    conev_h = native / "conev.h"
    header = conev_h.read_text(encoding="utf-8")
    if "    int wake_fd;" not in header:
        field_anchor = "    int efd;\n"
        if header.count(field_anchor) != 1:
            raise SystemExit("Could not add the eventfd descriptor to struct poolhd")
        header = header.replace(field_anchor, field_anchor + "    int wake_fd;\n", 1)
        conev_h.write_text(header, encoding="utf-8")

    required = ("eventfd(", "ksz_publish_wake_fd", "ksz_unpublish_wake_fd",
                "ksz_wake_event_loop", "while (!pool->brk && !ksz_should_stop())")
    if any(token not in conev.read_text(encoding="utf-8") for token in required):
        raise SystemExit("ByeByeDPI eventfd lifecycle patch is incomplete")


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit("usage: patch-byebyedpi-native.py <ByeByeDPI-checkout>")
    root = Path(sys.argv[1]).resolve()
    native = root / "app/src/main/cpp/byedpi"
    if not native.is_dir():
        raise SystemExit(f"ByeDPI native submodule not found: {native}")

    patch_file(native, "params.h", [
        ("    bool ipv6;\n", "    int ip_family; /* 0=auto, 4=IPv4 only, 6=IPv6 only */\n", "IP family field"),
    ])
    patch_file(native, "main.c", [
        ("    .ipv6 = 1,\n", "    .ip_family = 0,\n", "automatic IP family default"),
        ('    {"no-ipv6",       0, 0, \'X\'},\n',
         '    {"no-ipv6",       0, 0, \'X\'},\n    {"ipv6-only",     0, 0, \'6\'},\n',
         "IPv6-only long option"),
        ("        case 'X':\n            params.ipv6 = 0;\n            break;",
         "        case 'X':\n            params.ip_family = 4;\n            break;\n        case '6':\n            params.ip_family = 6;\n            break;",
         "IPv4 and IPv6-only option handling"),
        ("    if (params.baddr.sa.sa_family != AF_INET6) {\n        params.ipv6 = 0;\n    }",
         "    if (params.ip_family == 0 && params.baddr.sa.sa_family != AF_INET6) {\n        params.ip_family = 4;\n    }\n    if (params.ip_family == 6 && params.baddr.sa.sa_family != AF_INET6) {\n        LOG(LOG_E, \"IPv6-only mode requires an IPv6 listener address\\n\");\n        return -1;\n    }",
         "bind-address and explicit family consistency"),
        ("    params.need_free_n = 0;\n", "    params.need_free_n = 0;\n    free(params.need_free);\n    params.need_free = 0;\n", "release argument allocation list"),
        ("\n\nint parse_args(int argc, char **argv) \n",
         "\n\nextern void ksz_set_server_fd(int fd);\n\n"
         "void ksz_reset_native_state(void)\n"
         "{\n"
         "    /* getopt_long keeps process-global parser state across JNI restarts. */\n"
         "    optind = 1;\n"
         "    memset(&params, 0, sizeof(params));\n"
         "    params.await_int = 10;\n"
         "    params.ip_family = 0;\n"
         "    params.resolve = 1;\n"
         "    params.udp = 1;\n"
         "    params.max_open = 512;\n"
         "    params.bfsize = 16384;\n"
         "    params.baddr.in6.sin6_family = AF_INET6;\n"
         "    params.laddr.in.sin_family = AF_INET;\n"
         "    fake_tls = (struct packet){ sizeof(tls_data), tls_data, 0 };\n"
         "    fake_http = (struct packet){ sizeof(http_data), http_data, 0 };\n"
         "    fake_udp = (struct packet){ sizeof(udp_data), udp_data, 0 };\n"
         "    ksz_set_server_fd(-1);\n"
         "}\n\n"
         "int parse_args(int argc, char **argv) \n",
         "restart-safe native default reset"),
    ])
    patch_file(root / "app/src/main/cpp", "main.h", [
        ("int main(int argc, char **argv);\n",
         "int main(int argc, char **argv);\nvoid ksz_reset_native_state(void);\n",
         "native reset declaration"),
    ])
    patch_file(native, "proxy.c", [
        ("int server_fd;\n", "int server_fd = -1;\nextern void ksz_set_server_fd(int fd);\n", "initial listener descriptor"),
        ("    server_fd = srvfd;\n    \n    struct poolhd *pool = init_pool(params.max_open * 2 + 1);\n",
         "    ksz_set_server_fd(srvfd);\n    \n    struct poolhd *pool = init_pool(params.max_open * 2 + 1);\n",
         "publish listener descriptor under lifecycle lock"),
        ("        close(srvfd);\n        return -1;\n    }\n    if (!add_event(pool, &on_accept, srvfd, POLLIN)) {\n        destroy_pool(pool);\n        close(srvfd);\n        return -1;\n    }\n    loop_event(pool);\n    \n    LOG(LOG_S, \"exit\\n\");\n    destroy_pool(pool);\n    return 0;",
         "        ksz_set_server_fd(-1);\n        close(srvfd);\n        return -1;\n    }\n    if (!add_event(pool, &on_accept, srvfd, POLLIN)) {\n        ksz_set_server_fd(-1);\n        destroy_pool(pool);\n        return -1;\n    }\n    loop_event(pool);\n    \n    LOG(LOG_S, \"exit\\n\");\n    ksz_set_server_fd(-1);\n    destroy_pool(pool);\n    return 0;",
         "clear listener descriptor after event loop"),
        ("    hints.ai_family = params.ipv6 ? AF_UNSPEC : AF_INET;",
         "        hints.ai_family = params.ip_family == 4 ? AF_INET : (params.ip_family == 6 ? AF_INET6 : AF_UNSPEC);",
         "resolver address family"),
        ("        dst->in.sin_family = AF_INET;\n        dst->in.sin_addr = r->i4;",
         "        if (params.ip_family == 6) return -1;\n        dst->in.sin_family = AF_INET;\n        dst->in.sin_addr = r->i4;",
         "SOCKS4 IPv4 literal family enforcement"),
        ("        case S_ATP_I4:\n            addr->in.sin_family = AF_INET;",
         "        case S_ATP_I4:\n            if (params.ip_family == 6) return -S_ER_ATP;\n            addr->in.sin_family = AF_INET;",
         "SOCKS5 IPv4 literal family enforcement"),
        ("            if (!params.ipv6)\n                return -S_ER_ATP;",
         "            if (params.ip_family == 4)\n                return -S_ER_ATP;",
         "IPv6 literal family enforcement"),
    ])
    patch_eventfd_lifecycle(native)
    print("Ported KSZ IP-family policy and eventfd-wakeable restart-safe lifecycle to ByeByeDPI v1.8.3.")


if __name__ == "__main__":
    main()
