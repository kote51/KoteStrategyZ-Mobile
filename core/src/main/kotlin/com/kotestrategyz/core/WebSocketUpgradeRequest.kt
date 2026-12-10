package com.kotestrategyz.core

/**
 * Builds the HTTP/1.1 WebSocket Upgrade request using protocol CRLF delimiters.
 * Inputs are validated to prevent header injection.
 */
object WebSocketUpgradeRequest {
    fun buildUpgradeRequest(path: String, host: String, key: String): String {
        require(path.startsWith("/") && !path.contains('\r') && !path.contains('\n') && !path.contains('\\\\'))
        require(host.isNotBlank() && host.none { it == '\r' || it == '\n' || it == ' ' })
        require(key.isNotBlank() && key.none { it == '\r' || it == '\n' || it == ' ' })

        return buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(host).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(key).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("Sec-WebSocket-Protocol: binary\r\n")
            append("Origin: https://web.telegram.org\r\n")
            append("User-Agent: Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36\r\n")
            append("\r\n")
        }
    }
}
