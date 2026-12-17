#!/usr/bin/env python3
"""Validate KSZ IP-family policy and restart-safe lifecycle on ByeByeDPI v1.8.3."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_byebyedpi_native_patch.py <ByeByeDPI-checkout>")
root = Path(sys.argv[1]) / "app/src/main/cpp/byedpi"
params = (root / "params.h").read_text(encoding="utf-8")
main = (root / "main.c").read_text(encoding="utf-8")
main_h = (root.parent / "main.h").read_text(encoding="utf-8")
proxy = (root / "proxy.c").read_text(encoding="utf-8")
conev = (root / "conev.c").read_text(encoding="utf-8")
conev_h = (root / "conev.h").read_text(encoding="utf-8")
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
for option in ('{"split",         1, 0, \'s\'}', '{"disorder",      1, 0, \'d\'}', '{"oob",           1, 0, \'o\'}', '{"disoob",        1, 0, \'q\'}', '{"tlsrec",        1, 0, \'r\'}'):
    assert option in main, "Android-safe preset option is not supported by the v1.8.3 native parser: " + option
assert "void ksz_reset_native_state(void)" in main
assert "void ksz_reset_native_state(void);" in main_h
assert "free(params.need_free);" in main
assert "params.await_int = 10;" in main
assert "params.max_open = 512;" in main
assert "ksz_set_server_fd(srvfd);" in proxy
assert proxy.count("ksz_set_server_fd(-1);") >= 3
event_loop_exit = proxy.index("loop_event(pool);")
listener_unpublish = proxy.index("ksz_set_server_fd(-1);", event_loop_exit)
pool_cleanup = proxy.index("destroy_pool(pool);", listener_unpublish)
assert listener_unpublish < pool_cleanup
assert "server_fd = -1;" in proxy
assert "int wake_fd;" in conev_h
for token in ("eventfd(", "ksz_publish_wake_fd", "ksz_unpublish_wake_fd", "ksz_wake_event_loop", "while (!pool->brk && !ksz_should_stop())"):
    assert token in conev, "Missing eventfd-based native cancellation: " + token
print("ByeByeDPI v1.8.3 IP-family and restart-safe lifecycle patch contract passed")
