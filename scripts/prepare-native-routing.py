#!/usr/bin/env python3
"""Apply the KoteStrategyZ DNS-aware TCP dispatcher to pinned hev-socks5-tunnel."""
from pathlib import Path
import shutil
import sys

root = Path(sys.argv[1]).resolve()
tunnel = root / "app/src/main/jni/hev-socks5-tunnel"
adapter = root / "app/src/main/java/io/github/dovecoteescapee/byedpi/services/ByeDpiVpnService.kt"
source_root = Path("scripts/native-routing")

if not (tunnel / "src/hev-socks5-tunnel.c").is_file():
    raise SystemExit(f"Pinned hev-socks5-tunnel source not found: {tunnel}")

def patch(path, replacements):
    text = path.read_text(encoding="utf-8")
    for old, new, label in replacements:
        if old not in text:
            raise SystemExit(f"Refusing unsafe patch: {label} marker missing in {path}")
        text = text.replace(old, new, 1)
    path.write_text(text, encoding="utf-8")

shutil.copy2(source_root / "ksz-route.c", tunnel / "src/ksz-route.c")
shutil.copy2(source_root / "ksz-route.h", tunnel / "src/ksz-route.h")

config_members = (
    "    unsigned short ksz_youtube_port;\n    unsigned short ksz_discord_port;\n    unsigned short ksz_telegram_port;\n    unsigned short ksz_instagram_port;\n    unsigned short ksz_tiktok_port;\n    unsigned short ksz_x_port;\n    unsigned short ksz_facebook_port;\n    unsigned short ksz_whatsapp_port;\n    unsigned short ksz_twitch_port;\n    unsigned short ksz_spotify_port;\n    unsigned short ksz_roblox_port;\n    unsigned short ksz_openai_port;\n    unsigned short ksz_gemini_port;\n    unsigned short ksz_claude_port;\n    unsigned short ksz_perplexity_port;\n    unsigned short ksz_grok_port;\n    unsigned short ksz_deepseek_port;\n    unsigned short ksz_threads_port;\n    unsigned short ksz_linkedin_port;\n    unsigned short ksz_reddit_port;\n    unsigned short ksz_snapchat_port;\n    unsigned short ksz_pinterest_port;\n    unsigned short ksz_signal_port;\n    unsigned short ksz_viber_port;\n    unsigned short ksz_vimeo_port;\n"
)
patch(tunnel / "src/hev-config.h", [
    ("    unsigned char pipeline;\n    char addr[256];",
     "    unsigned char pipeline;\n" + config_members + "    char addr[256];",
     "per-service route ports"),
])

config_parser = (
    '        else if (0 == strcmp (key, "ksz-youtube-port"))\n'
    '            srv.ksz_youtube_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-discord-port"))\n'
    '            srv.ksz_discord_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-telegram-port"))\n'
    '            srv.ksz_telegram_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-instagram-port"))\n'
    '            srv.ksz_instagram_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-tiktok-port"))\n'
    '            srv.ksz_tiktok_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-x-port"))\n'
    '            srv.ksz_x_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-facebook-port"))\n'
    '            srv.ksz_facebook_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-whatsapp-port"))\n'
    '            srv.ksz_whatsapp_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-twitch-port"))\n'
    '            srv.ksz_twitch_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-spotify-port"))\n'
    '            srv.ksz_spotify_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-roblox-port"))\n'
    '            srv.ksz_roblox_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-openai-port"))\n'
    '            srv.ksz_openai_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-gemini-port"))\n'
    '            srv.ksz_gemini_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-claude-port"))\n'
    '            srv.ksz_claude_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-perplexity-port"))\n'
    '            srv.ksz_perplexity_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-grok-port"))\n'
    '            srv.ksz_grok_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-deepseek-port"))\n'
    '            srv.ksz_deepseek_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-threads-port"))\n'
    '            srv.ksz_threads_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-linkedin-port"))\n'
    '            srv.ksz_linkedin_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-reddit-port"))\n'
    '            srv.ksz_reddit_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-snapchat-port"))\n'
    '            srv.ksz_snapchat_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-pinterest-port"))\n'
    '            srv.ksz_pinterest_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-signal-port"))\n'
    '            srv.ksz_signal_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-viber-port"))\n'
    '            srv.ksz_viber_port = (unsigned short)strtoul (value, NULL, 10);\n'
    '        else if (0 == strcmp (key, "ksz-vimeo-port"))\n'
    '            srv.ksz_vimeo_port = (unsigned short)strtoul (value, NULL, 10);\n'
)
patch(tunnel / "src/hev-config.c", [
    ('        else if (0 == strcmp (key, "mark"))\n            mark = value;',
     '        else if (0 == strcmp (key, "mark"))\n'
     '            mark = value;\n' + config_parser,
     "per-service route config parsing"),
])

