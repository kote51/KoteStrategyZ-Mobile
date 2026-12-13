#!/usr/bin/env python3
"""Static compatibility checks for the pinned ByeDPI 0.17.3 native engine."""
from pathlib import Path
import sys

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
cpp = root / "app/src/main/cpp"
byedpi = cpp / "byedpi"
main = (byedpi / "main.c").read_text(encoding="utf-8")
params = (byedpi / "params.h").read_text(encoding="utf-8")
proxy = (byedpi / "proxy.c").read_text(encoding="utf-8")
jni = (cpp / "native-lib.c").read_text(encoding="utf-8")
cmake = (cpp / "CMakeLists.txt").read_text(encoding="utf-8")
kt = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/core/ByeDpiProxy.kt").read_text(encoding="utf-8")
prefs = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/core/ByeDpiProxyPreferences.kt").read_text(encoding="utf-8")

checks = {
    "ByeDPI 0.17.3 source": '#define VERSION "17.3"' in main,
    "new -Q fake TLS modifier": "fake-tls-mod" in main and "case 'Q':" in main,
    "new split-position grammar": "offset[:repeats:skip]" in main,
    "separate IP family field": "int ip_family;" in params and "params.ipv6" not in main + proxy,
    "IPv6-only option": "ipv6-only" in main and "case '6':" in main,
    "IPv4-only option": "no-ipv6" in main and "params.ip_family = 4" in main,
    "IPv4/IPv6 resolver policy": "params.ip_family == 4 ? AF_INET" in proxy,
    "restartable JNI lifecycle": "params = default_params" in jni and "optind = 1;" in jni,
    "stop waits for listener": "waiting for listener" in jni and "shutdown(fd, SHUT_RDWR)" in jni,
    "distinct native failure stages": all(x in jni for x in ("-1001", "-1002", "-1003")),
    "JNI command-line API": "jniStartProxy(args)" in kt and "jniStopProxy()" in kt,
    "UI preferences converted to argv": "val uiargs: Array<String>" in prefs,
    "16K page-size linker alignment": "max-page-size=16384" in cmake,
}
failed = [name for name, ok in checks.items() if not ok]
if failed:
    raise SystemExit("ByeDPI native compatibility checks failed: " + ", ".join(failed))
print("ByeDPI 0.17.3 native compatibility checks: OK")
