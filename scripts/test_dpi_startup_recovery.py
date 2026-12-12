#!/usr/bin/env python3
"""Contract tests for DPI startup readiness and safe settings backup/restore."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
vpn = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/services/ByeDpiVpnService.kt").read_text(encoding="utf-8")
activity = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/MainActivity.kt").read_text(encoding="utf-8")
menu = root / "app/src/main/res/menu/menu_main.xml"
backup = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszSettingsBackup.kt").read_text(encoding="utf-8")

for token in ("dpi_start_requested", "dpi_start_phase", "dpi_start_failed",
              "dpi_proxy_listener_ready", "DPI_PROXY_LISTENER_NOT_READY", "nativeExit.isCompleted",
              'InetSocketAddress("127.0.0.1", proxyPort)'):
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

stop_start = vpn.index("private suspend fun stopProxy()")
stop_end = vpn.index("private fun startTun2Socks()", stop_start)
stop_method = vpn[stop_start:stop_end]
if "status == ServiceStatus.Disconnected" in stop_method:
    raise SystemExit("Cleanup must not skip native stop while UI status is disconnected")
if "job.isActive" not in stop_method or "job.join()" not in stop_method:
    raise SystemExit("Cleanup must stop and join active native worker")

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
