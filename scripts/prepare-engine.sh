#!/usr/bin/env bash
set -euo pipefail

ENGINE_DIR="\${ENGINE_DIR:-engine/ByeDPIAndroid}"
ENGINE_REPO="https://github.com/dovecoteescapee/ByeDPIAndroid.git"
ENGINE_REF="\${ENGINE_REF:-v1.2.0}"
CORE_SRC="core/src/main/kotlin/com/kotestrategyz/core"
APP_CORE="\${ENGINE_DIR}/app/src/main/java/com/kotestrategyz/core"

mkdir -p "$(dirname "$ENGINE_DIR")"
if [[ ! -d "$ENGINE_DIR/.git" ]]; then
  git clone --depth 1 --branch "$ENGINE_REF" --recurse-submodules "$ENGINE_REPO" "$ENGINE_DIR"
else
  git -C "$ENGINE_DIR" fetch --tags --depth 1 origin "$ENGINE_REF"
  git -C "$ENGINE_DIR" checkout --detach "$ENGINE_REF"
  git -C "$ENGINE_DIR" submodule update --init --recursive
fi

test -d "$CORE_SRC" || { echo "Portable core source not found: $CORE_SRC" >&2; exit 1; }
mkdir -p "$APP_CORE"
cp "$CORE_SRC"/*.kt "$APP_CORE/"

python3 - "$ENGINE_DIR" <<'PY'
from pathlib import Path
import re, sys
root = Path(sys.argv[1])
gradle = root / 'app/build.gradle.kts'
s = gradle.read_text(encoding='utf-8')
patches = [
    (r'applicationId\s*=\s*"[^"]+"', 'applicationId = "com.kotestrategyz.mobile"', 'applicationId'),
    (r'minSdk\s*=\s*\d+', 'minSdk = 21', 'minSdk'),
    (r'versionCode\s*=\s*\d+', 'versionCode = 50', 'versionCode'),
    (r'versionName\s*=\s*"[^"]+"', 'versionName = "0.5.0-core-alpha"', 'versionName'),
]
for pattern, replacement, label in patches:
    s, n = re.subn(pattern, replacement, s, count=1)
    if n != 1:
        raise SystemExit(f'Could not safely patch {label} in upstream app/build.gradle.kts')
gradle.write_text(s, encoding='utf-8')

strings = root / 'app/src/main/res/values/strings.xml'
s = strings.read_text(encoding='utf-8')
for key in ('app_name', 'notification_title'):
    pattern = rf'(<string\s+name="{key}">)[^<]*(</string>)'
    s, n = re.subn(pattern, r'\1KoteStrategyZ Mobile\2', s, count=1)
    if n != 1:
        raise SystemExit(f'Could not safely patch {key}')
strings.write_text(s, encoding='utf-8')

if not re.search(r'minSdk\s*=\s*21', gradle.read_text(encoding='utf-8')):
    raise SystemExit('Android minSdk is not API 21')
PY

cp "$ENGINE_DIR/LICENSE" "$ENGINE_DIR/LICENSE.UPSTREAM-GPL-3.0"
cat > "$ENGINE_DIR/KOTESTRATEGYZ-ENGINE-NOTICE.txt" <<'NOTICE'
KoteStrategyZ Mobile 0.5.0-core-alpha uses ByeDPIAndroid by dovecoteescapee.
Upstream project: https://github.com/dovecoteescapee/ByeDPIAndroid
Upstream license: GNU General Public License v3.0 (GPL-3.0).
The upstream project includes ByeDPI and hev-socks5-tunnel submodules; their
license notices are retained in the checked-out source tree. This build changes
applicationId, app label, notification title and app version, and embeds the
project-owned portable Kotlin strategy-policy core. The core is compiled into
the Android app but per-service packet classification, independent live
transport policies and service-specific probes are not yet integrated.
Corresponding source and submodules must accompany distribution of binaries.
NOTICE
