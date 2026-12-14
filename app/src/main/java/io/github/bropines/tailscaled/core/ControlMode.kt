package io.github.bropines.tailscaled.core

/** Old backups and automation can leave both flags set. Match getControlProxyUrl. */
internal enum class ControlMode {
    DIRECT, BYEDPI, PROXY;

    companion object {
        fun fromFlags(byedpi: Boolean, proxy: Boolean) = when {
            byedpi -> BYEDPI
            proxy -> PROXY
            else -> DIRECT
        }
    }
}

internal fun validControlProxy(type: String, host: String, port: String): Boolean {
    if (type !in listOf("SOCKS5", "HTTP", "HTTPS") || host.isBlank()) return false
    if (host.any { it.isWhitespace() || it in "/?#@\\" }) return false
    if (port.any { !it.isDigit() } || port.toIntOrNull() !in 1..65535) return false
    return runCatching {
        val uri = java.net.URI("http://$host:$port")
        uri.host != null && uri.port == port.toInt()
    }.getOrDefault(false)
}
