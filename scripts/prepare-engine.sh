#!/usr/bin/env bash
set -euo pipefail

ENGINE_DIR="${ENGINE_DIR:-engine/ByeDPIAndroid}"
ENGINE_REPO="https://github.com/dovecoteescapee/ByeDPIAndroid.git"
ENGINE_REF="${ENGINE_REF:-v1.2.0}"
CORE_SRC="core/src/main/kotlin/com/kotestrategyz/core"
CATALOG_SRC="strategy-catalog/bye-bye-dpi-proxytest.list"
APP_CORE="${ENGINE_DIR}/app/src/main/java/com/kotestrategyz/core"

mkdir -p "$(dirname "$ENGINE_DIR")"
if [[ ! -d "$ENGINE_DIR/.git" ]]; then
  git clone --depth 1 --branch "$ENGINE_REF" --recurse-submodules "$ENGINE_REPO" "$ENGINE_DIR"
else
  git -C "$ENGINE_DIR" fetch --tags --depth 1 origin "$ENGINE_REF"
  git -C "$ENGINE_DIR" checkout --detach "$ENGINE_REF"
  git -C "$ENGINE_DIR" submodule update --init --recursive
fi

# Official AmneziaWG 3.1 Android userspace engine (Apache-2.0), pinned to a release tag.
AWG_REF="v3.1.20260814"
AWG_SOURCE="${ENGINE_DIR}/awg-upstream"
if [[ ! -d "$AWG_SOURCE/.git" ]]; then
  git clone --depth 1 --branch "$AWG_REF" --recurse-submodules https://github.com/amnezia-vpn/amneziawg-android.git "$AWG_SOURCE"
else
  git -C "$AWG_SOURCE" fetch --tags --depth 1 origin "$AWG_REF"
  git -C "$AWG_SOURCE" checkout --detach "$AWG_REF"
  git -C "$AWG_SOURCE" submodule update --init --recursive
fi
rm -rf "$ENGINE_DIR/awg-tunnel"
cp -R "$AWG_SOURCE/tunnel" "$ENGINE_DIR/awg-tunnel"

# Build against a pinned local copy of amneziawg-go so the packet-boundary
# observer is compiled into the existing AWG TUN loop, not a second VPN.
AWG_GO_SOURCE="$ENGINE_DIR/awg-tunnel/tools/libwg-go/amneziawg-go"
if [[ ! -d "$AWG_GO_SOURCE/.git" ]]; then
  git clone --depth 1 --branch "$AWG_REF" https://github.com/amnezia-vpn/amneziawg-go.git "$AWG_GO_SOURCE"
else
  git -C "$AWG_GO_SOURCE" fetch --tags --depth 1 origin "$AWG_REF"
  git -C "$AWG_GO_SOURCE" checkout --detach "$AWG_REF"
fi
python3 scripts/patch-awg-tun-inspector.py "$AWG_GO_SOURCE"

# AGP's per-library D8 transform cannot emit the global synthetic required
# to desugar Java records. AWG uses one record only for an internal stats DTO;
# replace it with an equivalent immutable class before compiling the library.
python3 - "$ENGINE_DIR/awg-tunnel/src/main/java/org/amnezia/awg/backend/Statistics.java" <<'PY_AWG_RECORD'
from pathlib import Path
import sys
p = Path(sys.argv[1])
s = p.read_text(encoding="utf-8")
old = "    public record PeerStats(long rxBytes, long txBytes, long latestHandshakeEpochMillis) { }"
new = """    public static final class PeerStats {
        public final long rxBytes;
        public final long txBytes;
        public final long latestHandshakeEpochMillis;

        public PeerStats(long rxBytes, long txBytes, long latestHandshakeEpochMillis) {
            this.rxBytes = rxBytes;
            this.txBytes = txBytes;
            this.latestHandshakeEpochMillis = latestHandshakeEpochMillis;
        }
    }"""
if old not in s:
    raise SystemExit("Expected AmneziaWG PeerStats record not found; refusing unsafe patch")
p.write_text(s.replace(old, new, 1), encoding="utf-8")
PY_AWG_RECORD
cat > "$ENGINE_DIR/awg-tunnel/build.gradle.kts" <<'AWG_GRADLE'
plugins {
    id("com.android.library")
}

android {
    namespace = "org.amnezia.awg.tunnel"
    compileSdk = 34
    ndkVersion = "26.1.10909125"
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    externalNativeBuild {
        cmake {
            path = file("tools/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    buildTypes {
        all {
            externalNativeBuild {
                cmake {
                    targets("libwg-go.so", "libwg.so", "libwg-quick.so")
                    arguments("-DGRADLE_USER_HOME=${project.gradle.gradleUserHomeDir}")
                    arguments("-DANDROID_PACKAGE_NAME=com.kotestrategyz.mobile")
                }
            }
        }
    }
}
dependencies {
    implementation("androidx.annotation:annotation:1.7.1")
    implementation("androidx.collection:collection:1.4.0")
    compileOnly("com.google.code.findbugs:jsr305:3.0.2")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
}
AWG_GRADLE

test -d "$CORE_SRC" || { echo "Portable core source not found: $CORE_SRC" >&2; exit 1; }
mkdir -p "$APP_CORE"
cp "$CORE_SRC"/*.kt "$APP_CORE/"

ANDROID_ADAPTER_SRC="android-adapter/src/main/kotlin/com/kotestrategyz/android"
ANDROID_ADAPTER_DST="$ENGINE_DIR/app/src/main/java/com/kotestrategyz/android"
test -d "$ANDROID_ADAPTER_SRC" || { echo "Android adapter source not found: $ANDROID_ADAPTER_SRC" >&2; exit 1; }
mkdir -p "$ANDROID_ADAPTER_DST"
cp "$ANDROID_ADAPTER_SRC"/*.kt "$ANDROID_ADAPTER_DST/"
python3 scripts/prepare-native-routing.py "$ENGINE_DIR"
CATALOG_DST="$ENGINE_DIR/app/src/main/assets/ksz-bye-bye-dpi-strategies.list"
test -s "$CATALOG_SRC" || { echo "Strategy catalog missing: $CATALOG_SRC" >&2; exit 1; }
mkdir -p "$(dirname "$CATALOG_DST")"
cp "$CATALOG_SRC" "$CATALOG_DST"

python3 - "$ENGINE_DIR" <<'PY'
from pathlib import Path
import re, sys
root = Path(sys.argv[1])
gradle = root / 'app/build.gradle.kts'
s = gradle.read_text(encoding='utf-8')
patches = [
    (r'applicationId\s*=\s*"[^"]+"', 'applicationId = "com.kotestrategyz.mobile"', 'applicationId'),
    (r'minSdk\s*=\s*\d+', 'minSdk = 24', 'minSdk'),
    (r'versionCode\s*=\s*\d+', f'versionCode = {int(__import__("os").environ.get("KSZ_VERSION_CODE", "53"))}', 'versionCode'),
    (r'versionName\s*=\s*"[^"]+"', f'versionName = "{__import__("os").environ.get("KSZ_VERSION_NAME", "0.7.1-ksz-alpha")}"', 'versionName'),
]
for pattern, replacement, label in patches:
    s, n = re.subn(pattern, replacement, s, count=1)
    if n != 1:
        raise SystemExit(f'Could not safely patch {label} in upstream app/build.gradle.kts')
# A stable release key is supplied only by GitHub Actions secrets. Never commit it.
signing = """
    signingConfigs {
        create("kszRelease") {
            storeFile = file(System.getenv("KSZ_STORE_FILE") ?: "ksz-release.jks")
            storePassword = System.getenv("KSZ_STORE_PASSWORD") ?: ""
            keyAlias = System.getenv("KSZ_KEY_ALIAS") ?: ""
            keyPassword = System.getenv("KSZ_KEY_PASSWORD") ?: ""
        }
    }
"""
if 'signingConfigs {' not in s:
    s = s.replace('android {', 'android {', 1)
    s = s.replace('    buildTypes {', signing + '\n    buildTypes {', 1)
release_marker = '        release {\n            buildConfigField'
if release_marker not in s: raise SystemExit("release block not found")
s=s.replace(release_marker, '        release {\n            signingConfig = signingConfigs.getByName("kszRelease")\n            buildConfigField', 1)
# Allow CI to generate universal or per-ABI APKs without editing generated files.
abi_lines = [
    '            abiFilters.add("armeabi-v7a")',
    '            abiFilters.add("arm64-v8a")',
    '            abiFilters.add("x86")',
    '            abiFilters.add("x86_64")',
]
if any(s.count(line) != 1 for line in abi_lines):
    raise SystemExit("Expected upstream ABI filter set changed; refusing unsafe patch")
s = s.replace(abi_lines[0], '            abiFilters.addAll((System.getenv("KSZ_ABI_FILTERS") ?: "armeabi-v7a,arm64-v8a,x86,x86_64").split(",").map { it.trim() }.filter { it.isNotEmpty() })', 1)
for line in abi_lines[1:]:
    s = s.replace(line + "\n", "", 1)
gradle.write_text(s, encoding='utf-8')

root_build = root / 'build.gradle.kts'
rb = root_build.read_text(encoding='utf-8')
# AGP 8.3 D8 cannot handle Record-desugaring global synthetics in current AWG.
# Upgrade both Android plugins; keep application/library versions aligned.
rb, app_n = re.subn(
    r'(id\("com\.android\.application"\)\s*version\s*")[^"]+',
    r'\g<1>8.13.0', rb, count=1
)
if app_n != 1:
    raise SystemExit("Could not upgrade Android application plugin to AGP 8.13.0")
rb, lib_n = re.subn(
    r'id\("com\.android\.library"\)\s*version\s*"[^"]+"\s*apply false',
    'id("com.android.library") version "8.13.0" apply false', rb, count=1
)
if lib_n == 0:
    rb, inserted = re.subn(
        r'(id\("com\.android\.application"\)\s*version\s*"8\.13\.0"\s*apply false)',
        r'\1\n    id("com.android.library") version "8.13.0" apply false',
        rb, count=1
    )
    if inserted != 1:
        raise SystemExit("Could not declare Android library plugin AGP 8.13.0")
root_build.write_text(rb, encoding='utf-8')

wrapper = root / 'gradle/wrapper/gradle-wrapper.properties'
wp = wrapper.read_text(encoding='utf-8')
wp, n = re.subn(r'gradle-[0-9.]+-(?:bin|all)\.zip',
                'gradle-8.13-bin.zip', wp, count=1)
if n != 1:
    raise SystemExit('Could not upgrade Gradle wrapper to 8.13 for AGP 8.13.0')
wrapper.write_text(wp, encoding='utf-8')

settings = root / 'settings.gradle.kts'
ss = settings.read_text(encoding='utf-8')
if 'include(":awg-tunnel")' not in ss:
    ss += '\ninclude(":awg-tunnel")\nproject(":awg-tunnel").projectDir = file("awg-tunnel")\n'
settings.write_text(ss, encoding='utf-8')

app_gradle = root / 'app/build.gradle.kts'
ag = app_gradle.read_text(encoding='utf-8')
# Enable core-library desugaring in the app as required by the AWG AAR.
if 'isCoreLibraryDesugaringEnabled = true' not in ag:
    ag, n = re.subn(
        r'(compileOptions\s*\{[^}]*)(\})',
        r'\1        isCoreLibraryDesugaringEnabled = true\n    \2',
        ag, count=1, flags=re.S
    )
    if n != 1:
        raise SystemExit("Could not enable core library desugaring in app module")
if 'coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")' not in ag:
    ag = ag.replace('dependencies {', 'dependencies {\n    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")', 1)
# Keep the AWG module on its upstream Java 17 configuration; no desugaring shim.
if 'implementation(project(":awg-tunnel"))' not in ag:
    ag = ag.replace('dependencies {', 'dependencies {\n    implementation(project(":awg-tunnel"))', 1)
if 'com.google.code.gson:gson:2.11.0' not in ag:
    ag = ag.replace('dependencies {', 'dependencies {\n    implementation("com.google.code.gson:gson:2.11.0")', 1)
if 'com.google.code.findbugs:jsr305:3.0.2' not in ag:
    ag = ag.replace('dependencies {', 'dependencies {\n    implementation("com.google.code.findbugs:jsr305:3.0.2")', 1)
# Enable R8 code shrinking and resource shrinking for release APKs.
if "isMinifyEnabled = false" in ag:
    ag = ag.replace("isMinifyEnabled = false", "isMinifyEnabled = true", 1)
elif "isMinifyEnabled = true" not in ag:
    raise SystemExit("Release minification setting not found; refusing unsafe R8 configuration")
if "isShrinkResources = true" not in ag:
    marker = "            isMinifyEnabled = true"
    if marker not in ag:
        raise SystemExit("Could not locate release minification marker")
    ag = ag.replace(marker, marker + "\n            isShrinkResources = true", 1)
app_gradle.write_text(ag, encoding='utf-8')

def patch_once(relative_path, replacements):
    target = root / relative_path
    source = target.read_text(encoding='utf-8')
    for old, new, label in replacements:
        if old not in source:
            raise SystemExit(f'Could not safely patch {label} in {relative_path}')
        source = source.replace(old, new, 1)
    target.write_text(source, encoding='utf-8')

# Extend the pinned ByeDPI native resolver with explicit IPv4 / IPv6 / auto modes.
patch_once('app/src/main/cpp/byedpi/params.h', [
    ('    char ipv6;\n', '    int ip_family; /* 0=auto, 4=IPv4 only, 6=IPv6 only */\n', 'native IP family field'),
])
patch_once('app/src/main/cpp/utils.c', [
    ("                params.ipv6 = 0;", "                params.ip_family = 4;", 'application IP family option'),
    ("        params.ipv6 = 0;", "        if (params.ip_family == 0) params.ip_family = 4;", 'application IP family bind fallback'),
])
patch_once('app/src/main/cpp/byedpi/main.c', [
    ('    .ipv6 = 1,\n', '    .ip_family = 0,\n', 'native IP family default'),
    ('    {"no-ipv6",       0, 0, \'X\'},\n', '    {"no-ipv6",       0, 0, \'X\'},\n    {"ipv6-only",     0, 0, \'6\'},\n', 'IPv6-only option'),
    ("        case 'X':\n            params.ipv6 = 0;\n            break;", "        case 'X':\n            params.ip_family = 4;\n            break;\n        case '6':\n            params.ip_family = 6;\n            break;", 'IP family command line options'),
    ('    if (params.baddr.sin6_family != AF_INET6) {\n        params.ipv6 = 0;\n    }', '    if (params.ip_family == 0 && params.baddr.sin6_family != AF_INET6) {\n        params.ip_family = 4;\n    }', 'native family default bind handling'),
])
patch_once('app/src/main/cpp/byedpi/proxy.c', [
    ('    hints.ai_family = params.ipv6 ? AF_UNSPEC : AF_INET;', '    hints.ai_family = params.ip_family == 4 ? AF_INET : (params.ip_family == 6 ? AF_INET6 : AF_UNSPEC);', 'resolver address family'),
    ('        case S_ATP_I4:\n            addr->in.sin_family = AF_INET;', '        case S_ATP_I4:\n            if (params.ip_family == 6) return -S_ER_ATP;\n            addr->in.sin_family = AF_INET;', 'IPv4 literal policy'),
    ('            if (!params.ipv6)\n                return -S_ER_ATP;', '            if (params.ip_family == 4)\n                return -S_ER_ATP;', 'IPv6 literal policy'),
])
patch_once('app/src/main/cpp/native-lib.c', [
    ('        jint fake_offset) {', '        jint fake_offset,\n        jint ip_family) {', 'JNI IP family parameter'),
    ('    params.tfo = tfo;\n', '    params.tfo = tfo;\n    params.ip_family = ip_family;\n', 'JNI IP family assignment'),
])

