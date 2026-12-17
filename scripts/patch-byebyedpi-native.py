#!/usr/bin/env python3
"""Port KSZ IPv4/IPv6 policy onto the pinned romanvht ByeDPI v17.3 API."""
from pathlib import Path
import sys


def replace_once(path: Path, source: str, old: str, new: str, label: str) -> str:
    if old not in source and new in source:
        return source  # already patched; keep prepare-engine.sh repeatable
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
    ])
    patch_file(native, "proxy.c", [
        ("    hints.ai_family = params.ipv6 ? AF_UNSPEC : AF_INET;",
         "    hints.ai_family = params.ip_family == 4 ? AF_INET : (params.ip_family == 6 ? AF_INET6 : AF_UNSPEC);",
         "resolver address family"),
        ("        dst->in.sin_family = AF_INET;\n        dst->in.sin_addr = r->i4;",
         "        if (params.ip_family == 6) return -1;\n        dst->in.sin_family = AF_INET;\n        dst->in.sin_addr = r->i4;",
         "SOCKS4 IPv4 literal family enforcement"),
        ("        case S_ATP_I4:\n            addr->in.sin_family = AF_INET;",
         "        case S_ATP_I4:\n            if (params.ip_family == 6) return -S_ER_ATP;\n            addr->in.sin_family = AF_INET;",
         "IPv4 literal family enforcement"),
        ("            if (!params.ipv6)\n                return -S_ER_ATP;",
         "            if (params.ip_family == 4)\n                return -S_ER_ATP;",
         "IPv6 literal family enforcement"),
    ])
    print("Ported KSZ IP-family policy onto ByeDPI v17.3 params and resolver API.")


if __name__ == "__main__":
    main()
