#!/usr/bin/env python3
"""Static guard for the KSZ DPI engine adapter boundary."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
host = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineHost.kt").read_text()
test_service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZStrategyTestService.kt").read_text()
adapter = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZByeDpiProxy.kt").read_text()
bridge = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZByeByeDpiNative.kt").read_text()
prepare = (root / "scripts/prepare-engine.sh").read_text()
assert "KSZByeDpiProxyFactory.create()" in host
assert "proxy.startProxy(commandArgs)" in host
assert "io.github.dovecoteescapee.byedpi" not in host
assert "ByeDpiProxyCmdPreferences" not in host
assert "KSZByeDpiProxyFactory.create()" in test_service
assert "proxy.startProxy(commandArgs)" in test_service
assert "io.github.dovecoteescapee.byedpi" not in test_service
assert "suspend fun startProxy(args: Array<String>): Int" in adapter
assert "suspend fun stopProxy(): Int" in adapter
assert "override suspend fun startProxy(args: Array<String>): Int" in adapter
assert "override suspend fun stopProxy(): Int" in adapter
assert "ByeByeDpiV183Adapter" in adapter
assert "fun create(): KSZByeDpiProxy = ByeByeDpiV183Adapter()" in adapter
assert "fun createLegacy(): KSZByeDpiProxy = LegacyByeDpiProxyAdapter()" in adapter
assert "KSZByeByeDpiNative.startProxy(args)" in adapter
assert "KSZByeByeDpiNative.stopProxy()" in adapter
assert "System.loadLibrary(\"kszbyedpi\")" in bridge
assert "BYEBYEDPI_UPSTREAM_REF" in prepare
assert "verify-byebyedpi-upstream.py" in prepare
assert "integrate-byebyedpi-native.py" in prepare
assert "ByeDpiVpnService" not in adapter
print("KSZ ByeByeDPI legacy/v1.8.3 adapter boundary checks passed")