# Preserve distinct native creation failures across JNI. The Kotlin wrapper
# must not collapse parse and listen failures into the same generic -1.
patch_once('app/src/main/cpp/native-lib.c', [
    ('#include <string.h>', '#include <string.h>\n#include <errno.h>', 'native errno diagnostics include'),
    ('    int argc = (*env)->GetArrayLength(env, args);',
     '    int argc = (*env)->GetArrayLength(env, args);\n    LOG(LOG_S, "KSZ native create begin argc=%d", argc);',
     'native command argument count diagnostic'),
    ('    int res = parse_args(argc, argv);\n    if (res < 0) {\n        uniperror("parse_args");',
     '    int res = parse_args(argc, argv);\n    if (res < 0) {\n        LOG(LOG_E, "KSZ native parse_args failed result=%d errno=%d", res, errno);\n        uniperror("parse_args");',
     'native argument parser diagnostic'),
    ('    int fd = listen_socket((struct sockaddr_ina *)&params.laddr);\n    if (fd < 0) {\n        uniperror("listen_socket");',
     '    int fd = listen_socket((struct sockaddr_ina *)&params.laddr);\n    if (fd < 0) {\n        LOG(LOG_E, "KSZ native listen_socket failed errno=%d", errno);\n        uniperror("listen_socket");',
     'native listener diagnostic'),
    ('    LOG(LOG_S, "listen_socket, fd: %d", fd);',
     '    LOG(LOG_S, "KSZ native listener ready fd=%d", fd);',
     'native listener ready diagnostic'),
    ('    if (event_loop(fd) < 0) {\n        uniperror("event_loop");\n        return get_e();\n    }',
     '    int loop_result = event_loop(fd);\n    if (loop_result < 0) {\n        int native_error = get_e();\n        LOG(LOG_E, "KSZ native event_loop failed result=%d error=%d errno=%d", loop_result, native_error, errno);\n        uniperror("event_loop");\n        return native_error;\n    }\n    LOG(LOG_S, "KSZ native event_loop exited normally");',
     'native event loop diagnostic'),
])
patch_once('app/src/main/cpp/native-lib.c', [
    ('    int res = parse_args(argc, argv);\n    if (res < 0) {\n        LOG(LOG_E, "KSZ native parse_args failed result=%d errno=%d", res, errno);\n        uniperror("parse_args");\n        return -1;\n    }\n\n    int fd = listen_socket((struct sockaddr_ina *)&params.laddr);\n    if (fd < 0) {\n        LOG(LOG_E, "KSZ native listen_socket failed errno=%d", errno);\n        uniperror("listen_socket");\n        return -1;\n    }',
     '    int res = parse_args(argc, argv);\n    if (res < 0) {\n        LOG(LOG_E, "KSZ native parse_args failed result=%d errno=%d", res, errno);\n        uniperror("parse_args");\n        return -1001; /* KSZ: command-line parsing failed */\n    }\n\n    int fd = listen_socket((struct sockaddr_ina *)&params.laddr);\n    if (fd < 0) {\n        LOG(LOG_E, "KSZ native listen_socket failed errno=%d", errno);\n        uniperror("listen_socket");\n        return -1002; /* KSZ: listener creation/bind failed */\n    }',
     'distinct JNI command-line parse and listener errors'),
])

# Carry the selected family through both the UI-preferences and custom-command paths.
proxy_preferences = 'app/src/main/java/io/github/dovecoteescapee/byedpi/core/ByeDpiProxyPreferences.kt'
patch_once(proxy_preferences, [
    ('    constructor(cmd: String) : this(cmdToArgs(cmd))', '    constructor(cmd: String) : this(cmdToArgs(cmd, 0))', 'custom command default IP family'),
    ('    constructor(preferences: SharedPreferences) : this(\n        preferences.getStringNotNull(\n            "byedpi_cmd_args",\n            ""\n        )\n    )', '    constructor(preferences: SharedPreferences) : this(\n        cmdToArgs(\n            preferences.getStringNotNull("byedpi_cmd_args", ""),\n            when (preferences.getString("ksz_auto_ip_family", "auto")) { "ipv4" -> 4; "ipv6" -> 6; else -> 0 }\n        )\n    )', 'custom command IP family'),
    ('        private fun cmdToArgs(cmd: String): Array<String> {\n            val firstArgIndex = cmd.indexOf("-")\n            val argsStr = (if (firstArgIndex > 0) cmd.substring(firstArgIndex) else cmd).trim()\n            return arrayOf("ciadpi") + shellSplit(argsStr)\n        }', '        private fun cmdToArgs(cmd: String, ipFamily: Int): Array<String> {\n            val firstArgIndex = cmd.indexOf("-")\n            val argsStr = (if (firstArgIndex > 0) cmd.substring(firstArgIndex) else cmd).trim()\n            val args = shellSplit(argsStr).toMutableList()\n            if (ipFamily != 0) {\n                args.removeAll { it == "--no-ipv6" || it == "--ipv6-only" }\n                args += if (ipFamily == 6) "--ipv6-only" else "--no-ipv6"\n            }\n            return arrayOf("ciadpi") + args\n        }', 'custom command family override'),
    ('    byedpiFakeOffset: Int? = null,\n) : ByeDpiProxyPreferences {', '    byedpiFakeOffset: Int? = null,\n    ipFamily: Int? = null,\n) : ByeDpiProxyPreferences {', 'UI preferences IP family argument'),
    ('    val fakeOffset: Int = byedpiFakeOffset ?: 0\n', '    val fakeOffset: Int = byedpiFakeOffset ?: 0\n    val ipFamily: Int = ipFamily ?: 0\n', 'UI preferences IP family value'),
    ('        byedpiFakeOffset = preferences.getString("byedpi_fake_offset", null)?.toIntOrNull(),\n', '        byedpiFakeOffset = preferences.getString("byedpi_fake_offset", null)?.toIntOrNull(),\n        ipFamily = when (preferences.getString("ksz_auto_ip_family", "auto")) { "ipv4" -> 4; "ipv6" -> 6; else -> 0 },\n', 'UI preferences IP family mapping'),
])
patch_once('app/src/main/java/io/github/dovecoteescapee/byedpi/core/ByeDpiProxy.kt', [
    ('                fakeOffset = preferences.fakeOffset,\n', '                fakeOffset = preferences.fakeOffset,\n                ipFamily = preferences.ipFamily,\n', 'JNI call IP family argument'),
    ('        fakeOffset: Int,\n    ): Int', '        fakeOffset: Int,\n        ipFamily: Int,\n    ): Int', 'JNI declaration IP family argument'),
])

patch_once('app/src/main/java/io/github/dovecoteescapee/byedpi/core/ByeDpiProxy.kt', [
    ('        if (fd < 0) {\n            return -1 // TODO: should be error code\n        }',
     '        if (fd < 0) {\n            return fd // Preserve native parse/listener failure codes for diagnostics.\n        }',
     'preserve native socket creation failure code'),
])

strings = root / 'app/src/main/res/values/strings.xml'
s = strings.read_text(encoding='utf-8')
if '<string name="mtproto_proxy_button">' not in s:
    s = s.replace('</resources>', '    <string name="mtproto_proxy_button">Подключить Telegram через KSZ</string>\n</resources>')
if '<string name="awg_connect_button">' not in s:
    s = s.replace('</resources>', '    <string name="awg_connect_button">Импорт / подключить AmneziaWG</string>\n</resources>')
