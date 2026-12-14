package io.github.bropines.tailscaled.core

import java.util.concurrent.ConcurrentHashMap

/** Device operations are serialized on TunVpnService's process-wide executor.
 * Destroying an older service must not release the successor's native device. */
internal class TunOwner<T : Any> {
    private var current: T? = null

    fun claim(service: T, stopPrevious: (T) -> Unit) {
        current?.takeUnless { it === service }?.let(stopPrevious)
        current = service
    }

    fun release(service: T, stop: () -> Unit) {
        if (current !== service) return
        current = null
        stop()
    }
}

/** A missing netmap leaves the previous answer usable only for that profile.
 * An authoritative empty answer removes it, while disabling DNS only hides it. */
internal class TunSearchDomains {
    private val byProfile = ConcurrentHashMap<String, List<String>>()

    fun read(profileId: String, enabled: Boolean, fallback: Boolean, query: () -> String?): List<String>? {
        if (!enabled) return emptyList()
        val raw = query() ?: return if (fallback) byProfile[profileId].orEmpty() else null
        val domains = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (domains.isEmpty()) byProfile.remove(profileId) else byProfile[profileId] = domains
        return domains
    }
}

/** Unlike route prefixes, interface addresses keep their host bits.
 * A bare IPv4 address has historically used /8. Empty restores the default. */
internal fun hevAddress(raw: String): Pair<String, Int>? {
    val text = raw.trim().ifEmpty { "10.0.0.1/8" }
    val host = text.substringBefore('/').trim()
    val prefix = text.substringAfter('/', "8").trim().toIntOrNull() ?: return null
    if (prefix !in 0..32) return null
    val address = TunRoutes.parse(host) ?: return null
    if (address.isV6 || address.bytes[0].toInt() == 127 || address.bytes.all { it.toInt() == 0 }) return null
    return address.address() to prefix
}