patch(tunnel / "src/hev-socks5-session.h", [
    ("    HevTask *task;\n    HevSocks5Session *self;",
     "    HevTask *task;\n    HevSocks5Session *self;\n    int route_port;",
     "session route port storage"),
    ("    HevListNode *(*get_node) (HevSocks5Session *self);",
     "    HevListNode *(*get_node) (HevSocks5Session *self);\n"
     "    int (*get_route_port) (HevSocks5Session *self);",
     "session route port interface"),
])

patch(tunnel / "src/hev-socks5-session.c", [
    ('#include "hev-socks5-session.h"',
     '#include "hev-socks5-session.h"\n#include "ksz-route.h"',
     "session route fallback include"),
    ("    int connect_timeout;\n    int res;",
     "    int connect_timeout;\n    unsigned short upstream_port;\n    int res;",
     "session selected upstream port local"),
    ("    hev_socks5_set_timeout (HEV_SOCKS5 (self), connect_timeout);\n\n"
     "    res = hev_socks5_client_connect (HEV_SOCKS5_CLIENT (self), srv->addr,\n"
     "                                     srv->port);",
     "    iface = HEV_OBJECT_GET_IFACE (self, HEV_SOCKS5_SESSION_TYPE);\n"
     "    upstream_port = (unsigned short)iface->get_route_port (self);\n"
     "    if (!ksz_route_is_worker_port (upstream_port))\n"
     "        upstream_port = 0;\n"
     "    if (!upstream_port)\n"
     "        upstream_port = srv->port;\n\n"
     "    hev_socks5_set_timeout (HEV_SOCKS5 (self), connect_timeout);\n\n"
     "    res = hev_socks5_client_connect (HEV_SOCKS5_CLIENT (self), srv->addr,\n"
     "                                     upstream_port);\n"
     "    if (res < 0 && upstream_port != srv->port) {\n"
     "        ksz_route_mark_unavailable (upstream_port);\n"
     "        upstream_port = srv->port;\n"
     "        res = hev_socks5_client_connect (HEV_SOCKS5_CLIENT (self), srv->addr,\n"
     "                                         upstream_port);\n"
     "    }",
     "per-session SOCKS upstream selection with safe fallback"),
    ("    res = hev_socks5_client_handshake (HEV_SOCKS5_CLIENT (self), srv->pipeline);\n"
     "    if (res < 0) {\n"
     "        LOG_E (\"%p socks5 session handshake\", self);\n"
     "        return;\n"
     "    }",
     "    res = hev_socks5_client_handshake (HEV_SOCKS5_CLIENT (self), srv->pipeline);\n"
     "    if (res < 0) {\n"
     "        if (upstream_port != srv->port)\n"
     "            ksz_route_mark_unavailable (upstream_port);\n"
     "        LOG_E (\"%p socks5 session handshake\", self);\n"
     "        return;\n"
     "    }\n"
     "    if (upstream_port != srv->port)\n"
     "        ksz_route_mark_available (upstream_port);", 
     "mark worker health after SOCKS handshake"),
])

patch(tunnel / "src/hev-socks5-session-tcp.c", [
    ('#include "hev-socks5-session-tcp.h"',
     '#include "hev-socks5-session-tcp.h"\n#include "ksz-route.h"',
     "native route classifier include"),
    ("static HevTask *\nhev_socks5_session_tcp_get_task",
     "static int\nhev_socks5_session_tcp_get_route_port (HevSocks5Session *base)\n"
     "{\n    HevSocks5SessionTCP *self = HEV_SOCKS5_SESSION_TCP (base);\n"
     "    return self->data.route_port;\n}\n\n"
     "static HevTask *\nhev_socks5_session_tcp_get_task",
     "TCP route-port getter"),
    ("    self->data.self = self;\n\n    return 0;",
     "    self->data.self = self;\n"
     "    self->data.route_port = ksz_route_port_for_sockaddr (addr);\n\n"
     "    return 0;",
     "TCP destination classification"),
    ("        siptr->get_node = hev_socks5_session_tcp_get_node;",
     "        siptr->get_node = hev_socks5_session_tcp_get_node;\n"
     "        siptr->get_route_port = hev_socks5_session_tcp_get_route_port;",
     "TCP route getter registration"),
])