for key, value in {
    'app_name': 'KSZ',
    'notification_title': 'KSZ',
    'vpn_connect': 'Включить защиту',
    'vpn_disconnect': 'Отключить защиту',
    'vpn_connected': 'Защита активна',
    'vpn_disconnected': 'Защита отключена',
    'proxy_up': 'Локальный прокси запущен',
    'proxy_down': 'Локальный прокси остановлен',
    'proxy_start': 'Запустить прокси',
    'proxy_stop': 'Остановить прокси',
    'settings': 'Настройки',
    'title_settings': 'Настройки KSZ',
    'save_logs': 'Сохранить журнал',
    'source_code_link': 'Исходный код и лицензии',
    'mtproto_proxy_button': 'Подключить Telegram через KSZ',
    'byedpi_readme_link': 'О движке и принципе работы',
    'vpn_channel_name': 'Состояние KSZ',
    'proxy_channel_name': 'Локальный прокси KSZ',
    'vpn_notification_content': 'Сетевой профиль активен',
    'proxy_notification_content': 'Локальный прокси работает',
}.items():
    pattern = rf'(<string\s+name="{key}">)[^<]*(</string>)'
    s, n = re.subn(pattern, lambda m: m.group(1) + value + m.group(2), s, count=1)
    if n != 1:
        raise SystemExit(f'Could not safely patch string {key}')
if '<string name="app_description">' not in s:
    s = s.replace('</resources>', '    <string name="app_description">KSZ — форк ByeDPIAndroid by dovecoteescapee; авторство и лицензии компонентов указаны в документации.</string>\n</resources>')
strings.write_text(s, encoding='utf-8')

# Independent KoteStrategyZ visual identity. IDs used by MainActivity are preserved.
(root / 'app/src/main/res/values/colors.xml').write_text("""<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="black">#FF050A14</color>
    <color name="white">#FFFFFFFF</color>
    <color name="kote_navy">#07111F</color>
    <color name="kote_panel">#101E31</color>
    <color name="kote_cyan">#32D8F4</color>
    <color name="kote_amber">#FFB547</color>
    <color name="kote_muted">#9FB2C8</color>
</resources>
""", encoding='utf-8')

(root / 'app/src/main/res/values/themes.xml').write_text("""<resources>
    <style name="Theme.ByeDPI" parent="Theme.MaterialComponents.DayNight.DarkActionBar">
        <item name="colorPrimary">#10233A</item>
        <item name="colorPrimaryVariant">#07111F</item>
        <item name="colorOnPrimary">#FFFFFFFF</item>
        <item name="colorSecondary">#32D8F4</item>
        <item name="colorSecondaryVariant">#159BB8</item>
        <item name="colorOnSecondary">#07111F</item>
        <item name="android:statusBarColor">#050A14</item>
        <item name="android:navigationBarColor">#050A14</item>
        <item name="android:windowLightStatusBar">false</item>
        <item name="android:windowBackground">#07111F</item>
    </style>
</resources>
""", encoding='utf-8')

(root / 'app/src/main/res/layout/activity_main.xml').write_text("""<?xml version="1.0" encoding="utf-8"?>
<androidx.constraintlayout.widget.ConstraintLayout xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    xmlns:tools="http://schemas.android.com/tools"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="#07111F"
    android:paddingStart="24dp"
    android:paddingEnd="24dp"
    tools:context=".activities.MainActivity">

    <TextView
        android:id="@+id/brand_kicker"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginTop="34dp"
        android:letterSpacing="0.18"
        android:text="KSZ / NETWORK LAB"
        android:textColor="#32D8F4"
        android:textSize="11sp"
        android:textStyle="bold"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toTopOf="parent" />

    <TextView
        android:id="@+id/brand_title"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginTop="8dp"
        android:text="KSZ"
        android:textColor="#FFFFFFFF"
        android:textSize="28sp"
        android:textStyle="bold"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toBottomOf="@id/brand_kicker" />

    <TextView
        android:id="@+id/brand_subtitle"
        android:layout_width="0dp"
        android:layout_height="wrap_content"
        android:layout_marginTop="5dp"
        android:text="Управление сетевыми стратегиями"
        android:textColor="#9FB2C8"
        android:textSize="14sp"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toBottomOf="@id/brand_title" />

    <com.google.android.material.card.MaterialCardView
        android:id="@+id/status_panel"
        android:layout_width="0dp"
        android:layout_height="wrap_content"
        android:layout_marginTop="36dp"
        app:cardBackgroundColor="#101E31"
        app:cardCornerRadius="24dp"
        app:cardElevation="0dp"
        app:strokeColor="#24415A"
        app:strokeWidth="1dp"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toBottomOf="@id/brand_subtitle">

        <androidx.constraintlayout.widget.ConstraintLayout
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:padding="22dp">

            <TextView
                android:id="@+id/status_caption"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:text="СОСТОЯНИЕ СИСТЕМЫ"
                android:textColor="#9FB2C8"
                android:textSize="11sp"
                android:textStyle="bold"
                app:layout_constraintStart_toStartOf="parent"
                app:layout_constraintTop_toTopOf="parent" />

            <com.google.android.material.button.MaterialButton
                android:id="@+id/status_button"
                android:layout_width="0dp"
                android:layout_height="58dp"
                android:layout_marginTop="22dp"
                android:textAllCaps="false"
                android:text="Включить защиту"
                android:textColor="#07111F"
                android:textSize="16sp"
                android:textStyle="bold"
                app:backgroundTint="#32D8F4"
                app:cornerRadius="16dp"
                app:layout_constraintEnd_toEndOf="parent"
                app:layout_constraintStart_toStartOf="parent"
                app:layout_constraintTop_toBottomOf="@id/status_caption"
                tools:ignore="HardcodedText" />

            <TextView
                android:id="@+id/status_text"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginTop="18dp"
                android:text="Защита отключена"
                android:textColor="#FFFFFFFF"
                android:textSize="17sp"
                android:textStyle="bold"
                app:layout_constraintEnd_toEndOf="parent"
                app:layout_constraintStart_toStartOf="parent"
                app:layout_constraintTop_toBottomOf="@id/status_button"
                tools:text="@string/vpn_disconnected" />

            <TextView
                android:id="@+id/connection_hint"
                android:layout_width="0dp"
                android:layout_height="wrap_content"
                android:layout_marginTop="7dp"
                android:gravity="center"
                android:text="Локальный режим · без удалённого VPN-сервера"
                android:textColor="#9FB2C8"
                android:textSize="12sp"
                app:layout_constraintEnd_toEndOf="parent"
                app:layout_constraintStart_toStartOf="parent"
                app:layout_constraintTop_toBottomOf="@id/status_text" />
        </androidx.constraintlayout.widget.ConstraintLayout>
    </com.google.android.material.card.MaterialCardView>

    <com.google.android.material.card.MaterialCardView
        android:id="@+id/endpoint_panel"
        android:layout_width="0dp"
        android:layout_height="wrap_content"
        android:layout_marginTop="16dp"
        app:cardBackgroundColor="#0C1929"
        app:cardCornerRadius="18dp"
        app:cardElevation="0dp"
        app:strokeColor="#1B344C"
        app:strokeWidth="1dp"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toBottomOf="@id/status_panel">

        <LinearLayout
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical"
            android:padding="18dp">

            <TextView
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:text="ЛОКАЛЬНЫЙ УЗЕЛ"
                android:textColor="#FFB547"
                android:textSize="10sp"
                android:textStyle="bold" />

            <TextView
                android:id="@+id/proxy_address"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginTop="8dp"
                android:text="127.0.0.1:1080"
                android:textColor="#FFFFFFFF"
                android:textSize="16sp"
                android:typeface="monospace"
                tools:text="127.0.0.1:1080" />
        </LinearLayout>
    </com.google.android.material.card.MaterialCardView>

    <com.google.android.material.button.MaterialButton
        android:id="@+id/mtproto_proxy_button"
        android:layout_width="0dp"
        android:layout_height="54dp"
        android:layout_marginTop="18dp"
        android:layout_marginBottom="16dp"
        android:text="@string/mtproto_proxy_button"
        android:textAllCaps="false"
        android:textColor="#07111F"
        android:textSize="14sp"
        android:textStyle="bold"
        app:backgroundTint="#FFB547"
        app:cornerRadius="16dp"
        app:layout_constraintTop_toBottomOf="@id/endpoint_panel"
        app:layout_constraintBottom_toTopOf="@id/awg_button"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintEnd_toEndOf="parent" />

    <com.google.android.material.button.MaterialButton
        android:id="@+id/awg_button"
        android:layout_width="0dp"
        android:layout_height="52dp"
        android:layout_marginBottom="16dp"
        android:text="@string/awg_connect_button"
        android:textAllCaps="false"
        android:textColor="#FFFFFFFF"
        android:textSize="14sp"
        android:textStyle="bold"
        app:backgroundTint="#24415A"
        app:cornerRadius="16dp"
        app:layout_constraintTop_toBottomOf="@id/mtproto_proxy_button"
        app:layout_constraintBottom_toTopOf="@id/footer_note"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintEnd_toEndOf="parent" />

    <TextView
        android:id="@+id/footer_note"
        android:layout_width="0dp"
        android:layout_height="wrap_content"
        android:layout_marginBottom="24dp"
        android:gravity="center"
        android:text="Форк ByeDPIAndroid · dovecoteescapee · GPL-3.0"
        android:textColor="#71869E"
        android:textSize="11sp"
        app:layout_constraintBottom_toBottomOf="parent"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toStartOf="parent" />

</androidx.constraintlayout.widget.ConstraintLayout>
""", encoding='utf-8')

(root / 'app/src/main/res/drawable/ic_kote_launcher.xml').write_text("""<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:fillColor="#07111F" android:pathData="M0,0h108v108h-108z" />
    <path android:fillColor="#10233A" android:pathData="M13,13h82v82h-82z" />
    <path android:fillColor="#32D8F4" android:pathData="M19,18L42,35L54,29L66,35L89,18L86,53L79,75L54,91L29,75L22,53z" />
    <path android:fillColor="#F4F7FC" android:pathData="M24,23L43,39L54,34L65,39L84,23L80,55L72,72L54,85L36,72L28,55z" />
    <path android:fillColor="#F2A0A9" android:pathData="M27,27L43,41L39,58L31,53zM81,27L65,41L69,58L77,53z" />
    <path android:fillColor="#07111F" android:pathData="M31,53Q41,43 50,54Q42,66 31,53zM77,53Q67,43 58,54Q66,66 77,53z" />
    <path android:fillColor="#32D8F4" android:pathData="M37,53Q42,49 46,54Q42,59 37,53zM71,53Q66,49 62,54Q66,59 71,53z" />
    <path android:fillColor="#FFB547" android:pathData="M50,66L58,66L54,72z" />
    <path android:fillColor="#07111F" android:pathData="M54,71L54,76M54,75Q47,81 42,75M54,75Q61,81 66,75" android:strokeColor="#07111F" android:strokeWidth="1.5" />
    <path android:fillColor="#32D8F4" android:pathData="M18,88Q54,100 90,88L88,92Q54,104 20,92z" />
</vector>
""", encoding='utf-8')

manifest = root / 'app/src/main/AndroidManifest.xml'
m = manifest.read_text(encoding='utf-8')
if 'android.permission.ACCESS_NETWORK_STATE' not in m:
    m = m.replace('    <uses-permission android:name="android.permission.INTERNET" />', '    <uses-permission android:name="android.permission.INTERNET" />\n    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />')
m = m.replace('android:icon="@mipmap/ic_launcher"', 'android:icon="@drawable/ic_kote_launcher"')
m = m.replace('android:roundIcon="@mipmap/ic_launcher_round"', 'android:roundIcon="@drawable/ic_kote_launcher"')
m = m.replace('android:label="@string/app_name"', 'android:label="@string/app_name" android:description="@string/app_description"')
if 'KSZStrategyTestService' not in m:
    m = m.replace('    </application>', '        <service android:name="com.kotestrategyz.android.KSZStrategyTestService" android:process=":ksz_strategy_test" android:exported="false" />\n    </application>')
