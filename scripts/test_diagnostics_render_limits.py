#!/usr/bin/env python3
from pathlib import Path

diagnostics = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
whitelist = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")

checks = {
    "diagnostics visible text has a hard character bound": "MAX_VISIBLE_REPORT_CHARS = 24_000" in diagnostics and "value.takeLast(MAX_VISIBLE_REPORT_CHARS)" in diagnostics,
    "full diagnostic report remains persisted": "KszEventLog.writeLatestReport(this, latestReport)" in diagnostics,
    "full diagnostic report remains exportable": 'append(latestReport.ifBlank' in diagnostics,
    "new diagnostics output uses bounded preview": 'output.text = "✓ Диагностика завершена. Отчёт обновлён.\\n\\n" + visibleReport(value)' in diagnostics,
    "restored diagnostics output uses bounded preview": '" + visibleReport(latestReport)' in diagnostics,
    "whitelist diff runs off the UI thread": "withContext(Dispatchers.Default)" in whitelist,
    "whitelist keys are built directly into pre-sized sets": "mapTo(HashSet()) { it.type to it.value }" in whitelist,
    "whitelist diff avoids intermediate set subtraction": "newKeys - oldKeys" not in whitelist and "oldKeys - newKeys" not in whitelist,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + ": " + name)
if failed:
    raise SystemExit(1)
print("Diagnostics rendering and whitelist diff performance contracts passed.")
