package com.kotestrategyz.android

import com.kotestrategyz.core.VpnConfigParser
import com.kotestrategyz.core.VpnProtocol
import org.amnezia.awg.crypto.Key
import org.amnezia.awg.crypto.KeyPair

/** Builds a client-side AWG profile from parameters supplied by the server administrator. */
object AmneziaWgConfigGenerator {
    data class Input(
        val endpoint: String,
        val serverPublicKey: String,
        val clientAddress: String,
        val dns: String,
        val allowedIps: String,
        val presharedKey: String = "",
        val jc: String,
        val jmin: String,
        val jmax: String,
        val s1: String,
        val s2: String,
        val h1: String,
        val h2: String,
        val h3: String,
        val h4: String,
        val mtu: String = "1280",
        val persistentKeepalive: String = "25",
    )

    data class Generated(val config: String, val clientPublicKey: String)

    fun generate(input: Input): Generated {
        val endpoint = input.endpoint.trim()
        require(endpoint.isNotBlank()) { "AWG_ENDPOINT_REQUIRED" }
        require(input.clientAddress.isNotBlank()) { "AWG_CLIENT_ADDRESS_REQUIRED" }
        require(input.dns.isNotBlank()) { "AWG_DNS_REQUIRED" }
        require(input.allowedIps.isNotBlank()) { "AWG_ALLOWED_IPS_REQUIRED" }
        val serverPublicKey = Key.fromBase64(input.serverPublicKey.trim())
        require(serverPublicKey.toBase64() == input.serverPublicKey.trim()) { "AWG_SERVER_PUBLIC_KEY_INVALID" }
        val presharedKey = input.presharedKey.trim().takeIf { it.isNotBlank() }?.let {
            Key.fromBase64(it).toBase64()
        }

        val jc = input.jc.toIntOrNull()?.also { require(it in 1..128) } ?: error("AWG_JC_INVALID")
        val jmin = input.jmin.toIntOrNull()?.also { require(it in 1..1279) } ?: error("AWG_JMIN_INVALID")
        val jmax = input.jmax.toIntOrNull()?.also { require(it in (jmin + 1)..1280) } ?: error("AWG_JMAX_INVALID")
        val s1 = input.s1.toIntOrNull()?.also { require(it in 0..1132) } ?: error("AWG_S1_INVALID")
        val s2 = input.s2.toIntOrNull()?.also { require(it in 0..1188 && it != s1 + 56) } ?: error("AWG_S2_INVALID")
        val headers = listOf(input.h1, input.h2, input.h3, input.h4).mapIndexed { index, value ->
            value.toLongOrNull()?.also { require(it in 5L..4_294_967_295L) }
                ?: error("AWG_H${index + 1}_INVALID")
        }
        require(headers.distinct().size == headers.size) { "AWG_HEADER_VALUES_MUST_BE_UNIQUE" }
        val mtu = input.mtu.toIntOrNull()?.also { require(it in 576..9000) } ?: error("AWG_MTU_INVALID")
        val keepalive = if (input.persistentKeepalive.trim().equals("off", true)) 0 else
            input.persistentKeepalive.toIntOrNull()?.also { require(it in 0..65535) }
                ?: error("AWG_KEEPALIVE_INVALID")

        val keyPair = KeyPair()
        val config = buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = ${keyPair.privateKey.toBase64()}")
            appendLine("Address = ${input.clientAddress.trim()}")
            appendLine("DNS = ${input.dns.trim()}")
            appendLine("MTU = $mtu")
            appendLine("Jc = $jc")
            appendLine("Jmin = $jmin")
            appendLine("Jmax = $jmax")
            appendLine("S1 = $s1")
            appendLine("S2 = $s2")
            appendLine("H1 = ${headers[0]}")
            appendLine("H2 = ${headers[1]}")
            appendLine("H3 = ${headers[2]}")
            appendLine("H4 = ${headers[3]}")
            appendLine()
            appendLine("[Peer]")
            appendLine("PublicKey = ${serverPublicKey.toBase64()}")
            if (presharedKey != null) appendLine("PresharedKey = $presharedKey")
            appendLine("Endpoint = $endpoint")
            appendLine("AllowedIPs = ${input.allowedIps.trim()}")
            appendLine("PersistentKeepalive = $keepalive")
        }

        val parsed = VpnConfigParser.parse(config)
        require(parsed.isValid) {
            "AWG_GENERATED_CONFIG_INVALID: " + parsed.errors.take(5).joinToString("; ")
        }
        require(parsed.summary?.protocol == VpnProtocol.AMNEZIA_WG) { "AWG_GENERATED_CONFIG_NOT_AMNEZIAWG" }
        return Generated(config, keyPair.publicKey.toBase64())
    }
}