# Keep each ByeDPI native engine in its own process because the upstream C
# parameters and event loop are process-global, not per Java object.
isolated_engines = [
    ('KSZYoutubeEngineService', ':ksz_youtube_engine'),
    ('KSZDiscordEngineService', ':ksz_discord_engine'),
    ('KSZTelegramEngineService', ':ksz_telegram_engine'),
    ('KSZInstagramEngineService', ':ksz_instagram_engine'),
    ('KSZTiktokEngineService', ':ksz_tiktok_engine'),
    ('KSZXEngineService', ':ksz_x_engine'),
    ('KSZFacebookEngineService', ':ksz_facebook_engine'),
    ('KSZWhatsappEngineService', ':ksz_whatsapp_engine'),
    ('KSZTwitchEngineService', ':ksz_twitch_engine'),
    ('KSZSpotifyEngineService', ':ksz_spotify_engine'),
    ('KSZRobloxEngineService', ':ksz_roblox_engine'),
    ('KSZOpenaiEngineService', ':ksz_openai_engine'),
    ('KSZGeminiEngineService', ':ksz_gemini_engine'),
    ('KSZClaudeEngineService', ':ksz_claude_engine'),
    ('KSZPerplexityEngineService', ':ksz_perplexity_engine'),
    ('KSZGrokEngineService', ':ksz_grok_engine'),
    ('KSZDeepseekEngineService', ':ksz_deepseek_engine'),
    ('KSZThreadsEngineService', ':ksz_threads_engine'),
    ('KSZLinkedinEngineService', ':ksz_linkedin_engine'),
    ('KSZRedditEngineService', ':ksz_reddit_engine'),
    ('KSZSnapchatEngineService', ':ksz_snapchat_engine'),
    ('KSZPinterestEngineService', ':ksz_pinterest_engine'),
    ('KSZSignalEngineService', ':ksz_signal_engine'),
    ('KSZViberEngineService', ':ksz_viber_engine'),
    ('KSZVimeoEngineService', ':ksz_vimeo_engine'),
]
for class_name, process_name in isolated_engines:
    if class_name not in m:
        service = (
            f'        <service android:name="com.kotestrategyz.android.{class_name}" '
            f'android:process="{process_name}" android:exported="false" '
            f'android:foregroundServiceType="specialUse">\\n'
            f'            <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" '
            f'android:value="KSZ isolated service proxy engine" />\\n'
            f'        </service>\\n'
        )
        m = m.replace('    </application>', service + '    </application>', 1)

if 'com.kotestrategyz.android.AmneziaWgActivity' not in m:
    m = m.replace('    </application>', '        <activity android:name="com.kotestrategyz.android.AmneziaWgActivity" android:exported="false" />\n    </application>')
manifest.write_text(m, encoding='utf-8')

