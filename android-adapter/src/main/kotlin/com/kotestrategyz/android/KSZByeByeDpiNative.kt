package com.kotestrategyz.android

/** JNI bridge for the pinned romanvht/ByeByeDPI v1.8.3 native worker. */
internal object KSZByeByeDpiNative {
    init {
        System.loadLibrary("kszbyedpi")
    }

    external fun startProxy(args: Array<String>): Int
    external fun stopProxy(): Int
}
