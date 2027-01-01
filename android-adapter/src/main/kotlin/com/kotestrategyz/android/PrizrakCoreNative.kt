package com.kotestrategyz.android

import android.net.VpnService

/**
 * JNI facade for the dedicated Prizrak process.
 * Native start receives the original YAML/JSON config and a separately
 * transferred TUN descriptor; profile text never needs Kotlin-side rewriting.
 */
class PrizrakCoreNative {
    external fun start(config: ByteArray, tunFd: Int): String?
    external fun stop(): String?
    external fun proxyGroups(): String?
    external fun selectProxy(group: String, node: String): String?
    external fun registerUnderlay(vpnService: VpnService, networkId: Int, generation: Long): Int
    external fun clearUnderlay(generation: Long)

    companion object {
        init {
            System.loadLibrary("ksz_prizrak")
        }
    }
}
