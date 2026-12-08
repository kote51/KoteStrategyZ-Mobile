#!/usr/bin/env bash
set -euo pipefail

# Build the GPL-3.0 ByeDPIAndroid engine as the first real Android transport layer.
# We keep upstream source and submodules intact, changing only app identity/version.
ENGINE_DIR="${ENGINE_DIR:-engine/ByeDPIAndroid}"
ENGINE_REPO="https://github.com/dovecoteescapee/ByeDPIAndroid.git"
ENGINE_REF="${ENGINE_REF:-v1.2.0}"

mkdir -p "$(dirname "$ENGINE_DIR")"
if [[ ! -d "$ENGINE_DIR/.git" ]]; then
  git clone --depth 1 --branch "$ENGINE_REF" --recurse-submodules "$ENGINE_REPO" "$ENGINE_DIR"
else
  git -C "$ENGINE_DIR" fetch --tags --depth 1 origin "$ENGINE_REF"
  git -C "$ENGINE_DIR" checkout --detach "$ENGINE_REF"
  git -C "$ENGINE_DIR" submodule update --init --recursive
fi

python3 - "$ENGINE_DIR" <<'PY'
from pathlib import Path
import re, sys
root = Path(sys.argv[1])
gradle = root / 'app/build.gradle.kts'
s = gradle.read_text(encoding='utf-8')
s, n = re.subn(r'applicationId\s*=\s*"[^"]+"', 'applicationId = "com.kotestrategyz.mobile"', s, count=1)
if n != 1:
    raise SystemExit('Could not safely patch applicationId in upstream app/build.gradle.kts')
s, n = re.subn(r'versionCode\s*=\s*\d+', 'versionCode = 40', s, count=1)
if n != 1:
    raise SystemExit('Could not safely patch versionCode')
s, n = re.subn(r'versionName\s*=\s*"[^"]+"', 'versionName = "0.4.0-engine-alpha"', s, count=1)
if n != 1:
    raise SystemExit('Could not safely patch versionName')
gradle.write_text(s, encoding='utf-8')

strings = root / 'app/src/main/res/values/strings.xml'
s = strings.read_text(encoding='utf-8')
s, n = re.subn(r'(<string\s+name="app_name">)[^<]*(</string>)', r'\1KoteStrategyZ Mobile\2', s, count=1)
if n != 1:
    raise SystemExit('Could not safely patch app_name')
s, n = re.subn(r'(<string\s+name="notification_title">)[^<]*(</string>)', r'\1KoteStrategyZ Mobile\2', s, count=1)
if n != 1:
    raise SystemExit('Could not safely patch notification_title')
strings.write_text(s, encoding='utf-8')
PY

# Keep exact upstream license and provenance next to the build output.
cp "$ENGINE_DIR/LICENSE" "$ENGINE_DIR/LICENSE.UPSTREAM-GPL-3.0"
cat > "$ENGINE_DIR/KOTESTRATEGYZ-ENGINE-NOTICE.txt" <<'NOTICE'
KoteStrategyZ Mobile 0.4.0-engine-alpha uses ByeDPIAndroid by dovecoteescapee.
Upstream project: https://github.com/dovecoteescapee/ByeDPIAndroid
Upstream license: GNU General Public License v3.0 (GPL-3.0).
The upstream project includes ByeDPI and hev-socks5-tunnel submodules; their
license notices are retained in the checked-out source tree. This build changes
applicationId, app label, notification title, and app version only. No claim is
made that this alpha provides per-service YouTube/Discord/Telegram profiles.
Corresponding source and submodules must accompany distribution of binaries.
NOTICE
