#!/usr/bin/env python3
"""Contract tests for DPI startup readiness and safe settings backup/restore."""
# ADR-0001: assert the single-owner VPN/TUN lifecycle contract.
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
vpn = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/services/ByeDpiVpnService.kt").read_text(encoding="utf-8")
patcher = Path("scripts/patch-dpi-startup-recovery.py").read_text(encoding="utf-8")
prepare_script = Path("scripts/prepare-engine.sh").read_text(encoding="utf-8")
activity = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/MainActivity.kt").read_text(encoding="utf-8")
menu = root / "app/src/main/res/menu/menu_main.xml"
backup = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszSettingsBackup.kt").read_text(encoding="utf-8")

wrapper = root / "app/src/main/java/io/github/dovecoteescapee/byedpi/core/ByeDpiProxy.kt"
wrapper_source = wrapper.read_text(encoding="utf-8")
if "return fd // Preserve native parse/listener failure codes for diagnostics." not in wrapper_source:
    raise SystemExit("ByeDPI wrapper still collapses native argument/listener failures into generic -1")
host_source = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineHost.kt").read_text(encoding="utf-8")
for token in ("native_start_or_runtime", "native_start_failed_unclassified", "engine_native_start_failed",
              'if (result < 0)', '"port_preflight_free"'):
    if token not in host_source:
        raise SystemExit("DPI native startup failure diagnostics missing: " + token)
if "native_engine_runtime" in host_source:
    raise SystemExit("Generic native start failures must not be mislabeled as runtime-only exits")
if "preserve native socket creation failure code" not in prepare_script:
    raise SystemExit("Build preparation does not preserve native ByeDPI creation error codes")

for token in ("dpi_start_requested", "dpi_start_phase", "dpi_start_failed",
              "dpi_start_linkage_failed", 'startupPhase = "proxy_listener"',
              'startupPhase = "tun2socks"', "DPI_LINKAGE_FAILURE"):
    if token not in vpn:
        raise SystemExit("DPI startup readiness contract missing: " + token)

start_start = vpn.index("private suspend fun start()")
start_end = vpn.index("private fun startForeground()", start_start)
start_method = vpn[start_start:start_end]
guard = "status == ServiceStatus.Connected || proxyJob != null || tunFd != null || startupCleanupPending"
if "mutex.withLock" not in start_method or guard not in start_method:
    raise SystemExit("DPI startup must re-check state inside the lifecycle mutex")
if start_method.index("mutex.withLock") > start_method.index(guard):
    raise SystemExit("DPI startup guard must run after acquiring the mutex")
for token in ("dpi_start_ignored", "dpi_start_cancelled", "startupCleanupPending = true", "startupCleanupPending = false", "NonCancellable", "readyServicePorts = startServiceEngines()"):
    if token not in start_method:
        raise SystemExit("DPI concurrent-start/cancellation contract missing: " + token)
if start_method.count("readyServicePorts = startServiceEngines()") != 1:
    raise SystemExit("DPI engine startup must be dispatched once per accepted start")
if start_method.index(guard) > start_method.index("readyServicePorts = startServiceEngines()"):
    raise SystemExit("Duplicate START must be rejected before launching service engines")

manager = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZServiceEngineManager.kt").read_text(encoding="utf-8")
probe = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/Socks5ServiceProbe.kt").read_text(encoding="utf-8")
candidate_service = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZStrategyTestService.kt").read_text(encoding="utf-8")
proxy_adapter = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KSZByeDpiProxy.kt").read_text(encoding="utf-8")
if "KSZByeDpiProxyFactory.create()" not in candidate_service or "proxy.startProxy(commandArgs)" not in candidate_service:
    raise SystemExit("DPI candidate worker must start through the shared proxy adapter with argv boundaries intact")
if "ByeDpiProxyCmdPreferences(args)" not in proxy_adapter:
    raise SystemExit("Legacy proxy adapter must convert the argv array directly to native command preferences")
if 'joinToString(" ")' in candidate_service or 'joinToString(" ")' in proxy_adapter:
    raise SystemExit("DPI worker arguments must not be flattened and reparsed as a shell command")
argv_prefix = 'listOf("ciadpi", "-i", "127.0.0.1", "-p", TEST_PORT.toString())'
if argv_prefix not in candidate_service:
    raise SystemExit("DPI candidate probe argv must include the same executable/listener arguments as live workers")
if "timeoutMillis = 2_500" not in manager or "maxAttempts = 1" not in manager:
    raise SystemExit("DPI click-to-connect must use a bounded single startup probe")
if "probeTelegramMtProto(proxyHost, proxyPort, profileId, timeoutMillis)" in probe:
    raise SystemExit("DPI Telegram health probe must not depend on MTProto DC availability")
if "TELEGRAM_WEB_HTTP_OK" not in probe:
    raise SystemExit("Telegram DPI health must report the independent HTTPS route check")

if "replace_kotlin_method" not in patcher or "start_pattern = re.compile" in patcher or "pattern = re.compile" in patcher:
    raise SystemExit("DPI patcher must replace balanced methods and preserve adjacent helpers")
if "private fun startTun2Socks()" not in vpn or "private suspend fun startProxy()" not in vpn:
    raise SystemExit("DPI patch must preserve upstream proxy/TUN methods")

if "settingsBackupRegister" not in activity or "settingsRestoreRegister" not in activity:
    raise SystemExit("Settings backup/restore document pickers are not wired")
if "action_backup_settings" not in activity or "action_restore_settings" not in activity:
    raise SystemExit("Settings backup/restore menu actions are not wired")
tree = ET.parse(menu).getroot()
ids = {item.attrib.get("{http://schemas.android.com/apk/res/android}id", "") for item in tree.iter()}
if not any(x.endswith("action_backup_settings") for x in ids) or not any(x.endswith("action_restore_settings") for x in ids):
    raise SystemExit("Settings backup/restore menu items are missing")

for token in ('"ksz-settings-backup"', "BACKUP_VERSION_UNSUPPORTED", "BACKUP_TOO_LARGE",
              "private.?key", "preshared.?key", "KszEventLog.record"):
    if token not in backup:
        raise SystemExit("Settings backup safety contract missing: " + token)
if 'key.matches(Regex("[A-Za-z0-9_.-]{1,128}"))' not in backup:
    raise SystemExit("Restore must validate preference key syntax before applying it")

print("DPI startup, concurrent engine startup, and settings backup/restore contracts: OK")
