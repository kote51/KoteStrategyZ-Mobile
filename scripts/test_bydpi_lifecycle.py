from pathlib import Path
import sys

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
proxy = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/core/ByeDpiProxy.kt").read_text(encoding="utf-8")
service = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/services/ByeDpiVpnService.kt").read_text(encoding="utf-8")

assert "fun isRunning(): Boolean = fd >= 0" in proxy
assert "finally {" in proxy and "if (fd == socketFd) fd = -1" in proxy
assert "if (activeFd < 0) return 0" in proxy
assert "proxyJob?.isActive == true || tunFd != null || byeDpiProxy.isRunning()" in service
assert "lifecycleScope.launch { stop() }" in service
assert "if (byeDpiProxy.isRunning())" in service
assert 'if (status == ServiceStatus.Disconnected)' not in service
assert "proxyJob?.join()" in service

print("ByeDPI lifecycle contract: OK")