patch(tunnel / "src/hev-socks5-session-udp.c", [
    ('#include "hev-socks5-session-udp.h"',
     '#include "hev-socks5-session-udp.h"\n#include "ksz-route.h"',
     "UDP DNS observer include"),
    ("    buf->len = res;\n    buf->tot_len = res;",
     "    ksz_route_dns_response_from (saddr, buf->payload, (size_t)res);\n"
     "    buf->len = res;\n    buf->tot_len = res;",
     "DNS answer observation"),
    ("static HevTask *\nhev_socks5_session_udp_get_task",
     "static int\nhev_socks5_session_udp_get_route_port (HevSocks5Session *base)\n"
     "{\n    (void)base;\n    return 0;\n}\n\n"
     "static HevTask *\nhev_socks5_session_udp_get_task",
     "UDP safe-default route getter"),
    ("        siptr->get_node = hev_socks5_session_udp_get_node;",
     "        siptr->get_node = hev_socks5_session_udp_get_node;\n"
     "        siptr->get_route_port = hev_socks5_session_udp_get_route_port;",
     "UDP route getter registration"),
])

patch(tunnel / "src/hev-socks5-tunnel.c", [
    ('#include "hev-socks5-session-udp.h"',
     '#include "hev-socks5-session-udp.h"\n#include "ksz-route.h"',
     "tunnel route cache include"),
    ("    unsigned int mtu;\n\n    if (extern_tun_fd >= 0) {",
     "    unsigned int mtu;\n\n    ksz_route_clear ();\n\n    if (extern_tun_fd >= 0) {",
     "route cache reset at tunnel start"),
    ("    hev_tunnel_close (tun_fd);\n    tun_fd = -1;",
     "    hev_tunnel_close (tun_fd);\n    tun_fd = -1;\n    ksz_route_clear ();",
     "route cache reset at tunnel stop"),
])

# Android side: bring up each service engine before starting the TUN and
# publish only service ports that passed a service-specific TLS/HTTP probe.
if not adapter.is_file():
    raise SystemExit(f"Android VPN service source missing: {adapter}")
