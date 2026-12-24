package com.kotestrategyz.android

/**
 * JNI facade for the isolated Prizrak process.
 *
 * start() returns null only when Core accepted startup. A non-null string is
 * an error. This facade is not a VpnService and must only be called by the
 * future dedicated Prizrak service after it owns a valid TUN descriptor.
 */
class PrizrakCoreNative {
    external fun start(config: ByteArray): String?
    external fun stop(): String?

    companion object {
        init {
            System.loadLibrary("ksz_prizrak")
        }
    }
}
