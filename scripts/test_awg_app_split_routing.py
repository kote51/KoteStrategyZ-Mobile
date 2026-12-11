#!/usr/bin/env python3
"""Source guard for Android AmneziaWG per-application split routing."""
from pathlib import Path

activity = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")
policy = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AwgAppSplitRouting.kt").read_text(encoding="utf-8")
editor = Path("core/src/main/kotlin/com/kotestrategyz/core/AwgInterfaceConfigEditor.kt").read_text(encoding="utf-8")

checks = {
    "split-routing control is visible": 'text = "Раздельная маршрутизация приложений"' in activity,
    "include-only mode is offered": "Mode.INCLUDE_ONLY" in activity and "IncludedApplications" in policy,
    "exclude-selected mode is offered": "Mode.EXCLUDE_SELECTED" in activity and "ExcludedApplications" in policy,
    "installed launcher apps are enumerated": "queryIntentActivities" in policy and "CATEGORY_LAUNCHER" in policy,
    "package names are validated": "packagePattern.matches" in policy,
    "selection is bounded": "packages.size <= 128" in policy,
    "both directives are replaced in Interface": "AwgInterfaceConfigEditor.replaceApplicationFilter" in policy and "IncludedApplications" in editor and "ExcludedApplications" in editor and 'joinToString("|")' in editor,
    "policy is applied before tunnel start": "AwgAppSplitRouting.apply(" in activity and activity.index("AwgAppSplitRouting.apply(") < activity.index("AmneziaWgController.connect("),
    "original profile is saved separately from runtime split policy": "SavedAmneziaConfigStore.save(applicationContext, config, displayName)" in activity,
    "reset option exists": "AwgAppSplitRouting.clear(applicationContext)" in activity,
}
missing = [label for label, ok in checks.items() if not ok]
if missing:
    raise SystemExit("AWG app split-routing regression: " + ", ".join(missing))
print("AWG app split-routing source checks passed (Android runtime verification still required)")