patch(adapter, [
    ("import io.github.dovecoteescapee.byedpi.utility.*",
     "import io.github.dovecoteescapee.byedpi.utility.*\n"
     "import com.kotestrategyz.android.KSZServiceEngineManager\n"
     "import com.kotestrategyz.android.KSZServiceEngineHost\n"
     "import com.kotestrategyz.android.NetworkSnapshot\n"
     "import com.kotestrategyz.android.NetworkProfileRuntime\n"
     "import android.net.ConnectivityManager\n"
     "import com.kotestrategyz.core.ServiceId\n"
     "import com.kotestrategyz.core.StrategyCatalog",
     "KSZ service engine imports"),
    ("    private var stopping: Boolean = false",
     "    private var stopping: Boolean = false\n"
     "    @Volatile private var readyServicePorts: Map<ServiceId, Int> = emptyMap()\n"
     "    @Volatile private var configuredServicePorts: Map<ServiceId, Int> = emptyMap()\n"
     "    private var kszEngineStateReceiver: android.content.BroadcastReceiver? = null",
     "service engine readiness state"),
    ("            mutex.withLock {\n                startProxy()\n                startTun2Socks()\n            }",
     "            startForeground()\n"
     "            registerKszEngineStateReceiver()\n"
     "            readyServicePorts = startServiceEngines()\n"
     "            configuredServicePorts = mapOf(ServiceId.YOUTUBE to 18101, ServiceId.DISCORD to 18102, ServiceId.TELEGRAM to 18103, ServiceId.INSTAGRAM to 18104, ServiceId.TIKTOK to 18105, ServiceId.X to 18106, ServiceId.FACEBOOK to 18107, ServiceId.WHATSAPP to 18108, ServiceId.TWITCH to 18109, ServiceId.SPOTIFY to 18110, ServiceId.ROBLOX to 18111, ServiceId.OPENAI to 18112, ServiceId.GEMINI to 18113, ServiceId.CLAUDE to 18114, ServiceId.PERPLEXITY to 18115, ServiceId.GROK to 18116, ServiceId.DEEPSEEK to 18117, ServiceId.THREADS to 18118, ServiceId.LINKEDIN to 18119, ServiceId.REDDIT to 18120, ServiceId.SNAPCHAT to 18121, ServiceId.PINTEREST to 18122, ServiceId.SIGNAL to 18123, ServiceId.VIBER to 18124, ServiceId.VIMEO to 18125)\n"
     "            configuredServicePorts.values.forEach { port -> TProxyService.TProxySetKszWorkerAvailable(port, false) }\n"
     "            readyServicePorts.values.forEach { port -> TProxyService.TProxySetKszWorkerAvailable(port, true) }\n"
     "            mutex.withLock {\n                startProxy()\n                startTun2Socks()\n            }",
     "start isolated engines before TUN"),
    ("                stopTun2Socks()\n                stopProxy()",
     "                try {\n"
     "                    stopTun2Socks()\n"
     "                    stopProxy()\n"
     "                } finally {\n"
     "                    configuredServicePorts.values.forEach { port ->\n"
     "                        runCatching { TProxyService.TProxySetKszWorkerAvailable(port, false) }\n"
     "                    }\n"
     "                    KSZServiceEngineManager.stopAll(this)\n"
     "                    unregisterKszEngineStateReceiver()\n"
     "                    readyServicePorts = emptyMap()\n"
     "                    configuredServicePorts = emptyMap()\n"
     "                }",
     "stop isolated engines after TUN"),
     ("        |   port: $port\n        |   udp: udp",
      "        |   port: $port\n"
      "        |   ksz-youtube-port: ${configuredServicePorts[ServiceId.YOUTUBE] ?: 0}\n"
      "        |   ksz-discord-port: ${configuredServicePorts[ServiceId.DISCORD] ?: 0}\n"
      "        |   ksz-telegram-port: ${configuredServicePorts[ServiceId.TELEGRAM] ?: 0}\n"
      "        |   ksz-instagram-port: ${configuredServicePorts[ServiceId.INSTAGRAM] ?: 0}\n"
      "        |   ksz-tiktok-port: ${configuredServicePorts[ServiceId.TIKTOK] ?: 0}\n"
      "        |   ksz-x-port: ${configuredServicePorts[ServiceId.X] ?: 0}\n"
      "        |   ksz-facebook-port: ${configuredServicePorts[ServiceId.FACEBOOK] ?: 0}\n"
      "        |   ksz-whatsapp-port: ${configuredServicePorts[ServiceId.WHATSAPP] ?: 0}\n"
      "        |   ksz-twitch-port: ${configuredServicePorts[ServiceId.TWITCH] ?: 0}\n"
      "        |   ksz-spotify-port: ${configuredServicePorts[ServiceId.SPOTIFY] ?: 0}\n"
      "        |   ksz-roblox-port: ${configuredServicePorts[ServiceId.ROBLOX] ?: 0}\n"
      "        |   ksz-openai-port: ${configuredServicePorts[ServiceId.OPENAI] ?: 0}\n"
      "        |   ksz-gemini-port: ${configuredServicePorts[ServiceId.GEMINI] ?: 0}\n"
      "        |   ksz-claude-port: ${configuredServicePorts[ServiceId.CLAUDE] ?: 0}\n"
      "        |   ksz-perplexity-port: ${configuredServicePorts[ServiceId.PERPLEXITY] ?: 0}\n"
      "        |   ksz-grok-port: ${configuredServicePorts[ServiceId.GROK] ?: 0}\n"
      "        |   ksz-deepseek-port: ${configuredServicePorts[ServiceId.DEEPSEEK] ?: 0}\n"
      "        |   ksz-threads-port: ${configuredServicePorts[ServiceId.THREADS] ?: 0}\n"
      "        |   ksz-linkedin-port: ${configuredServicePorts[ServiceId.LINKEDIN] ?: 0}\n"
      "        |   ksz-reddit-port: ${configuredServicePorts[ServiceId.REDDIT] ?: 0}\n"
      "        |   ksz-snapchat-port: ${configuredServicePorts[ServiceId.SNAPCHAT] ?: 0}\n"
      "        |   ksz-pinterest-port: ${configuredServicePorts[ServiceId.PINTEREST] ?: 0}\n"
      "        |   ksz-signal-port: ${configuredServicePorts[ServiceId.SIGNAL] ?: 0}\n"
      "        |   ksz-viber-port: ${configuredServicePorts[ServiceId.VIBER] ?: 0}\n"
      "        |   ksz-vimeo-port: ${configuredServicePorts[ServiceId.VIMEO] ?: 0}\n"
      "        |   udp: udp",
      "publish only healthy service routes"),
])