vpn_service = root / 'app/src/main/java/io/github/dovecoteescapee/byedpi/services/ByeDpiVpnService.kt'
v = vpn_service.read_text(encoding='utf-8')
NL = chr(10)
v = v.replace(
    'import android.content.Intent' + NL,
    'import android.content.Context' + NL + 'import android.content.Intent' + NL + 'import android.net.ConnectivityManager' + NL
)
v = v.replace(
    'import io.github.dovecoteescapee.byedpi.R' + NL,
    'import com.kotestrategyz.android.KoteNetworkMonitor' + NL +
    'import com.kotestrategyz.android.NetworkDiagnostics' + NL +
    'import com.kotestrategyz.android.NetworkFamilyAutoProbe' + NL +
    'import com.kotestrategyz.android.AddressFamily' + NL + 'import io.github.dovecoteescapee.byedpi.R' + NL
)
v = v.replace(
    'import com.kotestrategyz.android.KoteNetworkMonitor' + NL,
    'import com.kotestrategyz.android.KoteNetworkMonitor' + NL +
    'import com.kotestrategyz.android.MtProtoProxyServer' + NL +
    'import com.kotestrategyz.android.MtProtoProxySettings' + NL + 'import com.kotestrategyz.android.MtProtoProxyHealthProbe' + NL + 'import com.kotestrategyz.android.MtProtoRelayProbeResult' + NL + 'import com.kotestrategyz.android.MtProtoSecretStore' + NL + 'import com.kotestrategyz.android.KszEventLog' + NL +
    'import com.kotestrategyz.android.KSZStrategyTestClient' + NL +
    'import com.kotestrategyz.android.Socks5ServiceProbe' + NL +
    'import com.kotestrategyz.core.SafeStrategyController' + NL +
    'import com.kotestrategyz.core.ServiceHealth' + NL +
    'import com.kotestrategyz.core.ServiceHealthPolicy' + NL +
    'import com.kotestrategyz.core.ServiceHealthState' + NL +
    'import com.kotestrategyz.core.ServiceId' + NL +
    'import com.kotestrategyz.core.IpFamilyAutoController' + NL +
    'import com.kotestrategyz.core.StrategyCatalog' + NL +
    'import com.kotestrategyz.core.StrategyProfile' + NL +
    'import com.kotestrategyz.core.StrategyTrialAction' + NL +
    'import androidx.core.content.edit' + NL +
    'import java.util.concurrent.ConcurrentHashMap' + NL +
    'import io.github.dovecoteescapee.byedpi.R' + NL
)
v = v.replace(
    'import kotlinx.coroutines.Job' + NL,
    'import kotlinx.coroutines.Job' + NL + 'import kotlinx.coroutines.cancelAndJoin' + NL + 'import kotlinx.coroutines.delay' + NL + 'import kotlinx.coroutines.withTimeout' + NL
)
v = v.replace(
    '    private val byeDpiProxy = ByeDpiProxy()' + NL,
    '    private val byeDpiProxy = ByeDpiProxy()' + NL + '    private var networkMonitor: KoteNetworkMonitor? = null' + NL + '    @Volatile private var mtProtoProxyServer: MtProtoProxyServer? = null' + NL + '    @Volatile private var mtProtoRecoveryJob: Job? = null' + NL
)
v = v.replace(
    '    private var networkMonitor: KoteNetworkMonitor? = null' + NL,
    '    private var networkMonitor: KoteNetworkMonitor? = null' + NL +
    '    private var serviceProbeJob: Job? = null' + NL +
    '    private val serviceHealthPolicy = ServiceHealthPolicy()' + NL +
    '    private var autoStrategyJob: Job? = null' + NL + '    private val lastAutoAttemptAt = ConcurrentHashMap<ServiceId, Long>()' + NL + '    private val lastRouteRestoreAt = ConcurrentHashMap<ServiceId, Long>()' + NL + '    private val serviceHealthStates = ConcurrentHashMap<ServiceId, ServiceHealthState>()' + NL + '    private lateinit var safeStrategyController: SafeStrategyController' + NL
)
old_create = '''    override fun onCreate() {
        super.onCreate()
        registerNotificationChannel(
'''
method = '''    private fun startServiceProbes() {
        if (serviceProbeJob != null) return
        serviceProbeJob = lifecycleScope.launch(Dispatchers.IO) {
            delay(10_000)
            val proxyPreferences = getPreferences()
            val proxyHost = proxyPreferences.getStringNotNull("byedpi_proxy_ip", "127.0.0.1")
            val proxyPort = proxyPreferences.getStringNotNull("byedpi_proxy_port", "1080")
                .toIntOrNull() ?: 1080
            var mtProtoRelayFailures = 0
            while (true) {
                if (status == ServiceStatus.Connected) {
                    val listenerRunning = mtProtoProxyServer?.isRunning() == true
                    val relayProbe = if (listenerRunning) runCatching { probeMtProtoProxy() }.getOrNull() else null
                    if (!listenerRunning) {
                        mtProtoRelayFailures = 0
                        restartMtProtoProxy("WATCHDOG_LISTENER_DOWN")
                    } else if (relayProbe?.passed != true) {
                        mtProtoRelayFailures++
                        KszEventLog.record(
                            this@ByeDpiVpnService,
                            "mtproto_watchdog_probe_failed",
                            "WARN",
                            mapOf("attempt" to mtProtoRelayFailures.toString(), "reason" to (relayProbe?.detail?.substringBefore(':') ?: "NO_RESULT"), "network" to mtProtoNetworkLabel()),
                        )
                        Log.w(TAG, "KSZ MTProto relay probe failed ($mtProtoRelayFailures/3): ${relayProbe?.detail ?: "NO_RESULT"}")
                        if (mtProtoRelayFailures >= 3) {
                            // The loopback listener is still alive. An upstream Telegram
                            // outage is not repaired by restarting that local listener.
                            mtProtoRelayFailures = 0
                            getPreferences().edit(commit = true) { putBoolean("ksz_mtproto_proxy_healthy", false) }
                            KszEventLog.record(this@ByeDpiVpnService, "mtproto_upstream_unreachable", "ERROR", mapOf("detail" to (relayProbe?.detail ?: "NO_RESULT").take(120), "network" to mtProtoNetworkLabel()))
                            Log.w(TAG, "Telegram upstream remains unreachable; keeping the local MTProto listener alive")
                        }
                    } else {
                        mtProtoRelayFailures = 0
                        getPreferences().edit(commit = true) { putBoolean("ksz_mtproto_proxy_healthy", true) }
                        KszEventLog.record(this@ByeDpiVpnService, "mtproto_watchdog_probe_ok", details = mapOf("duration_ms" to relayProbe.latencyMs.toString(), "network" to mtProtoNetworkLabel()))
                        Log.i(TAG, "KSZ MTProto relay health OK: ${relayProbe.latencyMs}ms")
                    }
                }
                for (service in ServiceId.values()) {
                    // Measure the path that actually carries this service. A shared
                    // proxy probe cannot detect a dead/degraded isolated worker.
                    val isolatedPort = readyServicePorts[service]
                    val profileId = if (isolatedPort != null) {
                        safeStrategyController.activeProfile(service)?.id ?: "isolated"
                    } else {
                        proxyPreferences.getString("ksz_auto_active_profile", "manual") ?: "manual"
                    }
                    val result = Socks5ServiceProbe.probe(
                        service,
                        profileId = profileId,
                        proxyHost = if (isolatedPort == null) proxyHost else "127.0.0.1",
                        proxyPort = isolatedPort ?: proxyPort,
                    )
                    val previous = serviceHealthStates[service] ?: ServiceHealthState(service)
                    val decision = serviceHealthPolicy.apply(previous, result)
                    serviceHealthStates[service] = decision.state
                    if (decision.state.health == ServiceHealth.HEALTHY &&
                        service in configuredServicePorts && service !in readyServicePorts
                    ) {
                        maybeRestoreServiceRoute(service)
                    }
                    Log.i(TAG, "Service health ${service.name}: ${decision.state.health}, ${result.detail}, ${result.latencyMs}ms")
                    if (decision.state.health == ServiceHealth.DEGRADED) {
                        if (service in configuredServicePorts) {
                            // Fail closed: stop sending new flows to a degraded worker
                            // before trying alternative profiles. Existing TCP sessions
                            // may close; new sessions use the shared SOCKS route.
                            if (service in readyServicePorts) {
                                KszEventLog.record(this@ByeDpiVpnService, "service_route_fallback", "WARN", mapOf("service" to service.name, "reason" to "SERVICE_PROBE_DEGRADED"))
                                fallbackServiceRoute(service, "SERVICE_PROBE_DEGRADED")
                            }
                            maybeRunAutoStrategyTrial(service)
                        } else {
                            Log.i(TAG, "KSZ auto trial skipped for ${service.name}: no isolated TUN route is configured")
                        }
                    }
                }
                delay(60_000)
            }
        }
    }

    private fun maybeRestoreServiceRoute(service: ServiceId) {
        if (autoStrategyJob?.isActive == true) return
        val port = configuredServicePorts[service] ?: return
        val now = System.currentTimeMillis()
        val previousAttempt = lastRouteRestoreAt[service] ?: 0L
        if (now - previousAttempt < 60_000L) return
        lastRouteRestoreAt[service] = now
        val profile = safeStrategyController.activeProfile(service) ?: return
        autoStrategyJob = lifecycleScope.launch(Dispatchers.IO) {
            KszEventLog.record(this@ByeDpiVpnService, "service_route_restore_started", details = mapOf("service" to service.name))
            val restored = runCatching {
                KSZServiceEngineManager.applyAndVerify(this@ByeDpiVpnService, profile)
            }.getOrDefault(false)
            if (restored) {
                readyServicePorts = readyServicePorts + (service to port)
                runCatching { TProxyService.TProxySetKszWorkerAvailable(port, true) }
                KszEventLog.record(this@ByeDpiVpnService, "service_route_restored", details = mapOf("service" to service.name, "port" to port.toString()))
                Log.i(TAG, "KSZ restored isolated ${service.name} route after stable shared-route health")
            } else {
                runCatching { TProxyService.TProxySetKszWorkerAvailable(port, false) }
                KSZServiceEngineManager.stop(this@ByeDpiVpnService, service)
                KszEventLog.record(this@ByeDpiVpnService, "service_route_restore_failed", "ERROR", mapOf("service" to service.name, "reason" to "worker_verification_failed"))
                Log.w(TAG, "KSZ kept ${service.name} on shared route; isolated worker did not recover")
            }
        }
    }

    private fun maybeRunAutoStrategyTrial(service: ServiceId) {
        if (autoStrategyJob?.isActive == true) return
        val now = System.currentTimeMillis()
        val previousAttempt = lastAutoAttemptAt[service] ?: 0L
        if (now - previousAttempt < 300_000L) return
        lastAutoAttemptAt[service] = now
        autoStrategyJob = lifecycleScope.launch(Dispatchers.IO) {
            KszEventLog.record(this@ByeDpiVpnService, "strategy_auto_trial_started", details = mapOf("service" to service.name))
            val health = serviceHealthStates[service]?.health ?: ServiceHealth.UNKNOWN
            // Each candidate replaces only this service's isolated worker.
            // Other service workers remain untouched and do not need to be tested
            // against this candidate profile.
            val protected = emptySet<ServiceId>()
            repeat(3) {
                val start = safeStrategyController.beginTrial(service, health, protected, System.currentTimeMillis())
                val candidate = start.candidateProfile
                if (start.action != StrategyTrialAction.TEST_CANDIDATE || candidate == null) {
                    Log.i(TAG, "KSZ auto strategy: no candidate for ${service.name}: ${start.reason}")
                    if (start.reason == "NO_ELIGIBLE_CANDIDATE") {
                        fallbackServiceRoute(service, start.reason)
                    }
                    return@launch
                }
                KszEventLog.record(this@ByeDpiVpnService, "strategy_candidate_testing", details = mapOf("service" to service.name))
                Log.i(TAG, "KSZ isolated test: ${service.name} -> ${candidate.id}")
                val firstEvidence = try {
                    KSZStrategyTestClient.testCandidate(this@ByeDpiVpnService, candidate, service)
                } catch (error: Exception) {
                    Log.w(TAG, "KSZ candidate test unavailable", error)
                    ServiceId.values().associateWith { false }
                }
                val firstDecision = safeStrategyController.recordCandidateEvidence(
                    service, candidate.id, firstEvidence, System.currentTimeMillis()
                )
                if (firstDecision.action == StrategyTrialAction.REJECT_CANDIDATE) {
                    KszEventLog.record(this@ByeDpiVpnService, "strategy_candidate_rejected", "WARN", mapOf("service" to service.name, "reason" to firstDecision.reason))
                    Log.i(TAG, "KSZ rejected ${candidate.id}: ${firstDecision.reason}")
                    return@repeat
                }
                if (firstDecision.action != StrategyTrialAction.WAIT_FOR_CONFIRMATION) {
                    safeStrategyController.cancelTrial(service, System.currentTimeMillis(), "UNEXPECTED_TRIAL_STATE")
                    return@repeat
                }
                val secondEvidence = try {
                    KSZStrategyTestClient.testCandidate(this@ByeDpiVpnService, candidate, service)
                } catch (error: Exception) {
                    Log.w(TAG, "KSZ confirmation test unavailable", error)
                    ServiceId.values().associateWith { false }
                }
                val secondDecision = safeStrategyController.recordCandidateEvidence(
                    service, candidate.id, secondEvidence, System.currentTimeMillis()
                )
                if (secondDecision.action == StrategyTrialAction.COMMIT_CANDIDATE) {
                    KszEventLog.record(this@ByeDpiVpnService, "strategy_candidate_passed_trials", details = mapOf("service" to service.name))
                    val routePort = configuredServicePorts[service]
                    if (routePort == null) {
                        safeStrategyController.rollbackAfterLiveFailure(service, System.currentTimeMillis())
                        Log.w(TAG, "KSZ candidate not applied: ${service.name} has no configured TUN route")
                        return@launch
                    }
                    val applied = runCatching {
                        KSZServiceEngineManager.applyAndVerify(this@ByeDpiVpnService, candidate, stopOnFailure = false)
                    }.getOrDefault(false)
                    if (applied) {
                        readyServicePorts = readyServicePorts + (service to routePort)
                        TProxyService.TProxySetKszWorkerAvailable(routePort, true)
                        safeStrategyController.confirmLiveApply(service)
                        Log.i(TAG, "KSZ applied verified strategy ${candidate.id} to isolated ${service.name} engine")
                        return@launch
                    }

                    KszEventLog.record(this@ByeDpiVpnService, "strategy_live_apply_failed_rollback_started", "ERROR", mapOf("service" to service.name, "reason" to "live_verification_failed"))
                    val rollback = safeStrategyController.rollbackAfterLiveFailure(
                        service, System.currentTimeMillis()
                    )
                    val restored = rollback.activeProfile?.let { previous ->
                        runCatching {
                            KSZServiceEngineManager.applyAndVerify(this@ByeDpiVpnService, previous, stopOnFailure = false)
                        }.getOrDefault(false)
                    } ?: false
                    if (!restored) {
                        KszEventLog.record(this@ByeDpiVpnService, "strategy_rollback_failed", "ERROR", mapOf("service" to service.name, "reason" to "last_known_good_unavailable"))
                        fallbackServiceRoute(service, "LAST_KNOWN_GOOD_RESTORE_FAILED")
                        Log.w(TAG, "KSZ could not restore ${service.name}; native route will use shared SOCKS fallback")
                        return@launch
                    } else {
                        readyServicePorts = readyServicePorts + (service to routePort)
                        TProxyService.TProxySetKszWorkerAvailable(routePort, true)
                        KszEventLog.record(this@ByeDpiVpnService, "strategy_rollback_restored", "WARN", mapOf("service" to service.name))
                        Log.i(TAG, "KSZ restored last-known-good ${rollback.activeProfile?.id} for ${service.name}")
                        return@repeat
                    }
                }
                if (secondDecision.action == StrategyTrialAction.REJECT_CANDIDATE) {
                    KszEventLog.record(this@ByeDpiVpnService, "strategy_candidate_rejected", "WARN", mapOf("service" to service.name, "reason" to secondDecision.reason))
                    Log.i(TAG, "KSZ rejected ${candidate.id}: ${secondDecision.reason}")
                    return@repeat
                }
                safeStrategyController.cancelTrial(service, System.currentTimeMillis(), "NO_CONFIRMATION")
                return@repeat
            }
            fallbackServiceRoute(service, "NO_HEALTHY_CANDIDATE_AFTER_3_TRIALS")
        }
    }

    private suspend fun applyStrategyCandidate(profile: StrategyProfile): Boolean {
        val preferences = getPreferences()
        val previousCommandMode = preferences.getBoolean("byedpi_enable_cmd_settings", false)
        val previousCommand = preferences.getString("byedpi_cmd_args", "") ?: ""
        val previousProfileId = preferences.getString("ksz_auto_active_profile", "manual") ?: "manual"
        val host = preferences.getStringNotNull("byedpi_proxy_ip", "127.0.0.1")
        val port = preferences.getStringNotNull("byedpi_proxy_port", "1080").toIntOrNull() ?: 1080
        val args = (listOf("-i", host, "-p", port.toString()) + profile.engineArgs.drop(1))
            .joinToString(" ").replace("{sni}", "google.com")
        if (!preferences.getBoolean("ksz_auto_backup_valid", false)) {
            preferences.edit(commit = true) {
                putBoolean("ksz_auto_backup_valid", true)
                putBoolean("ksz_auto_backup_command_mode", previousCommandMode)
                putString("ksz_auto_backup_command", previousCommand)
            }
        }
        preferences.edit(commit = true) {
            putBoolean("byedpi_enable_cmd_settings", true)
            putString("byedpi_cmd_args", args)
            putString("ksz_auto_active_profile", profile.id)
        }

        if (!restartEngineInPlace()) {
            preferences.edit(commit = true) {
                putBoolean("byedpi_enable_cmd_settings", previousCommandMode)
                putString("byedpi_cmd_args", previousCommand)
                putString("ksz_auto_active_profile", previousProfileId)
            }
            restartEngineInPlace()
            return false
        }

        delay(5_000)
        val liveResults = ServiceId.values().associateWith { service ->
            Socks5ServiceProbe.probe(service, profile.id, proxyHost = host, proxyPort = port, timeoutMillis = 3500).passed
        }
        if (liveResults.values.all { it }) return true

        Log.w(TAG, "KSZ live verification failed: " + liveResults.filterValues { !it }.keys.joinToString())
        preferences.edit(commit = true) {
            putBoolean("byedpi_enable_cmd_settings", previousCommandMode)
            putString("byedpi_cmd_args", previousCommand)
            putString("ksz_auto_active_profile", previousProfileId)
        }
        restartEngineInPlace()
        return false
    }

    private suspend fun restartEngineInPlace(): Boolean {
        return try {
            mutex.withLock {
                stopping = true
                try {
                    runCatching { stopTun2Socks() }
                    val currentProxyJob = proxyJob
                    if (currentProxyJob != null) {
                        runCatching { byeDpiProxy.stopProxy() }
                        withTimeout(5_000) { currentProxyJob.join() }
                        proxyJob = null
                    }
                } finally {
                    stopping = false
                }
                startProxy()
                startTun2Socks()
            }
            updateStatus(ServiceStatus.Connected)
            true
        } catch (error: Exception) {
            Log.e(TAG, "KSZ engine restart failed", error)
            false
        }
    }
'''

