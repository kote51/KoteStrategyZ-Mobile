#!/usr/bin/env python3
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
helper = (ROOT / 'android-adapter/src/main/kotlin/com/kotestrategyz/android/AwgAppSplitRouting.kt').read_text()
activity = (ROOT / 'android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt').read_text()
editor = (ROOT / 'core/src/main/kotlin/com/kotestrategyz/core/AwgInterfaceConfigEditor.kt').read_text()
prepare = (ROOT / 'scripts/prepare-engine.sh').read_text()

checks = {
    'all installed packages enumerated': 'getInstalledApplications(0)' in helper and 'queryIntentActivities' not in helper,
    'launcher-only cap removed': '.take(256)' not in helper,
    'large complete package set supported': 'MAX_PACKAGES = 4096' in helper and 'packages.size <= 4096' in editor,
    'Android package visibility permission generated': 'android.permission.QUERY_ALL_PACKAGES' in prepare,
    'search by app name or package': 'Search application' in activity or 'Поиск приложения или package' in activity,
    'bulk selection available': 'Выбрать найденные' in activity and 'Снять найденные' in activity,
    'virtualized app rows': 'ListView(this)' in activity and 'object : BaseAdapter()' in activity and 'convertView as? CheckBox' in activity,
    'search keys cached once': 'val searchableApps = apps.map' in activity and 'labelKey = app.label.lowercase' in activity and 'packageKey = app.packageName.lowercase' in activity,
    'filter updates adapter without rebuilding all rows': 'adapter.notifyDataSetChanged()' in activity and 'rows.removeAllViews()' not in activity,
    'selection survives filtering': 'app.packageName in selected' in activity and 'selected.addAll(visible.map { it.packageName })' in activity,
    'include and exclude modes': 'INCLUDE_ONLY' in helper and 'EXCLUDE_SELECTED' in helper,
    'whole-app package scope disclosed': 'Выбор действует на весь пакет приложения' in activity,
    'Android VPN visibility limitation disclosed': 'не скрывает и не подменяет системные API VPN' in activity and 'Системное состояние VPN Android не скрывается' in activity,
    'no per-domain claim for package rules': 'не к отдельным доменам или соединениям' in activity and 'не маршрутизация по доменам' in activity,
    'policy applied before AWG connect': 'AwgAppSplitRouting.apply(config' in activity,
    'original imported config remains saved': 'SavedAmneziaConfigStore.save(applicationContext, config, displayName)' in activity,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(('PASS' if ok else 'FAIL') + ': ' + name)
if failed:
    raise SystemExit(1)
