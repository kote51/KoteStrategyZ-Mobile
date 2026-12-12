from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android"

event_log = (ANDROID / "KszEventLog.kt").read_text(encoding="utf-8")
network_screen = (ANDROID / "NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
awg_screen = (ANDROID / "AmneziaWgActivity.kt").read_text(encoding="utf-8")

assert "fun appendLatestReportSection(" in event_log
assert "atomicFile.startWrite()" in event_log
assert "current.indexOf(marker)" in event_log
assert "section.take(64 * 1024)" in event_log
assert 'appendLatestReportSection(' in awg_screen
assert '"TELEGRAM TLS / WEBSOCKET MATRIX"' in awg_screen
assert "startActivity(Intent(this@AmneziaWgActivity, NetworkDiagnosticsActivity::class.java))" in awg_screen
assert '.setMessage(result.joinToString' not in awg_screen
assert "val savedReport = KszEventLog.readLatestReport(this)" in network_screen
assert "output.text = latestReport" in network_screen
assert '"PHYSICAL NETWORK DIAGNOSTICS"' in network_screen
assert "KszEventLog.readLatestReport(this@NetworkDiagnosticsActivity)" in network_screen
assert "private fun copyLog()" in network_screen and "private fun saveLog()" in network_screen

print("Unified Telegram diagnostics contract: OK")
