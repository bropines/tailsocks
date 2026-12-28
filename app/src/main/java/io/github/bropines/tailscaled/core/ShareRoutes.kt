package io.github.bropines.tailscaled.core

import appctr.Appctr
import java.io.File
import kotlinx.serialization.encodeToString

internal enum class ShareRoute(val key: String) {
    AUTO("auto"), TAILSCALE("tailscale"), LAN("lan");

    companion object {
        fun read(dir: File): ShareRoute {
            val file = File(dir, "route")
            if (!file.exists()) return AUTO
            val key = runCatching { file.readText() }.getOrNull()
            return entries.find { it.key == key } ?: TAILSCALE
        }
    }
}

// A discovery response is only a hint. Bind two independently verified pins,
// never a hostname, IP address or unauthenticated discovery packet.
internal object ShareRoutes {
    private fun file(state: ShareReply): File {
        require(state.self.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        return File(state.dir, "nodes/${state.self}/routes.json")
    }

    fun read(state: ShareReply): Map<String, String> {
        val records = runCatching { AppJson.decodeFromString<Map<String, String>>(file(state).readText()) }
            .getOrDefault(emptyMap())
        val lan = state.pins.filterKeys { it.startsWith("lan:") }.entries.associate { it.value to it.key }
        return state.pins.filterKeys { !it.startsWith("lan:") }.mapNotNull { (id, pin) ->
            records[pin]?.let { lan[it] }?.let { id to it }
        }.toMap()
    }

    @Synchronized
    fun bind(state: ShareReply, node: String, local: String?): Boolean = runCatching {
        require(node in state.pins && !node.startsWith("lan:"))
        require(local == null || local in state.pins && local.startsWith("lan:"))
        val links = read(state).filter { it.key != node && it.value != local }.toMutableMap()
        if (local != null) links[node] = local
        val records = links.entries.associate { state.pins.getValue(it.key) to state.pins.getValue(it.value) }
        ShareFiles.write(file(state), AppJson.encodeToString(records))
        true
    }.getOrDefault(false)

    fun allowed(route: String, id: String): Boolean = when (route) {
        "lan" -> id.startsWith("lan:")
        "tailscale" -> !id.startsWith("lan:")
        else -> true
    }

    fun recipients(state: ShareReply) = state.pins.keys.filterTo(linkedSetOf()) {
        allowed(state.route, it) && !(state.route == "auto" && it in state.links.values)
    }

    fun canonical(state: ShareReply, id: String): String = when (state.route) {
        "lan" -> state.links[id] ?: id
        else -> state.links.entries.firstOrNull { it.value == id }?.key ?: id
    }

    // Called on IO once, before any offer or payload. Never retry a partially
    // completed send across identities. Resumes keep the original recipient.
    fun resolve(state: ShareReply, id: String, probe: (String) -> Boolean = { peer ->
        runCatching { AppJson.decodeFromString<ShareReply>(Appctr.shareProbe(state.dir, peer)).ok }.getOrDefault(false)
    }): ShareRecipient? {
        val direct = state.recipient(id) ?: return null
        if (state.route != "auto" || state.lanIP.isEmpty()) return direct
        val local = state.links[id]?.let(state::recipient) ?: return direct
        return if (probe(local.peer)) local else direct
    }
}
