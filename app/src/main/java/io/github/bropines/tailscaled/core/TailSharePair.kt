package io.github.bropines.tailscaled.core

import android.content.Context
import appctr.Appctr
import kotlinx.serialization.Serializable
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

@Serializable
internal data class ShareNeighbor(val id: String, val name: String = "", val fingerprint: String = "")

internal data class SharePair(val id: String, val fingerprint: String) {
    val lan get() = id.startsWith("lan:")

    fun code(): String {
        val ip = if (lan) "&ip=" + id.removePrefix("lan:") else ""
        return "tailshare://pair?v=1&id=" + URLEncoder.encode(id, "UTF-8") + "&fp=" + fingerprint + ip
    }

    companion object {
        fun privateIP(address: String): Boolean {
            val parts = address.split('.')
            if (parts.size != 4) return false
            val bytes = parts.map {
                val n = it.toIntOrNull() ?: return false
                if (n !in 0..255 || it != n.toString()) return false
                n
            }
            return bytes[0] == 10 || bytes[0] == 172 && bytes[1] in 16..31 || bytes[0] == 192 && bytes[1] == 168
        }

        /** QR and UDP both create candidates. Neither is authorization to modify pins. */
        fun parse(text: String): SharePair? = runCatching {
            require(text.length <= 512)
            val uri = URI(text)
            require(uri.scheme == "tailshare" && uri.rawAuthority == "pair" && uri.rawPath.isEmpty() && uri.rawFragment == null)
            val fields = mutableMapOf<String, String>()
            for (part in uri.rawQuery.split('&')) {
                val key = part.substringBefore('=')
                require(key in setOf("v", "id", "fp", "ip") && key !in fields)
                fields[key] = URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
            }
            val id = fields.getValue("id")
            val fp = fields.getValue("fp")
            require(fields["v"] == "1" && fp.matches(Regex("[a-f0-9]{64}")))
            val ip = fields["ip"]
            if (ip != null) require(privateIP(ip) && id == "lan:$ip")
            else require(id.matches(Regex("[A-Za-z0-9_-]{1,64}")))
            SharePair(id, fp)
        }.getOrNull()
    }
}

internal object ShareLan {
    fun configured(dir: File): String = runCatching { File(dir, "lan-ip").readText() }
        .getOrNull()?.takeIf { SharePair.privateIP(it) }.orEmpty()

    @Synchronized
    fun route(context: Context, profile: String, mode: ShareRoute): Boolean = runCatching {
        require(AccountManager.activeId(context) == profile)
        val dir = requireNotNull(TailShare.directory(context, profile))
        dir.mkdirs()
        ShareFiles.write(File(dir, "route"), mode.key)
        if (!TailShare.enabled(dir)) return true
        Appctr.shareDisable(dir.absolutePath)
        TailscaledService.requestApplySettings(context)
    }.getOrDefault(false)

    fun change(context: Context, profile: String, ip: String): Boolean = runCatching {
        require(AccountManager.activeId(context) == profile)
        val dir = requireNotNull(TailShare.directory(context, profile))
        val setting = File(dir, "lan-ip")
        if (ip.isEmpty()) {
            require(!setting.exists() || setting.delete())
            return route(context, profile, ShareRoute.TAILSCALE)
        } else {
            require(TailShare.enabled(dir) && !ExitKillSwitch.isOn(context) && SharePair.privateIP(ip))
            require(ip in AppJson.decodeFromString<List<String>>(Appctr.sharePhysicalAddressesJSON()))
            ShareFiles.write(setting, ip)
        }
        // Invalidate existing listeners before applying, including when a reapply would fail.
        Appctr.shareDisable(dir.absolutePath)
        TailscaledService.requestApplySettings(context)
    }.getOrDefault(false)
}