# Insert a small loader immediately before startForeground(). The per-service
# manager returns only workers that are both SOCKS-ready and end-to-end healthy.
text = adapter.read_text(encoding="utf-8")
if "private suspend fun startServiceEngines()" not in text:
    marker = "    private fun startForeground() {"
    helper = """    private fun registerKszEngineStateReceiver() {
        if (kszEngineStateReceiver != null) return
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
                if (intent?.action != KSZServiceEngineHost.ACTION_STATE) return
                val service = intent.getStringExtra(KSZServiceEngineHost.EXTRA_SERVICE)
                    ?.let { runCatching { ServiceId.valueOf(it) }.getOrNull() } ?: return
                val port = intent.getIntExtra(KSZServiceEngineHost.EXTRA_PORT, -1)
                if (KSZServiceEngineManager.portFor(service) != port) return
                val running = intent.getBooleanExtra(KSZServiceEngineHost.EXTRA_RUNNING, false)
                val code = intent.getIntExtra(KSZServiceEngineHost.EXTRA_RESULT_CODE, Int.MIN_VALUE)
                if (code == KSZServiceEngineHost.ENGINE_STARTING) return
                val routePublished = readyServicePorts[service] == port
                val available = running && code == KSZServiceEngineHost.ENGINE_READY && routePublished
                runCatching { TProxyService.TProxySetKszWorkerAvailable(port, available) }
                    .onFailure { Log.w(TAG, "Could not update native worker availability for port $port", it) }
            }
        }
        val filter = android.content.IntentFilter(KSZServiceEngineHost.ACTION_STATE)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
        kszEngineStateReceiver = receiver
    }

    private fun unregisterKszEngineStateReceiver() {
        val receiver = kszEngineStateReceiver ?: return
        runCatching { unregisterReceiver(receiver) }
        kszEngineStateReceiver = null
    }

    private suspend fun startServiceEngines(): Map<ServiceId, Int> {
        val services = listOf(ServiceId.YOUTUBE, ServiceId.DISCORD, ServiceId.TELEGRAM)
        val lines = assets.open("ksz-bye-bye-dpi-strategies.list").bufferedReader().use { it.readLines() }
        val fallbackProfiles = StrategyCatalog.parseByeByeDpi(
            lines,
            services = services,
            maxProfilesPerService = 1,
        )
        val connectivity = getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val physicalSnapshot = runCatching {
            val network = connectivity?.activeNetwork ?: return@runCatching null
            val capabilities = connectivity.getNetworkCapabilities(network) ?: return@runCatching null
            NetworkSnapshot.from(network, capabilities, connectivity.getLinkProperties(network))
        }.getOrNull()
        val profileRuntime = NetworkProfileRuntime(this)
        val profiles = profileRuntime.resolveServiceProfiles(physicalSnapshot, services, fallbackProfiles)
        if (!profiles.keys.containsAll(services)) {
            Log.w(TAG, "No complete Android-safe network profile; keeping shared route")
            return emptyMap()
        }
        Log.i(
            TAG,
            "KSZ startup network profile kind=${physicalSnapshot?.kind ?: "unknown"} " +
                "validated=${physicalSnapshot?.validated == true} " +
                "strategies=${profiles.values.joinToString { it.id }}",
        )
        val verified = runCatching {
            KSZServiceEngineManager.startAndVerify(this, profiles)
        }.onFailure {
            Log.w(TAG, "Selected network profile startup failed; trying baseline profiles", it)
        }.getOrDefault(emptyMap())
        val missingServices = services.filterNot { it in verified }
        if (missingServices.isEmpty()) return verified

        // Per-service rollback: only failed workers are retried with the known
        // Android-safe baseline. Verified workers and other services stay untouched.
        val rollbackProfiles = fallbackProfiles
            .filter { it.service in missingServices }
            .associateBy { it.service }
        if (rollbackProfiles.isEmpty()) return verified
        KszEventLog.record(
            this,
            "network_profile_startup_rollback_started",
            "WARN",
            mapOf("services" to missingServices.joinToString { it.name }),
        )
        val restored = runCatching {
            KSZServiceEngineManager.startAndVerify(this, rollbackProfiles)
        }.onFailure {
            Log.w(TAG, "Baseline profile rollback also failed; affected services remain on shared route", it)
        }.getOrDefault(emptyMap())
        restored.forEach { (service, _) ->
            KszEventLog.record(
                this,
                "network_profile_startup_rollback_verified",
                details = mapOf("service" to service.name),
            )
        }
        val actualProfiles = buildMap {
            verified.keys.forEach { service -> profiles[service]?.let { put(service, it) } }
            restored.keys.forEach { service -> rollbackProfiles[service]?.let { put(service, it) } }
        }
        val adopted = safeStrategyController.adoptVerifiedProfiles(actualProfiles)
        if (adopted.size != actualProfiles.size) {
            Log.w(TAG, "Strategy controller baseline sync incomplete: adopted=${adopted.size} verified=${actualProfiles.size}")
        }
        KszEventLog.record(
            this,
            "network_profile_controller_baseline_synced",
            details = mapOf("service_count" to adopted.size.toString()),
        )
        return verified + restored
    }

"""
    if marker not in text:
        raise SystemExit("Refusing unsafe patch: VPN foreground marker missing")
    text = text.replace(marker, helper + marker, 1)
    adapter.write_text(text, encoding="utf-8")


