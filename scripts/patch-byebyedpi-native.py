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
        ("        ksz_set_server_fd(-1);\n        close(srvfd);\n        return -1;\n    }\n    if (!add_event(pool, &on_accept, srvfd, POLLIN)) {\n        ksz_set_server_fd(-1);\n        destroy_pool(pool);\n        close(srvfd);\n        return -1;\n    }\n    loop_event(pool);\n    \n    LOG(LOG_S, \"exit\\n\");\n    ksz_set_server_fd(-1);\n    destroy_pool(pool);\n    return 0;",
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
    print("Ported KSZ IP-family policy and restart-safe single-worker lifecycle to ByeByeDPI v1.8.3.")


if __name__ == "__main__":
    main()
