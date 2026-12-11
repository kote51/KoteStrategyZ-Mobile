package com.kotestrategyz.android

import java.security.SecureRandom

data class MtProtoProxySettings(
    val host: String = "127.0.0.1",
    val port: Int = 1443,
    val secretHex: String,
    val simpleUpstreamMode: Boolean = true,
) {
    init {
        require(host == "127.0.0.1") { "KSZ local MTProto proxy must bind to loopback" }
        require(port in 1..65535)
        require(secretHex.matches(Regex("(?i)[0-9a-f]{32}")))
    }

    fun telegramDeepLink(): String =
        "tg://proxy?server=$host&port=$port&secret=${secretHex.lowercase()}"

    fun secretBytes(): ByteArray = ByteArray(16) { index ->
        secretHex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    companion object {
        fun generate(port: Int = 1443): MtProtoProxySettings {
            val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val hex = secret.joinToString("") { "%02x".format(it) }
            return MtProtoProxySettings(port = port, secretHex = hex)
        }
    }
}