# Expose a thread-safe DNS-route cache reset to Android when the physical
# network set changes. This prevents old DNS answers from crossing Wi-Fi/mobile
# handovers while keeping the route cache inside the native TUN process.
tproxy = root / "app/src/main/java/io/github/dovecoteescapee/byedpi/core/TProxyService.kt"
if not tproxy.is_file():
    raise SystemExit(f"Upstream TProxyService source missing: {tproxy}")
patch(tproxy, [
    ("    external fun TProxyGetStats(): LongArray\n}",
     "    external fun TProxyGetStats(): LongArray\n\n"
     "    @JvmStatic\n"
     "    external fun TProxyClearKszRoutes()\n\n"
     "    @JvmStatic\n"
     "    external fun TProxySetKszWorkerAvailable(port: Int, available: Boolean)\n}",
     "native DNS route reset API"),
])

patch(tunnel / "src/hev-jni.c", [
    ('#include "hev-main.h"\n\n#include "hev-jni.h"',
     '#include "hev-main.h"\n#include "ksz-route.h"\n\n#include "hev-jni.h"',
     "native DNS route reset include"),
    ("static jlongArray native_get_stats (JNIEnv *env, jobject thiz);",
     "static jlongArray native_get_stats (JNIEnv *env, jobject thiz);\n"
     "static void native_clear_ksz_routes (JNIEnv *env, jobject thiz);\n"
     "static void native_set_ksz_worker_available (JNIEnv *env, jobject thiz, jint port, jboolean available);",
     "native DNS route reset declaration"),
    ('    { "TProxyGetStats", "()[J", (void *)native_get_stats },',
     '    { "TProxyGetStats", "()[J", (void *)native_get_stats },\n'
     '    { "TProxyClearKszRoutes", "()V", (void *)native_clear_ksz_routes },\n'
     '    { "TProxySetKszWorkerAvailable", "(IZ)V", (void *)native_set_ksz_worker_available },',
     "native DNS route reset registration"),
])
jni = tunnel / "src/hev-jni.c"
jni_text = jni.read_text(encoding="utf-8")
if "native_clear_ksz_routes (JNIEnv *env, jobject thiz)\n{" not in jni_text:
    marker = "\n#endif /* ANDROID */"
    implementation = """
static void
native_clear_ksz_routes (JNIEnv *env, jobject thiz)
{
    (void)env;
    (void)thiz;
    ksz_route_clear_dns ();
}
"""
    if marker not in jni_text:
        raise SystemExit("Native JNI end marker missing")
    implementation += """
static void
native_set_ksz_worker_available (JNIEnv *env, jobject thiz, jint port,
                                 jboolean available)
{
    (void)env;
    (void)thiz;
    ksz_route_set_worker_available ((unsigned short)port, available == JNI_TRUE);
}
"""
    jni.write_text(jni_text.replace(marker, implementation + marker, 1), encoding="utf-8")


# Clear DNS-derived routing decisions when the physical underlay changes.
# The TUN must not reuse DNS observations across Wi-Fi/mobile handovers.
print("KSZ native per-service routing patch applied")
