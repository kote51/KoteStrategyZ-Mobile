#!/usr/bin/env python3
"""Patch the pinned AmneziaWG Android VpnService with a lifecycle-owned underlay observer."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: patch-awg-underlay-monitor.py <GoBackend.java>")

path = Path(sys.argv[1])
source = path.read_text(encoding="utf-8")

def once(old: str, new: str, label: str) -> None:
    global source
    count = source.count(old)
    if count != 1:
        raise SystemExit(f"Expected exactly one {label} anchor, found {count}")
    source = source.replace(old, new, 1)

once(
    "import android.content.Intent;\n",
    "import android.content.Intent;\n"
    "import android.net.ConnectivityManager;\n"
    "import android.net.LinkProperties;\n"
    "import android.net.Network;\n"
    "import android.net.NetworkCapabilities;\n"
    "import android.net.NetworkRequest;\n",
    "Android network imports",
)
once(
    "    @Nullable private StatusCallback statusCallback;\n",
    "    @Nullable private StatusCallback statusCallback;\n"
    "    @Nullable private volatile UnderlayChangeListener underlayChangeListener;\n\n"
    "    public interface UnderlayChangeListener {\n"
    "        void onUnderlayChanged(String event, boolean tunnelUp, int validatedNetworkCount,\n"
    "                               boolean wifiPresent, boolean cellularPresent,\n"
    "                               int ipv4NetworkCount, int ipv6NetworkCount);\n"
    "    }\n",
    "underlay listener field",
)
once(
    "    @Nullable private Tunnel currentTunnel;\n",
    "    @Nullable private volatile Tunnel currentTunnel;\n",
    "volatile tunnel state visibility",
)
once(
    "    public GoBackend(final Context context) {\n"
    "        SharedLibraryLoader.loadSharedLibrary(context, \"wg-go\");\n"
    "        this.context = context;\n"
    "    }\n",
    "    public GoBackend(final Context context) {\n"
    "        SharedLibraryLoader.loadSharedLibrary(context, \"wg-go\");\n"
    "        this.context = context;\n"
    "    }\n\n"
    "    public void setUnderlayChangeListener(@Nullable final UnderlayChangeListener listener) {\n"
    "        underlayChangeListener = listener;\n"
    "    }\n\n"
    "    private void dispatchUnderlayChanged(final String event, final boolean tunnelUp,\n"
    "                                         final int validatedNetworkCount, final boolean wifiPresent,\n"
    "                                         final boolean cellularPresent, final int ipv4NetworkCount,\n"
    "                                         final int ipv6NetworkCount) {\n"
    "        final UnderlayChangeListener listener = underlayChangeListener;\n"
    "        if (listener != null) {\n"
    "            try {\n"
    "                listener.onUnderlayChanged(event, tunnelUp, validatedNetworkCount, wifiPresent,\n"
    "                        cellularPresent, ipv4NetworkCount, ipv6NetworkCount);\n"
    "            } catch (final VirtualMachineError | ThreadDeath fatal) {\n"
    "                throw fatal;\n"
    "            } catch (final Throwable failure) {\n"
    "                Log.w(TAG, \"KSZ underlay observer callback failed: \" + failure.getClass().getSimpleName());\n"
            }\n"            }\n"
    "        }\n"
    "    }\n",
    "listener API",
)
once(
    "            currentTunnel = tunnel;\n"
    "            currentConfig = config;\n",
    "            currentTunnel = tunnel;\n"
    "            currentConfig = config;\n"
    "            service.safePublishUnderlaySnapshot(\"TUN_UP\");\n",
    "TUN-up snapshot",
)
once(
    "            awgTurnOff(handleToClose);\n"
    "            try {\n"
    "                vpnService.get(0, TimeUnit.NANOSECONDS).stopSelf();\n"
    "            } catch (final TimeoutException ignored) { }\n",
    "            awgTurnOff(handleToClose);\n"
    "            try {\n"
    "                final VpnService service = vpnService.get(0, TimeUnit.NANOSECONDS);\n"
    "                service.safePublishUnderlaySnapshot(\"TUN_DOWN\");\n"
    "                service.stopSelf();\n"
    "            } catch (final TimeoutException ignored) { }\n",
    "TUN-down snapshot",
)
once(
    "    public static class VpnService extends android.net.VpnService {\n"
    "        @Nullable private GoBackend owner;\n",
    "    public static class VpnService extends android.net.VpnService {\n"
    "        @Nullable private volatile GoBackend owner;\n"
    "        @Nullable private ConnectivityManager connectivityManager;\n"
    "        @Nullable private ConnectivityManager.NetworkCallback underlayCallback;\n"
    "        @Nullable private ConnectivityManager.NetworkCallback physicalUnderlayCallback;\n"
    "        @Nullable private Network defaultUnderlayNetwork;\n\n"
    "        private synchronized void registerUnderlayCallback() {\n"
    "            connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);\n"
    "            if (connectivityManager == null || underlayCallback != null) return;\n"
    "            underlayCallback = new ConnectivityManager.NetworkCallback() {\n"
    "                @Override public void onAvailable(final Network network) { synchronized (VpnService.this) { defaultUnderlayNetwork = network; safePublishUnderlaySnapshot(\"AVAILABLE\"); } }\n"
    "                @Override public void onLost(final Network network) { synchronized (VpnService.this) { if (network.equals(defaultUnderlayNetwork)) defaultUnderlayNetwork = null; safePublishUnderlaySnapshot(\"LOST\"); } }\n"
    "                @Override public void onCapabilitiesChanged(final Network network, final NetworkCapabilities caps) { safePublishUnderlaySnapshot(\"CAPABILITIES_CHANGED\"); }\n"
    "                @Override public void onLinkPropertiesChanged(final Network network, final LinkProperties links) { safePublishUnderlaySnapshot(\"LINK_PROPERTIES_CHANGED\"); }\n"
    "            };\n"
    "            physicalUnderlayCallback = new ConnectivityManager.NetworkCallback() {\n"
    "                @Override public void onAvailable(final Network network) { safePublishUnderlaySnapshot(\"PHYSICAL_AVAILABLE\"); }\n"
    "                @Override public void onLost(final Network network) { safePublishUnderlaySnapshot(\"PHYSICAL_LOST\"); }\n"
    "                @Override public void onCapabilitiesChanged(final Network network, final NetworkCapabilities caps) { safePublishUnderlaySnapshot(\"PHYSICAL_CAPABILITIES_CHANGED\"); }\n"
    "                @Override public void onLinkPropertiesChanged(final Network network, final LinkProperties links) { safePublishUnderlaySnapshot(\"PHYSICAL_LINK_PROPERTIES_CHANGED\"); }\n"
    "            };\n"
    "            try {\n"
    "                connectivityManager.registerDefaultNetworkCallback(underlayCallback);\n"
    "                connectivityManager.registerNetworkCallback(new NetworkRequest.Builder()\n"
    "                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)\n"
    "                        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), physicalUnderlayCallback);\n"
    "                safePublishUnderlaySnapshot(\"CALLBACK_REGISTERED\");\n"
    "            } catch (final RuntimeException e) {\n"
    "                try { if (underlayCallback != null) connectivityManager.unregisterNetworkCallback(underlayCallback); } catch (final RuntimeException ignored) { }\n"
    "                try { if (physicalUnderlayCallback != null) connectivityManager.unregisterNetworkCallback(physicalUnderlayCallback); } catch (final RuntimeException ignored) { }\n"
    "                underlayCallback = null;\n"
    "                physicalUnderlayCallback = null;\n"
    "                Log.w(TAG, \"Could not register KSZ AWG underlay callback\", e);\n"
    "            }\n"
    "        }\n\n"
    "        private synchronized void unregisterUnderlayCallback() {\n"
    "            if (connectivityManager != null) {\n"
    "                try { if (underlayCallback != null) connectivityManager.unregisterNetworkCallback(underlayCallback); }\n"
    "                catch (final RuntimeException e) { Log.w(TAG, \"Could not unregister default AWG underlay callback\", e); }\n"
    "                try { if (physicalUnderlayCallback != null) connectivityManager.unregisterNetworkCallback(physicalUnderlayCallback); }\n"
    "                catch (final RuntimeException e) { Log.w(TAG, \"Could not unregister physical AWG underlay callback\", e); }\n"
    "            }\n"
    "            underlayCallback = null;\n"
    "            physicalUnderlayCallback = null;\n"
    "            defaultUnderlayNetwork = null;\n"
    "            connectivityManager = null;\n"
    "        }\n\n"
    "        private void safePublishUnderlaySnapshot(final String event) {\n"
    "            try { publishUnderlaySnapshot(event); }\n"
    "            catch (final VirtualMachineError | ThreadDeath fatal) { throw fatal; }\n"
    "            catch (final Throwable failure) { Log.w(TAG, \"KSZ AWG underlay snapshot failed: \" + failure.getClass().getSimpleName()); }\n"
    "        }\n\n"
    "        private synchronized void publishUnderlaySnapshot(final String event) {\n"
    "            final GoBackend backend = owner;\n"
    "            final ConnectivityManager manager = connectivityManager;\n"
    "            if (backend == null || manager == null) return;\n"
    "            int validated = 0, ipv4 = 0, ipv6 = 0;\n"
    "            boolean wifi = false, cellular = false;\n"
    "            for (final Network network : manager.getAllNetworks()) {\n"
    "                final NetworkCapabilities caps = manager.getNetworkCapabilities(network);\n"
    "                if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||\n"
    "                        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||\n"
    "                        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) continue;\n"
    "                validated++;\n"
    "                wifi |= caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);\n"
    "                cellular |= caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);\n"
    "                final LinkProperties links = manager.getLinkProperties(network);\n"
    "                if (links != null) {\n"
    "                    for (final android.net.LinkAddress address : links.getLinkAddresses()) {\n"
    "                        if (address.getAddress() instanceof java.net.Inet4Address) ipv4++;\n"
    "                        else if (address.getAddress() instanceof java.net.Inet6Address) ipv6++;\n"
    "                    }\n"
    "                }\n"
    "            }\n"
    "            backend.dispatchUnderlayChanged(event, backend.currentTunnel != null, validated, wifi, cellular, ipv4, ipv6);\n"
    "        }\n\n"
    "        public void notifyTunnelStateChanged(final String event) { safePublishUnderlaySnapshot(event); }\n",
    "VpnService observer",
)
once(
    "        public void onCreate() {\n"
    "            vpnService.complete(this);\n"
    "            super.onCreate();\n"
    "        }\n",
    "        public void onCreate() {\n"
    "            vpnService.complete(this);\n"
    "            super.onCreate();\n"
    "            registerUnderlayCallback();\n"
    "        }\n",
    "service callback registration",
)
once(
    "        public void onDestroy() {\n"
    "            if (owner != null) {\n",
    "        public void onDestroy() {\n"
    "            unregisterUnderlayCallback();\n"
    "            if (owner != null) {\n",
    "service callback teardown",
)
path.write_text(source, encoding="utf-8")
print("Patched pinned AWG VpnService with lifecycle-owned physical underlay observation.")