mtproto_methods = '''    @Synchronized
    private fun startMtProtoProxy() {
        if (mtProtoProxyServer?.isRunning() == true) return
        // Dispose a stale listener before binding the fixed loopback port again.
        runCatching { mtProtoProxyServer?.close() }
        mtProtoProxyServer = null
        val preferences = getPreferences()
        val secret = MtProtoSecretStore(preferences).loadOrCreate()
        val settings = MtProtoProxySettings(secretHex = secret)
        val server = MtProtoProxyServer(settings, prepareSocket = { socket -> protectMtProtoSocket(socket) }, connectTimeoutMillis = 4_000, eventContext = this)
        server.start()
        KszEventLog.record(this, "mtproto_listener_started", details = mapOf("port" to settings.port.toString(), "network" to mtProtoNetworkLabel()))
        mtProtoProxyServer = server
        preferences.edit(commit = true) { putBoolean("ksz_mtproto_proxy_running", true); putBoolean("ksz_mtproto_proxy_healthy", false) }
        Log.i(TAG, "KSZ local Telegram MTProto proxy ready on 127.0.0.1:${settings.port}")
    }

    /**
     * Relay sockets must bypass this VpnService's TUN. Prefer the platform
     * VpnService.protect() API; if Android rejects the socket, bind it to a
     * validated physical underlay before connect instead of retrying a socket
     * that would loop back into our own TUN.
     */
    private fun protectMtProtoSocket(socket: java.net.Socket): Boolean {
        if (protect(socket)) {
            KszEventLog.record(this, "mtproto_socket_protected")
            return true
        }
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val underlay = manager.allNetworks.firstOrNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@firstOrNull false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) &&
                (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET))
        } ?: return false
        return runCatching {
            underlay.bindSocket(socket)
            KszEventLog.record(this, "mtproto_socket_bound_underlay", "WARN", mapOf("network" to mtProtoNetworkLabel()))
            true
        }.onFailure {
            KszEventLog.record(this, "mtproto_socket_bypass_failed", "ERROR", mapOf("reason" to it.javaClass.simpleName))
        }.getOrDefault(false)
    }

    @Synchronized
    private fun stopMtProtoProxy() {
        if (mtProtoProxyServer != null) KszEventLog.record(this, "mtproto_listener_stop_requested")
        mtProtoProxyServer?.close()
        mtProtoProxyServer = null
        getPreferences().edit(commit = true) { putBoolean("ksz_mtproto_proxy_running", false); putBoolean("ksz_mtproto_proxy_healthy", false) }
    }

    @Synchronized
    private fun probeMtProtoProxy(): MtProtoRelayProbeResult {
        KszEventLog.record(this, "mtproto_probe_network", details = mapOf("network" to mtProtoNetworkLabel()))
        val secret = MtProtoSecretStore(getPreferences()).loadOrCreate()
        return MtProtoProxyHealthProbe.probe(
            MtProtoProxySettings(secretHex = secret),
            timeoutMillis = 10_000,
            context = this,
        )
    }

    private fun mtProtoNetworkLabel(): String {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "unknown"
        return manager.allNetworks.asSequence().mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) ||
                !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) return@mapNotNull null
            when {
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> null
            }
        }.firstOrNull() ?: "unknown"
    }

    @Synchronized
    private fun scheduleMtProtoRecovery(reason: String) {
        if (status != ServiceStatus.Connected) return
        mtProtoRecoveryJob?.cancel()
        mtProtoRecoveryJob = lifecycleScope.launch(Dispatchers.IO) {
            // Coalesce ConnectivityManager callbacks during Wi-Fi/cellular handover.
            // A network change does not invalidate the loopback listener: outbound
            // relay sockets are opened on demand and follow the current protected route.
            // Restart only if the local accept loop is actually down; restarting a
            // healthy listener here destroys Telegram clients and causes a reconnect storm.
            delay(2_500)
            if (status == ServiceStatus.Connected) {
                if (mtProtoProxyServer?.isRunning() != true) {
                    restartMtProtoProxy("NETWORK_CHANGED_LISTENER_DOWN")
                } else {
                    KszEventLog.record(
                        this@ByeDpiVpnService,
                        "mtproto_network_changed_listener_kept",
                        "INFO",
                        mapOf("network" to mtProtoNetworkLabel(), "reason" to reason),
                    )
                }
            }
        }
    }

    @Synchronized
    private fun restartMtProtoProxy(reason: String) {
        if (status != ServiceStatus.Connected) return
        KszEventLog.record(this, "mtproto_recovery_started", "WARN", mapOf("reason" to reason, "network" to mtProtoNetworkLabel()))
        val previous = mtProtoProxyServer
        mtProtoProxyServer = null
        runCatching { previous?.close() }
        getPreferences().edit(commit = true) { putBoolean("ksz_mtproto_proxy_running", false); putBoolean("ksz_mtproto_proxy_healthy", false) }
        runCatching {
            startMtProtoProxy()
            val probe = probeMtProtoProxy()
            getPreferences().edit(commit = true) { putBoolean("ksz_mtproto_proxy_healthy", probe.passed) }
            if (probe.passed) {
                KszEventLog.record(this, "mtproto_recovery_verified", details = mapOf("result" to "success", "network" to mtProtoNetworkLabel()))
                Log.i(TAG, "KSZ MTProto relay recovered and verified: $reason; ${probe.latencyMs}ms")
            } else {
                KszEventLog.record(this, "mtproto_recovery_listener_ready_upstream_failed", "WARN", mapOf("detail" to probe.detail.take(120), "network" to mtProtoNetworkLabel()))
                Log.w(TAG, "KSZ MTProto listener restarted but Telegram upstream is unreachable: ${probe.detail}")
            }
        }.onFailure {
            getPreferences().edit(commit = true) { putBoolean("ksz_mtproto_proxy_healthy", false) }
            KszEventLog.record(this, "mtproto_recovery_failed", "ERROR", mapOf("reason" to it.javaClass.simpleName, "network" to mtProtoNetworkLabel()))
            Log.w(TAG, "KSZ MTProto relay recovery failed: $reason", it)
        }
    }

'''
v = v.replace(
    '    private fun startForeground() {' + NL,
    method + mtproto_methods + '    private fun startForeground() {' + NL,
    1
)
v = v.replace(
    '            updateStatus(ServiceStatus.Connected)' + NL + '            startForeground()' + NL,
    '            runCatching { startMtProtoProxy() }.onFailure { getPreferences().edit(commit = true) { putBoolean("ksz_mtproto_proxy_running", false) }; Log.w(TAG, "Telegram MTProto proxy unavailable", it) }' + NL + '            updateStatus(ServiceStatus.Connected)' + NL + '            startForeground()' + NL + '            startServiceProbes()' + NL,
    1
)
v = v.replace(
    '        val ipv6 = sharedPreferences.getBoolean("ipv6_enable", false)',
    '        val familyMode = sharedPreferences.getString("ksz_auto_ip_family", "auto")' + NL +
    '        val ipv6 = when (familyMode) {' + NL +
    '            "ipv6" -> true' + NL +
    '            "ipv4" -> false' + NL +
    '            else -> sharedPreferences.getBoolean("ipv6_enable", false)' + NL +
    '        }'
)

stop_anchor = '''    private suspend fun stop() {
        Log.i(TAG, "Stopping")

        mutex.withLock {
            stopping = true
'''
stop_replacement = '''    private suspend fun stop() {
        Log.i(TAG, "Stopping")

        autoStrategyJob?.cancelAndJoin()
        autoStrategyJob = null
        serviceProbeJob?.cancelAndJoin()
        serviceProbeJob = null
        mutex.withLock {
            stopping = true
            stopMtProtoProxy()
'''
if stop_anchor not in v:
    raise SystemExit('unique VPN stop method anchor not found')
v = v.replace(stop_anchor, stop_replacement, 1)
if 'startServiceProbes()' not in v or 'Socks5ServiceProbe.probe' not in v:
    raise SystemExit('Service probe integration did not apply')
seen_imports = set()
deduplicated = []
for line in v.splitlines():
    if line.startswith('import '):
        if line in seen_imports:
            continue
        seen_imports.add(line)
    deduplicated.append(line)
v = NL.join(deduplicated) + NL
new_create = '''    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val lastDiagnosticsAt = ConcurrentHashMap<Int, Long>()
        val familyControllers = ConcurrentHashMap<Int, IpFamilyAutoController>()
        val networkFingerprintLock = Any()
        var previousNetworkFingerprint: String? = null
        networkMonitor = KoteNetworkMonitor(connectivity, onNetworkObserved = { network ->
            val networkId = network.hashCode()
            val now = System.currentTimeMillis()
            val previous = lastDiagnosticsAt[networkId] ?: 0L
            if (now - previous >= 60_000L) {
                lastDiagnosticsAt[networkId] = now
                lifecycleScope.launch(Dispatchers.IO) {
                    val targets = listOf("www.youtube.com", "discord.com", "api.telegram.org")
                    val controller = familyControllers.computeIfAbsent(networkId) { IpFamilyAutoController() }
                    val familyMode = when (getSharedPreferences("ksz_network_settings", Context.MODE_PRIVATE).getString("ksz_ip_family_mode", "auto_failover")) {
                        "auto" -> com.kotestrategyz.core.IpFamilyMode.AUTO
                        "ipv4" -> com.kotestrategyz.core.IpFamilyMode.IPV4_ONLY
                        "ipv6" -> com.kotestrategyz.core.IpFamilyMode.IPV6_ONLY
                        else -> com.kotestrategyz.core.IpFamilyMode.AUTO_FAILOVER
                    }
                    val result = NetworkFamilyAutoProbe.probeServices(
                        network, targets, controller, mode = familyMode, minimumSuccessfulHosts = 2
                    )
                    var routeApplied = false
                    val selectedFamily = when (result.decision.selected) {
                        com.kotestrategyz.core.IpFamily.IPV4 -> "ipv4"
                        com.kotestrategyz.core.IpFamily.IPV6 -> "ipv6"
                        null -> null
                    }
                    // If Wi-Fi and cellular are both validated, the Android app
                    // cannot safely infer which physical network the active VPN
                    // is actually using. Diagnose both, but never switch routes
                    // based on an ambiguous underlying-network choice.
                    val validatedPhysical = connectivity.allNetworks.filter { candidate ->
                        val caps = connectivity.getNetworkCapabilities(candidate)
                        caps != null &&
                            !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) &&
                            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    }
                    val isSolePhysicalNetwork = validatedPhysical.size == 1 && validatedPhysical[0] == network
                    if (isSolePhysicalNetwork && selectedFamily != null && result.decision.changed) {
                        val preferences = getPreferences()
                        val previousFamily = preferences.getString("ksz_auto_ip_family", "auto") ?: "auto"
                        if (previousFamily != selectedFamily) {
                            preferences.edit(commit = true) { putString("ksz_auto_ip_family", selectedFamily) }
                            if (status == ServiceStatus.Connected) {
                                routeApplied = restartEngineInPlace()
                                if (!routeApplied) {
                                    preferences.edit(commit = true) { putString("ksz_auto_ip_family", previousFamily) }
                                    restartEngineInPlace()
                                }
                            }
                        } else {
                            routeApplied = status == ServiceStatus.Connected
                        }
                    }
                    val v4 = result.ipv4.joinToString { "${it.host}:${it.dns.detail}/${it.tcp.detail}/${it.tls.detail}" }
                    val v6 = result.ipv6.joinToString { "${it.host}:${it.dns.detail}/${it.tcp.detail}/${it.tls.detail}" }
                    Log.i(TAG, "NET_DIAG v4=[$v4] v6=[$v6] recommendation=$selectedFamily reason=${result.decision.reason} routeApplied=$routeApplied")
                }
            }
        }) { networks ->
            val liveNetworkIds = networks.map { it.networkId }.toSet()
            lastDiagnosticsAt.keys.filter { it !in liveNetworkIds }.forEach(lastDiagnosticsAt::remove)
            familyControllers.keys.filter { it !in liveNetworkIds }.forEach(familyControllers::remove)
            val fingerprint = networks.sortedBy { it.networkId }.joinToString("|") { network ->
                "${network.networkId}:${network.kind}:${network.hasIpv4}:${network.hasIpv6}:${network.validated}:${network.linkFingerprint}"
            }
            val networkSetChanged = synchronized(networkFingerprintLock) {
                val previous = previousNetworkFingerprint
                previousNetworkFingerprint = fingerprint
                previous != null && previous != fingerprint
            }
            if (networkSetChanged) {
                if (status == ServiceStatus.Connected) {
                    KszEventLog.record(this, "mtproto_network_changed", "WARN", mapOf("network" to mtProtoNetworkLabel()))
                    scheduleMtProtoRecovery("NETWORK_CHANGED")
                }
                runCatching { TProxyService.TProxyClearKszRoutes() }
                    .onFailure { Log.w(TAG, "Could not clear native DNS routes after network change", it) }
                serviceHealthStates.entries.forEach { entry ->
                    serviceHealthStates[entry.key] = entry.value.copy(
                        health = ServiceHealth.UNKNOWN,
                        consecutiveFailures = 0,
                        consecutiveSuccesses = 0,
                        lastLatencyMs = null,
                        baselineLatencyMs = null,
                    )
                }
                Log.i(TAG, "KSZ native DNS routes cleared and service latency baselines reset after network change")
            }
            val summary = networks.joinToString { network ->
                "${network.kind}(IPv4=${network.hasIpv4}, IPv6=${network.hasIpv6}, validated=${network.validated})"
            }
            Log.i(TAG, "Observed networks: $summary")
        }.also { it.start() }
        lifecycleScope.launch(Dispatchers.IO) {
            while (true) {
                delay(60_000)
                networkMonitor?.refreshAll()
            }
        }
        val strategyLines = assets.open("ksz-bye-bye-dpi-strategies.list")
            .bufferedReader().use { it.readLines() }
        val candidateProfiles = StrategyCatalog.parseByeByeDpi(strategyLines)
        // The first catalog profile is also the profile used to start each isolated worker.
        // Keep the controller's baseline aligned with the actual per-service engine state.
        safeStrategyController = SafeStrategyController(candidateProfiles)
        registerNotificationChannel(
'''
if old_create not in v:
    raise SystemExit('Could not safely locate VPN service onCreate')
