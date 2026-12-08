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

patch(tunnel / "src/hev-config.h", [
    ("    unsigned char pipeline;\n    char addr[256];",
     "    unsigned char pipeline;\n"
     "    unsigned short ksz_youtube_port;\n"
     "    unsigned short ksz_discord_port;\n"
     "    unsigned short ksz_telegram_port;\n"
     "    char addr[256];", "per-service route ports"),
])

patch(tunnel / "src/hev-config.c", [
    ('        else if (0 == strcmp (key, "mark"))\n            mark = value;',
     '        else if (0 == strcmp (key, "mark"))\n'
     '            mark = value;\n'
     '        else if (0 == strcmp (key, "ksz-youtube-port"))\n'
     '            srv.ksz_youtube_port = (unsigned short)strtoul (value, NULL, 10);\n'
     '        else if (0 == strcmp (key, "ksz-discord-port"))\n'
     '            srv.ksz_discord_port = (unsigned short)strtoul (value, NULL, 10);\n'
     '        else if (0 == strcmp (key, "ksz-telegram-port"))\n'
     '            srv.ksz_telegram_port = (unsigned short)strtoul (value, NULL, 10);',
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
     "    if (upstream_port != srv->ksz_youtube_port &&\n"
     "        upstream_port != srv->ksz_discord_port &&\n"
     "        upstream_port != srv->ksz_telegram_port)\n"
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
     "import com.kotestrategyz.core.ServiceId\n"
     "import com.kotestrategyz.core.StrategyCatalog",
     "KSZ service engine imports"),
    ("    private var stopping: Boolean = false",
     "    private var stopping: Boolean = false\n"
     "    @Volatile private var readyServicePorts: Map<ServiceId, Int> = emptyMap()\n"
     "    @Volatile private var configuredServicePorts: Map<ServiceId, Int> = emptyMap()\n"
     "    private var kszEngineStateReceiver: android.content.BroadcastReceiver? = null",
     "service engine readiness state"),
    ("    private var kszEngineStateReceiver: android.content.BroadcastReceiver? = null",
     "    private var kszEngineStateReceiver: android.content.BroadcastReceiver? = null\n"
     "    private val kszNetworkFingerprints = mutableMapOf<Int, String>()\n"
     "    private val kszNetworkCallback = object : ConnectivityManager.NetworkCallback() {\n"
     "        override fun onAvailable(network: Network) = refreshKszPhysicalNetwork(network)\n"
     "        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refreshKszPhysicalNetwork(network)\n"
     "        override fun onLinkPropertiesChanged(network: Network, links: android.net.LinkProperties) = refreshKszPhysicalNetwork(network)\n"
     "        override fun onLost(network: Network) {\n"
     "            if (kszNetworkFingerprints.remove(network.hashCode()) != null) clearKszDnsRoutes()\n"
     "        }\n"
     "    }",
     "physical network callback state"),
    ("            mutex.withLock {\n                startProxy()\n                startTun2Socks()\n            }",
     "            startForeground()\n"
     "            registerKszEngineStateReceiver()\n"
     "            readyServicePorts = startServiceEngines()\n"
     "            configuredServicePorts = readyServicePorts.toMap()\n"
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
     "        |   ksz-youtube-port: ${readyServicePorts[ServiceId.YOUTUBE] ?: 0}\n"
     "        |   ksz-discord-port: ${readyServicePorts[ServiceId.DISCORD] ?: 0}\n"
     "        |   ksz-telegram-port: ${readyServicePorts[ServiceId.TELEGRAM] ?: 0}\n"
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
                val port = intent.getIntExtra(KSZServiceEngineHost.EXTRA_PORT, -1)
                if (port !in setOf(18101, 18102, 18103)) return
                val running = intent.getBooleanExtra(KSZServiceEngineHost.EXTRA_RUNNING, false)
                val code = intent.getIntExtra(KSZServiceEngineHost.EXTRA_RESULT_CODE, Int.MIN_VALUE)
                if (code == KSZServiceEngineHost.ENGINE_STARTING) return
                val available = running && code == KSZServiceEngineHost.ENGINE_READY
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
        val profiles = StrategyCatalog.parseByeByeDpi(
            lines,
            services = services,
            maxProfilesPerService = 1,
        ).associateBy { it.service }
        if (!profiles.keys.containsAll(services)) {
            Log.w(TAG, "No Android-compatible profile for every service; keeping shared route")
            return emptyMap()
        }
        return try {
            KSZServiceEngineManager.startAndVerify(this, profiles)
        } catch (error: Exception) {
            Log.w(TAG, "Per-service engines unavailable; keeping shared route", error)
            emptyMap()
        }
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
patch(adapter, [
    ("import android.os.ParcelFileDescriptor",
     "import android.os.ParcelFileDescriptor\n"
     "import android.content.Context\n"
     "import android.net.ConnectivityManager\n"
     "import android.net.Network\n"
     "import android.net.NetworkCapabilities\n"
     "import android.net.NetworkRequest",
     "physical network callback imports"),
    ("    private var stopping: Boolean = false",
     "    private var stopping: Boolean = false\n"
     "    private val kszNetworkFingerprints = mutableMapOf<Int, String>()\n"
     "    private val kszNetworkCallback = object : ConnectivityManager.NetworkCallback() {\n"
     "        override fun onAvailable(network: Network) = refreshKszPhysicalNetwork(network)\n"
     "        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refreshKszPhysicalNetwork(network)\n"
     "        override fun onLinkPropertiesChanged(network: Network, links: android.net.LinkProperties) = refreshKszPhysicalNetwork(network)\n"
     "        override fun onLost(network: Network) {\n"
     "            if (kszNetworkFingerprints.remove(network.hashCode()) != null) clearKszDnsRoutes()\n"
     "        }\n"
     "    }",
     "physical network callback state"),
    ("        super.onCreate()",
     "        super.onCreate()\n"
     "        registerKszPhysicalNetworkCallback()",
     "register physical network callback"),
    ("    private suspend fun start() {",
     "    private fun registerKszPhysicalNetworkCallback() {\n"
     "        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager\n"
     "        val request = NetworkRequest.Builder()\n"
     "            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)\n"
     "            .build()\n"
     "        runCatching { manager.registerNetworkCallback(request, kszNetworkCallback) }\n"
     "            .onFailure { Log.w(TAG, \"Could not register KSZ underlay observer\", it) }\n"
     "    }\n\n"
     "    private fun refreshKszPhysicalNetwork(network: Network) {\n"
     "        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager\n"
     "        val caps = manager.getNetworkCapabilities(network) ?: return\n"
     "        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||\n"
     "            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return\n"
     "        val links = manager.getLinkProperties(network)\n"
     "        val fingerprint = buildString {\n"
     "            append(links?.linkAddresses?.map { it.address.hostAddress }?.sorted()?.joinToString(\";\").orEmpty())\n"
     "            append('|')\n"
     "            append(links?.dnsServers?.map { it.hostAddress }?.sorted()?.joinToString(\";\").orEmpty())\n"
     "        }\n"
     "        val previous = kszNetworkFingerprints.put(network.hashCode(), fingerprint)\n"
     "        if ((previous != null && previous != fingerprint) ||\n"
     "            (previous == null && kszNetworkFingerprints.size > 1)) clearKszDnsRoutes()\n"
     "    }\n\n"
     "    private fun clearKszDnsRoutes() {\n"
     "        runCatching { TProxyService.TProxyClearKszRoutes() }\n"
     "            .onFailure { Log.w(TAG, \"Could not clear stale KSZ DNS routes\", it) }\n"
     "    }\n\n"
     "    override fun onDestroy() {\n"
     "        runCatching {\n"
     "            val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager\n"
     "            manager.unregisterNetworkCallback(kszNetworkCallback)\n"
     "        }\n"
     "        kszNetworkFingerprints.clear()\n"
     "        clearKszDnsRoutes()\n"
     "        super.onDestroy()\n"
     "    }\n\n"
     "    private suspend fun start() {",
     "underlay handover DNS cache invalidation"),
])

print("KSZ native per-service routing patch applied")
