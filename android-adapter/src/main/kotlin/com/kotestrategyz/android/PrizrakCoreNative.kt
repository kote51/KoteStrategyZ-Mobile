package com.kotestrategyz.android

import android.net.VpnService

/**
 * JNI facade for the isolated Prizrak process.
 *
 * The service must publish a validated physical Network before Core opens
 * outbound sockets. Native socket creation fails closed until registration.
 */
class PrizrakCoreNative {
    external fun start(config: ByteArray): String?
    external fun stop(): String?
    external fun registerUnderlay(vpnService: VpnService, networkId: Int, generation: Long): Int
    external fun clearUnderlay(generation: Long)

    companion object {
        init {
            System.loadLibrary("ksz_prizrak")
        }
    }
}