v = v.replace(old_create, new_create, 1)
old_start = '    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {'
new_start = '''    override fun onDestroy() {
        stopMtProtoProxy()
        configuredServicePorts.values.forEach { port ->
            runCatching { TProxyService.TProxySetKszWorkerAvailable(port, false) }
        }
        runCatching { KSZServiceEngineManager.stopAll(this) }
        unregisterKszEngineStateReceiver()
        runCatching { TProxyService.TProxyClearKszRoutes() }
        networkMonitor?.close()
        networkMonitor = null
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {'''
if old_start not in v:
    raise SystemExit('Could not safely locate VPN service onStartCommand')
v = v.replace(old_start, new_start, 1)
vpn_service.write_text(v, encoding='utf-8')

# Register KSZ-owned Android components. The strategy test service runs in a
# separate process so its ByeDPI native globals cannot overwrite the live VPN.
layout = root / 'app/src/main/res/layout/activity_main.xml'
layout.write_text("""<?xml version="1.0" encoding="utf-8"?>
<ScrollView xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    xmlns:tools="http://schemas.android.com/tools"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="#07111F"
    android:fillViewport="true"
    tools:context=".activities.MainActivity">
    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:orientation="vertical"
        android:paddingStart="16dp"
        android:paddingTop="16dp"
        android:paddingEnd="16dp"
        android:paddingBottom="20dp">
        <TextView
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:fontFamily="sans-serif-medium"
            android:letterSpacing="0.12"
            android:text="KOTESTRATEGYZ  /  NETWORK CONTROL"
            android:textColor="#32D8F4"
            android:textSize="10sp" />
        <TextView
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="4dp"
            android:fontFamily="sans-serif-rounded"
            android:text="KSZ"
            android:textColor="#F4F8FC"
            android:textSize="27sp"
            android:textStyle="bold" />
        <TextView
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="1dp"
            android:fontFamily="sans-serif"
            android:text="Управление сетевыми движками"
            android:textColor="#9FB2C8"
            android:textSize="13sp" />

        <com.google.android.material.card.MaterialCardView
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="16dp"
            app:cardBackgroundColor="#102238"
            app:cardCornerRadius="20dp"
            app:cardElevation="0dp"
            app:strokeColor="#24435D"
            app:strokeWidth="1dp">
            <LinearLayout
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:orientation="vertical"
                android:padding="15dp">
                <LinearLayout
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:gravity="center_vertical"
                    android:orientation="horizontal">
                    <TextView
                        android:layout_width="0dp"
                        android:layout_height="wrap_content"
                        android:layout_weight="1"
                        android:fontFamily="sans-serif-medium"
                        android:letterSpacing="0.08"
                        android:text="DPI ENGINE"
                        android:textColor="#8CA8C2"
                        android:textSize="10sp" />
                    <TextView
                        android:id="@+id/dpi_indicator"
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:fontFamily="sans-serif"
                        android:text="●"
                        android:textColor="#FF5364"
                        android:textSize="17sp"
                        tools:ignore="HardcodedText" />
                </LinearLayout>
                <com.google.android.material.textview.MaterialTextView
                    android:id="@+id/status_text"
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:layout_marginTop="5dp"
                    android:fontFamily="sans-serif-medium"
                    android:textColor="#F4F8FC"
                    android:textSize="17sp"
                    tools:text="Защита отключена" />
                <ProgressBar
                    android:id="@+id/dpi_activity_bar"
                    style="?android:attr/progressBarStyleHorizontal"
                    android:layout_width="match_parent"
                    android:layout_height="3dp"
                    android:layout_marginTop="9dp"
                    android:indeterminate="true"
                    android:indeterminateTint="#32D8F4"
                    android:visibility="gone" />
                <com.google.android.material.button.MaterialButton
                    android:id="@+id/status_button"
                    android:layout_width="match_parent"
                    android:layout_height="48dp"
                    android:layout_marginTop="11dp"
                    android:fontFamily="sans-serif-medium"
                    android:textAllCaps="false"
                    android:textSize="14sp"
                    android:textColor="#07111F"
                    app:backgroundTint="#32D8F4"
                    app:cornerRadius="14dp"
                    tools:text="Включить защиту" />
                <TextView
                    android:id="@+id/proxy_address"
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:layout_marginTop="8dp"
                    android:fontFamily="sans-serif"
                    android:gravity="center"
                    android:textColor="#9FB2C8"
                    android:textSize="11sp"
                    tools:text="Локальный адрес: 127.0.0.1:1080" />
            </LinearLayout>
        </com.google.android.material.card.MaterialCardView>

        <com.google.android.material.card.MaterialCardView
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="10dp"
            app:cardBackgroundColor="#102238"
            app:cardCornerRadius="20dp"
            app:cardElevation="0dp"
            app:strokeColor="#24435D"
            app:strokeWidth="1dp">
            <LinearLayout
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:orientation="vertical"
                android:padding="13dp">
                <LinearLayout
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:gravity="center_vertical"
                    android:orientation="horizontal">
                    <TextView
                        android:layout_width="0dp"
                        android:layout_height="wrap_content"
                        android:layout_weight="1"
                        android:fontFamily="sans-serif-medium"
                        android:text="AMNEZIAWG"
                        android:textColor="#8CA8C2"
                        android:textSize="10sp" />
                    <TextView
                        android:id="@+id/awg_indicator"
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:text="●"
                        android:textColor="#FF5364"
                        android:textSize="17sp"
                        tools:ignore="HardcodedText" />
                </LinearLayout>
                <com.google.android.material.button.MaterialButton
                    android:id="@+id/awg_button"
                    android:layout_width="match_parent"
                    android:layout_height="46dp"
                    android:layout_marginTop="6dp"
                    android:fontFamily="sans-serif-medium"
                    android:text="Открыть AmneziaWG"
                    android:textAllCaps="false"
                    android:textColor="#F4F8FC"
                    android:textSize="13sp"
                    app:backgroundTint="#183149"
                    app:cornerRadius="13dp"
                    app:strokeColor="#31516B"
                    app:strokeWidth="1dp" />
            </LinearLayout>
        </com.google.android.material.card.MaterialCardView>

        <com.google.android.material.button.MaterialButton
            android:id="@+id/diagnostics_button"
            android:layout_width="match_parent"
            android:layout_height="46dp"
            android:layout_marginTop="10dp"
            android:fontFamily="sans-serif-medium"
            android:text="Диагностика и журнал"
            android:textAllCaps="false"
            android:textColor="#F4F8FC"
            android:textSize="13sp"
            app:backgroundTint="#183149"
            app:cornerRadius="13dp"
            app:strokeColor="#31516B"
            app:strokeWidth="1dp" />
        <com.google.android.material.button.MaterialButton
            android:id="@+id/support_author_button"
            android:layout_width="match_parent"
            android:layout_height="42dp"
            android:layout_marginTop="9dp"
            android:fontFamily="sans-serif-medium"
            android:text="Поддержать автора  ⭐"
            android:textAllCaps="false"
            android:textColor="#07111F"
            android:textSize="12sp"
            app:backgroundTint="#32D8F4"
            app:cornerRadius="13dp" />
    </LinearLayout>
</ScrollView>
""", encoding='utf-8')

menu_main = root / 'app/src/main/res/menu/menu_main.xml'
menu_main.parent.mkdir(parents=True, exist_ok=True)
menu_main.write_text("""<?xml version="1.0" encoding="utf-8"?>
<menu xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto">
    <item
        android:id="@+id/action_settings"
        android:orderInCategory="1"
        android:title="Настройки DPI"
        android:icon="@drawable/baseline_settings_24"
        app:showAsAction="always" />
</menu>
""", encoding='utf-8')

settings_layout = root / 'app/src/main/res/layout/activity_settings.xml'
settings_layout.write_text("""<?xml version="1.0" encoding="utf-8"?>
<androidx.fragment.app.FragmentContainerView xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/settings"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="#07111F" />
""", encoding='utf-8')

manifest = root / 'app/src/main/AndroidManifest.xml'
manifest_text = manifest.read_text(encoding='utf-8')
if 'android.permission.ACCESS_NETWORK_STATE' not in manifest_text:
    manifest_text = manifest_text.replace(
        '<application',
        '    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />\n    <application',
        1
    )
if 'android.permission.FOREGROUND_SERVICE_SPECIAL_USE' not in manifest_text:
    manifest_text = manifest_text.replace(
        '<application',
        '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />\n'
        '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />\n'
        '    <application',
        1
    )
if 'com.kotestrategyz.android.AmneziaWgActivity' not in manifest_text:
    activity = '        <activity android:name="com.kotestrategyz.android.AmneziaWgActivity" android:exported="false" />\n'
    manifest_text = manifest_text.replace('</application>', activity + '    </application>', 1)
if 'com.kotestrategyz.android.NetworkDiagnosticsActivity' not in manifest_text:
    activity = '        <activity android:name="com.kotestrategyz.android.NetworkDiagnosticsActivity" android:exported="false" />\n'
    manifest_text = manifest_text.replace('</application>', activity + '    </application>', 1)
if 'com.kotestrategyz.android.AmneziaMtProtoRelayService' not in manifest_text:
    service = """        <service
            android:name="com.kotestrategyz.android.AmneziaMtProtoRelayService"
            android:exported="false"
            android:foregroundServiceType="specialUse">
            <property
                android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                android:value="Local Telegram MTProto relay routed through the active AmneziaWG tunnel" />
        </service>
"""
    manifest_text = manifest_text.replace('</application>', service + '    </application>', 1)
if 'com.kotestrategyz.android.KSZStrategyTestService' not in manifest_text:
    service = '        <service android:name="com.kotestrategyz.android.KSZStrategyTestService" android:exported="false" android:process=":kszstrategytest" />\n'
    manifest_text = manifest_text.replace('</application>', service + '    </application>', 1)
