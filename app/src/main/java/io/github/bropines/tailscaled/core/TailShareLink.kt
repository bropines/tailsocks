package io.github.bropines.tailscaled.core

/** Keep this allowlist aligned with the SDK. No Intent URI, path, command or extras. */
internal object ShareLink {
    private val allowed = setOf("http", "https", "tg", "spotify", "discord", "steam", "zoommtg")
    private val unsafe = Regex("""[\p{Cc}\p{Cf}\p{Z}\\]|%0[ad]|%00""", RegexOption.IGNORE_CASE)

    fun scheme(value: String): String? {
        val scheme = value.substringBefore("://", "").lowercase()
        if (scheme !in allowed || value.toByteArray().size > 16384 || unsafe.containsMatchIn(value)) return null
        val authority = value.substringAfter("://").takeWhile { it !in "/?#" }
        if (authority.isBlank() || '@' in authority || '%' in authority) return null
        return scheme
    }
}
