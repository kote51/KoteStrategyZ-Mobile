#!/usr/bin/env python3
"""Validate KSZ IP-family changes on the staged ByeDPI v17.3 native source."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_byebyedpi_native_patch.py <ByeByeDPI-checkout>")
root = Path(sys.argv[1]) / "app/src/main/cpp/byedpi"
params = (root / "params.h").read_text(encoding="utf-8")
main = (root / "main.c").read_text(encoding="utf-8")
proxy = (root / "proxy.c").read_text(encoding="utf-8")
assert "int ip_family; /* 0=auto, 4=IPv4 only, 6=IPv6 only */" in params
assert ".ip_family = 0" in main
assert '{"ipv6-only",     0, 0, \'6\'}' in main
assert "case '6':\n            params.ip_family = 6;" in main
assert "params.ip_family == 6 && params.baddr.sa.sa_family != AF_INET6" in main
assert "params.ip_family == 4 ? AF_INET : (params.ip_family == 6 ? AF_INET6 : AF_UNSPEC)" in proxy
assert "if (params.ip_family == 6) return -1;" in proxy
assert "if (params.ip_family == 6) return -S_ER_ATP;" in proxy
assert "if (params.ip_family == 4)" in proxy
assert "params.ipv6" not in main + proxy + params
print("ByeDPI v17.3 IPv4/IPv6 patch contract passed")