if 'androidx.core.content.FileProvider' not in manifest_text:
    provider = """        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.fileprovider"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/ksz_file_paths" />
        </provider>
"""
    manifest_text = manifest_text.replace('</application>', provider + '    </application>', 1)
paths_file = root / 'app/src/main/res/xml/ksz_file_paths.xml'
paths_file.parent.mkdir(parents=True, exist_ok=True)
paths_file.write_text("""<?xml version="1.0" encoding="utf-8"?>
<paths xmlns:android="http://schemas.android.com/apk/res/android">
    <cache-path name="shared_logs" path="." />
</paths>
""", encoding='utf-8')
manifest.write_text(manifest_text, encoding='utf-8')

proguard = root / 'app/proguard-rules.pro'
proguard_text = proguard.read_text(encoding='utf-8') if proguard.exists() else ''
ksz_rules = '''
# Android manifest entry points are retained by AGP; keep only runtime-loaded preference fragments.
# JNI methods are resolved from native code by their class/member names.
-keepclasseswithmembers class * { native <methods>; }
-keep class io.github.dovecoteescapee.byedpi.core.ByeDpiProxy { *; }
# Preference fragments are instantiated by class name from XML resources.
-keep class io.github.dovecoteescapee.byedpi.fragments.** { *; }
-keep class io.github.dovecoteescapee.byedpi.data.** { *; }
# AmneziaWG backend uses JNI and runtime reflection for backend configuration.
-keep class com.wireguard.android.** { *; }
-keep class org.amnezia.awg.** { *; }
# Preserve Gson model fields annotated for JSON serialization.
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
'''
if '# KSZ adapter entry points' not in proguard_text:
    proguard.write_text(proguard_text + "\n" + ksz_rules, encoding='utf-8')

main_activity = root / 'app/src/main/java/io/github/dovecoteescapee/byedpi/activities/MainActivity.kt'
m = main_activity.read_text(encoding='utf-8')
m = m.replace('import android.net.VpnService' + NL, 'import android.animation.ObjectAnimator' + NL + 'import android.animation.ValueAnimator' + NL + 'import android.graphics.Color' + NL + 'import android.net.VpnService' + NL)
m = m.replace('import io.github.dovecoteescapee.byedpi.R' + NL, 'import com.kotestrategyz.android.KszEventLog' + NL + 'import com.kotestrategyz.android.MtProtoProxySettings' + NL + 'import com.kotestrategyz.android.MtProtoSecretStore' + NL + 'import com.kotestrategyz.android.AmneziaWgActivity' + NL + 'import com.kotestrategyz.android.AmneziaWgController' + NL + 'import com.kotestrategyz.android.NetworkDiagnosticsActivity' + NL + 'import io.github.dovecoteescapee.byedpi.R' + NL)
# The old overflow log exporter has moved to Network Diagnostics.
m, removed_collect = re.subn(r'\n        private fun collectLogs\(\): String\? =.*?(?=\n    }\n\n    private val vpnRegister)', '', m, count=1, flags=re.S)
if removed_collect != 1:
    raise SystemExit("Could not remove obsolete MainActivity log collector")
m, removed_logs_register = re.subn(r'\n    private val logsRegister =.*?(?=\n    private val receiver)', '', m, count=1, flags=re.S)
if removed_logs_register != 1:
    raise SystemExit("Could not remove obsolete MainActivity log file picker")
m, removed_logs_menu = re.subn(r'\n            R.id.action_' + 'save_logs -> \{.*?(?=\n            else -> super.onOptionsItemSelected\(item\))', '', m, count=1, flags=re.S)
if removed_logs_menu != 1:
    raise SystemExit("Could not remove obsolete save-log overflow action")
m = m.replace('import java.io.IOException' + NL, '')
navigation_patch = '''        binding.awgButton.setOnClickListener {
            if (appStatus.first == AppStatus.Running) {
                Toast.makeText(this, "Сначала останови локальный режим KSZ", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent(this, AmneziaWgActivity::class.java))
            }
        }

        binding.diagnosticsButton.setOnClickListener {
            startActivity(Intent(this, NetworkDiagnosticsActivity::class.java))
        }

        binding.supportAuthorButton.setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://t.me/kote51mur")))
            }.onFailure {
                Toast.makeText(this, "Не удалось открыть Telegram-канал", Toast.LENGTH_SHORT).show()
            }
        }

        binding.statusButton.setOnClickListener {'''
if '        binding.statusButton.setOnClickListener {' not in m:
    raise SystemExit('Could not locate MainActivity status button for navigation wiring')
m = m.replace('        binding.statusButton.setOnClickListener {', navigation_patch, 1)
old_status_listener = '''        binding.statusButton.setOnClickListener {
            val (status, _) = appStatus
            when (status) {
                AppStatus.Halted -> start()
                AppStatus.Running -> stop()
            }
        }'''
new_status_listener = '''        binding.statusButton.setOnClickListener {
            val (currentStatus, currentMode) = appStatus
            KszEventLog.record(this, "dpi_action_clicked", details = mapOf(
                "mode" to currentMode.name.lowercase(),
                "state" to currentStatus.name.lowercase(),
            ))
            try {
                when (currentStatus) {
                    AppStatus.Halted -> {
                        val selectedMode = getPreferences().mode()
                        if (AmneziaWgController.isRunning() && selectedMode == Mode.VPN) {
                            KszEventLog.record(this, "dpi_action_blocked", "WARN", mapOf(
                                "mode" to "vpn",
                                "reason" to "awg_owns_android_vpn_slot",
                            ))
                            Toast.makeText(
                                this,
                                "AmneziaWG уже занимает VPN. Отключи AWG перед запуском DPI в VPN-режиме.",
                                Toast.LENGTH_LONG,
                            ).show()
                            return@setOnClickListener
                        }
                        binding.statusText.text = "Запускаю DPI…"
                        Toast.makeText(this, "Запускаю DPI", Toast.LENGTH_SHORT).show()
                        start()
                    }
                    AppStatus.Running -> {
                        binding.statusText.text = "Останавливаю DPI…"
                        Toast.makeText(this, "Останавливаю DPI", Toast.LENGTH_SHORT).show()
                        stop()
                    }
                }
            } catch (error: Exception) {
                KszEventLog.record(this, "dpi_action_failed", "ERROR", mapOf(
                    "mode" to currentMode.name.lowercase(),
                    "reason" to error.javaClass.simpleName,
                ))
                Toast.makeText(
                    this,
                    "Не удалось выполнить действие DPI: ${error.javaClass.simpleName}",
                    Toast.LENGTH_LONG,
                ).show()
                updateStatus()
            }
        }'''
if old_status_listener not in m:
    raise SystemExit('Could not locate original DPI status handler')
m = m.replace(old_status_listener, new_status_listener, 1)
# Main-screen status lamps: green and gently pulsing while an engine is active.
m = m.replace('MainSettingsFragment.setTheme(theme ?: "system")',
              'MainSettingsFragment.setTheme(theme ?: "dark")')
tail_index = m.rfind("\n    }\n}")
if tail_index < 0:
    raise SystemExit("Could not locate end of MainActivity.updateStatus")
indicator_code = '''
        updateEngineIndicators(status)
    }

    private var dpiIndicatorPulse: ObjectAnimator? = null
    private var awgIndicatorPulse: ObjectAnimator? = null

    private fun updateEngineIndicators(status: AppStatus) {
        dpiIndicatorPulse = updateIndicator(
            binding.dpiIndicator,
            status == AppStatus.Running,
            dpiIndicatorPulse,
        )
        awgIndicatorPulse = updateIndicator(
            binding.awgIndicator,
            AmneziaWgController.isRunning(),
            awgIndicatorPulse,
        )
        binding.dpiActivityBar.visibility =
            if (status == AppStatus.Running) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun updateIndicator(
        indicator: android.widget.TextView,
        active: Boolean,
        previous: ObjectAnimator?,
    ): ObjectAnimator? {
        previous?.cancel()
        indicator.alpha = 1f
        indicator.setTextColor(
            if (active) Color.rgb(55, 220, 128) else Color.rgb(255, 83, 100)
        )
        if (!active) return null
        return ObjectAnimator.ofFloat(indicator, "alpha", 0.35f, 1f).apply {
            duration = 850L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }
'''
m = m[:tail_index] + indicator_code + "\n}"

settings_activity = root / 'app/src/main/java/io/github/dovecoteescapee/byedpi/activities/SettingsActivity.kt'
settings_activity.write_text("""package io.github.dovecoteescapee.byedpi.activities

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import io.github.dovecoteescapee.byedpi.R
import io.github.dovecoteescapee.byedpi.fragments.MainSettingsFragment

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        title = "Настройки DPI"
        window.statusBarColor = android.graphics.Color.rgb(5, 10, 20)
        window.navigationBarColor = android.graphics.Color.rgb(5, 10, 20)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportFragmentManager
            .beginTransaction()
            .replace(R.id.settings, MainSettingsFragment())
            .commit()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
""", encoding='utf-8')

main_activity.write_text(m, encoding='utf-8')

if not re.search(r'minSdk\s*=\s*24', gradle.read_text(encoding='utf-8')):
    raise SystemExit('Android minSdk is not API 24 (required by the official AWG backend)')
PY

cp "$ENGINE_DIR/LICENSE" "$ENGINE_DIR/LICENSE.UPSTREAM-GPL-3.0"
cp THIRD_PARTY_NOTICES.md "$ENGINE_DIR/THIRD_PARTY_NOTICES.md"
mkdir -p "$ENGINE_DIR/LICENSES"
cp LICENSES/* "$ENGINE_DIR/LICENSES/"
cp "$AWG_SOURCE/COPYING" "$ENGINE_DIR/LICENSES/AMNEZIAWG-ANDROID-APACHE-2.0.txt"
cat > "$ENGINE_DIR/KOTESTRATEGYZ-ENGINE-NOTICE.txt" <<'NOTICE'
KSZ (KoteStrategyZ) 0.7.0-ksz-alpha is an independent fork/derived project
based on ByeDPIAndroid by dovecoteescapee.
Upstream Android base: https://github.com/dovecoteescapee/ByeDPIAndroid (v1.2.0)
ByeDPI engine: https://github.com/hufrea/byedpi (author: hufrea)
TUN/SOCKS5 tunnel: https://github.com/heiher/hev-socks5-tunnel (author: heiher)
Additional bundled strategy data: romanvht/ByeByeDPI, GPL-3.0.
The app includes KSZ's own Android UI, icon, service health checks and strategy control plane.
The official AmneziaWG Android tunnel module is pinned to amnezia-vpn/amneziawg-android
v3.1.20260814 (Apache-2.0), with its upstream source and submodules in awg-upstream.
AWG and ByeDPI use mutually exclusive Android VpnService tunnels; simultaneous
DPI+AWG TUN operation is not enabled. When AWG owns the VPN slot, a separate
foreground MTProto relay may run without protecting its upstream sockets, allowing
Android to route them through the active AWG TUN according to the profile AllowedIPs.
Telegram-through-AWG therefore requires the profile to route the Telegram endpoints.
KSZ includes three isolated ByeDPI worker processes and a DNS-derived TCP dispatcher
for YouTube, Discord and Telegram. UDP/QUIC, unknown, expired and ambiguous flows
retain the shared SOCKS fallback. The routing implementation is experimental until
physical-device validation is complete.
Flowseal/zapret-discord-youtube and Flowseal/tg-ws-proxy were reviewed but their
Windows runtime / Python implementation are not bundled. See THIRD_PARTY_NOTICES.md
and LICENSES/ for component attribution and license texts.
Corresponding source and all required upstream submodules must accompany
binary distribution under the applicable licenses, including GPL-3.0.
NOTICE
python3 scripts/patch-native-health-monitor.py "$ENGINE_DIR"
