package io.github.bropines.tailscaled.core
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.BuildConfig

import io.github.bropines.tailscaled.admin.*
import io.github.bropines.tailscaled.models.*
import io.github.bropines.tailscaled.ui.*

import android.content.Context
import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString

object GlobalSettings {
    private const val PREFS_NAME = "tailsocks_global"
    private const val KEY_TAILDROP_ROOT_URI = "taildrop_root_uri"
    private const val KEY_TAILDROP_FOLDER_HINT_DISMISSED = "taildrop_folder_hint_dismissed"
    private const val KEY_AUTO_START = "auto_start"
    private const val KEY_HIDE_FROM_RECENTS = "hide_from_recents"
    private const val KEY_SHARE_TARGETS = "share_targets"
    private const val KEY_CP_ENABLED = "cp_enabled"
    private const val KEY_APP_THEME = "app_theme"
    private const val KEY_THEME_PRESET = "theme_preset"
    private const val KEY_UI_SCALE = "ui_scale"
    private const val KEY_DYNAMIC_COLOR = "dynamic_color"
    private const val KEY_QR_SHAPE = "qr_shape"
    private const val KEY_QR_PALETTE = "qr_palette"

    private fun getPrefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getTaildropRootUri(context: Context): Uri? {
        val uriStr = getPrefs(context).getString(KEY_TAILDROP_ROOT_URI, null) ?: return null
        return Uri.parse(uriStr)
    }

    fun setTaildropRootUri(context: Context, uri: Uri?) {
        getPrefs(context).edit().putString(KEY_TAILDROP_ROOT_URI, uri?.toString()).apply()
        uri?.let {
            try {
                context.contentResolver.takePersistableUriPermission(
                    it,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (e: Exception) {}
        }
    }

    /** Whether the Files screen's "choose a folder" hint was closed. Install-local, not exported. */
    fun isTaildropFolderHintDismissed(context: Context) = getPrefs(context).getBoolean(KEY_TAILDROP_FOLDER_HINT_DISMISSED, false)
    fun setTaildropFolderHintDismissed(context: Context) = getPrefs(context).edit().putBoolean(KEY_TAILDROP_FOLDER_HINT_DISMISSED, true).apply()

    fun isAutoStartEnabled(context: Context) = getPrefs(context).getBoolean(KEY_AUTO_START, false)
    fun setAutoStartEnabled(context: Context, enabled: Boolean) = getPrefs(context).edit().putBoolean(KEY_AUTO_START, enabled).apply()

    fun isHideFromRecents(context: Context) = getPrefs(context).getBoolean(KEY_HIDE_FROM_RECENTS, false)
    fun setHideFromRecents(context: Context, hidden: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_HIDE_FROM_RECENTS, hidden).apply()
        TaskRecents.apply(context)
    }

    /** Settings → Sharing & access: the tailnet's devices in the system share sheet (core/ShareTargets.kt). */
    fun isShareTargetsEnabled(context: Context) = getPrefs(context).getBoolean(KEY_SHARE_TARGETS, true)
    fun setShareTargetsEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SHARE_TARGETS, enabled).apply()
        if (enabled) ShareTargets.invalidate() else ShareTargets.clear(context)
    }

    /**
     * The devices pinned to or hidden from the share sheet, per account (StableNodeIDs belong
     * to one tailnet). Keys start with `share_` so the service's listener republishes on a change;
     * install-local and not exported, like the account list they hang off.
     */
    private fun sharePinnedKey(profileId: String) = "share_pinned/$profileId"
    private fun shareHiddenKey(profileId: String) = "share_hidden/$profileId"
    private fun readIds(context: Context, key: String): Set<String> =
        getPrefs(context).getString(key, null).orEmpty().split(',').filter { it.isNotBlank() }.toSet()

    fun getShareTargetPicks(context: Context, profileId: String) =
        ShareTargetPicks(readIds(context, sharePinnedKey(profileId)), readIds(context, shareHiddenKey(profileId)))

    fun setShareTargetPicks(context: Context, profileId: String, picks: ShareTargetPicks) {
        getPrefs(context).edit()
            .putString(sharePinnedKey(profileId), picks.pinned.sorted().joinToString(","))
            .putString(shareHiddenKey(profileId), picks.hidden.sorted().joinToString(","))
            .apply()
        ShareTargets.invalidate()
    }

    // Control Plane Proxy
    // One edit so readers never observe both modes off during a switch.
    internal fun setControlMode(context: Context, mode: ControlMode) {
        getPrefs(context).edit()
            .putBoolean(KEY_CP_ENABLED, mode == ControlMode.PROXY)
            .putBoolean("cp_byedpi_enabled", mode == ControlMode.BYEDPI)
            .apply()
    }

    internal fun saveControlProxy(context: Context, type: String, host: String, port: String, user: String, pass: String) {
        getPrefs(context).edit()
            .putString("cp_type", type).putString("cp_host", host).putString("cp_port", port)
            .putString("cp_user", user).putString("cp_pass", pass).apply()
    }

    fun isCPProxyEnabled(context: Context) = getPrefs(context).getBoolean(KEY_CP_ENABLED, false)
    fun setCPProxyEnabled(context: Context, enabled: Boolean) = getPrefs(context).edit().putBoolean(KEY_CP_ENABLED, enabled).apply()

    fun isCPByeDpiEnabled(context: Context) = getPrefs(context).getBoolean("cp_byedpi_enabled", false)
    fun setCPByeDpiEnabled(context: Context, enabled: Boolean) = getPrefs(context).edit().putBoolean("cp_byedpi_enabled", enabled).apply()

    fun getCPByeDpiFlags(context: Context): String = getPrefs(context).getString("cp_byedpi_flags", ByeDpiFlags.DEFAULT) ?: ByeDpiFlags.DEFAULT
    fun setCPByeDpiFlags(context: Context, flags: String) = getPrefs(context).edit().putString("cp_byedpi_flags", flags).apply()

    fun isCPByeDpiIpv6Disabled(context: Context): Boolean = getPrefs(context).getBoolean("cp_byedpi_ipv6_disabled", false)
    fun setCPByeDpiIpv6Disabled(context: Context, disabled: Boolean) = getPrefs(context).edit().putBoolean("cp_byedpi_ipv6_disabled", disabled).apply()

    fun getControlProxyUrl(context: Context): String {
        if (isCPByeDpiEnabled(context)) {
            // Pure getter: only report a ByeDPI listener that is already running.
            // Starting it here bound a ServerSocket, and this is called from Compose
            // composition (DnsActivity, AdminApiDashboardScreen). TailscaledService
            // owns starting/stopping ByeDPI; if it is not up yet there is no URL.
            val addr = ByeDpiProxy.activeAddress ?: return ""
            return "socks5://${addr.first}:${addr.second}"
        }
        if (!isCPProxyEnabled(context)) return ""
        val type = getPrefs(context).getString("cp_type", "SOCKS5") ?: "SOCKS5"
        val host = getPrefs(context).getString("cp_host", "") ?: ""
        val port = getPrefs(context).getString("cp_port", "") ?: ""
        val user = getPrefs(context).getString("cp_user", "") ?: ""
        val pass = getPrefs(context).getString("cp_pass", "") ?: ""
        if (host.isEmpty()) return ""
        val auth = if (user.isNotEmpty()) "${pctEncodeUserInfo(user)}:${pctEncodeUserInfo(pass)}@" else ""
        val scheme = type.lowercase()
        val p = port.ifEmpty { if (scheme == "http" || scheme == "https") "8080" else "1080" }
        return "$scheme://$auth$host:$p"
    }

    /**
     * Percent-encodes a URL userinfo component (RFC 3986 unreserved characters
     * are kept, everything else becomes %XX of its UTF-8 bytes).
     *
     * The proxy URL is handed to tailscaled as ALL_PROXY/HTTPS_PROXY, and Go's
     * proxy.FromEnvironment falls back to a DIRECT connection whenever the URL
     * does not parse. A `/`, `?`, `#`, `@` or stray `%` in a password used to
     * turn the proxy off silently. java.net.URI is no help here: it leaves
     * those characters alone in userinfo because they are legal URI characters.
     */
    fun pctEncodeUserInfo(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (b in value.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '.' || ch == '_' || ch == '~') {
                sb.append(ch)
            } else {
                sb.append('%').append(Character.forDigit(c shr 4, 16).uppercaseChar()).append(Character.forDigit(c and 0xF, 16).uppercaseChar())
            }
        }
        return sb.toString()
    }

    /** Inverse of [pctEncodeUserInfo]; tolerant of plain (unencoded) input. */
    fun pctDecodeUserInfo(value: String): String {
        if (!value.contains('%')) return value
        val out = java.io.ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length + 0 && i + 2 <= value.length - 1) {
                val hex = value.substring(i + 1, i + 3)
                val byte = hex.toIntOrNull(16)
                if (byte != null) { out.write(byte); i += 3; continue }
            }
            out.write(ch.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return out.toString(Charsets.UTF_8.name())
    }

    // -------------------------------------------------------------------------
    // LAN exposure of the local proxies
    // -------------------------------------------------------------------------

    /**
     * When enabled, the SOCKS5 proxy, the outbound HTTP proxy and the local DNS
     * proxy bind to `0.0.0.0` instead of loopback, so other devices on the same
     * network can use this phone as a Tailscale gateway.
     */
    fun isLanAccessEnabled(context: Context): Boolean = getBoolean(context, "lan_access_enabled", false)

    fun setLanAccessEnabled(context: Context, enabled: Boolean) = setBoolean(context, "lan_access_enabled", enabled)

    const val DEFAULT_SOCKS5 = "127.0.0.1:48115"
    const val DEFAULT_DNS_PROXY = "127.0.0.1:1053"

    /**
     * The address a listener should actually bind to.
     *
     * The stored value stays whatever the user typed; the LAN choice is applied
     * here, at the moment the address is used. Rewriting the stored values on
     * toggle instead meant a listener the user had never touched — and so had no
     * stored value at all — was skipped and silently stayed on loopback, and any
     * later hand edit quietly opted that listener out again.
     *
     * An empty value means the listener is switched off and is left empty; a host
     * the user chose explicitly is never overridden.
     */
    private fun bindAddr(context: Context, key: String, default: String): String {
        val configured = getString(context, key, default)
        if (configured.isBlank()) return ""
        return NetAddr.rebind(configured, isLanAccessEnabled(context))
    }

    fun getSocks5BindAddr(context: Context): String = bindAddr(context, "socks5", DEFAULT_SOCKS5)
    fun getHttpProxyBindAddr(context: Context): String = bindAddr(context, "httpproxy", "")

    /**
     * Whether the HTTP proxy asks for the SOCKS5 proxy's user name and password (patch 41,
     * TS_HTTP_PROXY_AUTH). Off by default: Android's own proxy settings cannot send a password,
     * and the HTTP proxy asked for none before. Only with both of them set, as everywhere.
     */
    fun isHttpProxyAuthEnabled(context: Context): Boolean = getBoolean(context, "httpproxy_auth", false)

    /**
     * Why HTTP's Basic authentication cannot carry this user name and password, or null. The
     * daemon's own check (patch 41, checkProxyAuth): it would not start with them. SOCKS5 takes
     * them as they are, so this matters only while the HTTP proxy asks for them.
     */
    fun httpProxyAuthProblem(user: String, pass: String): HttpAuthProblem? = when {
        ':' in user -> HttpAuthProblem.COLON
        (user + pass).any { Character.isISOControl(it) } -> HttpAuthProblem.CONTROL
        else -> null
    }
    enum class HttpAuthProblem { COLON, CONTROL }
    fun getDnsProxyBindAddr(context: Context): String = bindAddr(context, "dns_proxy", DEFAULT_DNS_PROXY)

    fun parseProxyUri(uriStr: String): Map<String, String>? {
        try {
            val trimmed = uriStr.trim().split("#").first().trim()
            if (trimmed.isEmpty()) return null
            val regex = Regex("^(socks5|http|https)://(?:([^:@]+)(?::([^@]+))?@)?([^:]+):(\\d+)(?:/.*)?$", RegexOption.IGNORE_CASE)
            val matchResult = regex.matchEntire(trimmed)
            if (matchResult != null) {
                val scheme = matchResult.groups[1]?.value?.uppercase() ?: "SOCKS5"
                val user = pctDecodeUserInfo(matchResult.groups[2]?.value ?: "")
                val pass = pctDecodeUserInfo(matchResult.groups[3]?.value ?: "")
                val host = matchResult.groups[4]?.value ?: ""
                val port = matchResult.groups[5]?.value ?: ""
                return mapOf(
                    "type" to scheme,
                    "user" to user,
                    "pass" to pass,
                    "host" to host,
                    "port" to port
                )
            }
            val regexNoScheme = Regex("^(?:([^:@]+)(?::([^@]+))?@)?([^:]+):(\\d+)$")
            val matchNoScheme = regexNoScheme.matchEntire(trimmed)
            if (matchNoScheme != null) {
                val user = matchNoScheme.groups[1]?.value ?: ""
                val pass = matchNoScheme.groups[2]?.value ?: ""
                val host = matchNoScheme.groups[3]?.value ?: ""
                val port = matchNoScheme.groups[4]?.value ?: ""
                return mapOf(
                    "type" to "SOCKS5",
                    "user" to user,
                    "pass" to pass,
                    "host" to host,
                    "port" to port
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }

    fun buildProxyUri(type: String, host: String, port: String, user: String, pass: String): String {
        val scheme = type.lowercase()
        val auth = if (user.isNotEmpty()) "${pctEncodeUserInfo(user)}:${pctEncodeUserInfo(pass)}@" else ""
        return "$scheme://$auth$host:$port"
    }

    // Generic accessors for global settings
    fun getString(context: Context, key: String, default: String): String = getPrefs(context).getString(key, default) ?: default
    fun setString(context: Context, key: String, value: String) = getPrefs(context).edit().putString(key, value).apply()
    
    fun getBoolean(context: Context, key: String, default: Boolean): Boolean = getPrefs(context).getBoolean(key, default)
    fun setBoolean(context: Context, key: String, value: Boolean) = getPrefs(context).edit().putBoolean(key, value).apply()

    fun getLong(context: Context, key: String, default: Long): Long = getPrefs(context).getLong(key, default)
    fun setLong(context: Context, key: String, value: Long) = getPrefs(context).edit().putLong(key, value).apply()

    fun getCPField(context: Context, key: String, default: String = ""): String = getPrefs(context).getString("cp_$key", default) ?: default
    fun setCPField(context: Context, key: String, value: String) = getPrefs(context).edit().putString("cp_$key", value).apply()

    fun getAppTheme(context: Context): String {
        val theme = getString(context, KEY_APP_THEME, "system")
        if (theme == "amoled") {
            setAppTheme(context, "dark")
            setBoolean(context, "amoled_mode", true)
            return "dark"
        }
        return theme
    }
    fun setAppTheme(context: Context, theme: String) = setString(context, KEY_APP_THEME, theme)

    fun getThemePreset(context: Context): String = getString(context, KEY_THEME_PRESET, "default")
    fun setThemePreset(context: Context, preset: String) = setString(context, KEY_THEME_PRESET, preset)

    /** The scales Settings offers for the whole interface, in percent of the system's density. */
    val UI_SCALES = listOf(80, 90, 100, 110, 120)

    /** The interface scale in percent; 100 when unset or not one of [UI_SCALES]. Stored as a string, as everything here is. */
    fun getUiScale(context: Context): Int =
        getString(context, KEY_UI_SCALE, "100").toIntOrNull()?.takeIf { it in UI_SCALES } ?: 100
    fun setUiScale(context: Context, percent: Int) = setString(context, KEY_UI_SCALE, percent.toString())

    /** Settings → Sharing & access → Storage: how many Taildrive files download at once ([DownloadSlots]). */
    const val KEY_TAILDRIVE_PARALLEL = "taildrive_parallel_downloads"
    fun getTaildriveParallelDownloads(context: Context): Int = DownloadSlots.of(getPrefs(context).getString(KEY_TAILDRIVE_PARALLEL, null))
    fun setTaildriveParallelDownloads(context: Context, count: Int) = setString(context, KEY_TAILDRIVE_PARALLEL, count.toString())

    /**
     * Settings → Sharing & access → Storage: whether another app gets a Taildrive file it can seek
     * in (a proxy descriptor, every read a round trip through this app) or a stream from start to
     * end (a pipe, copies at full speed). Unset: seeking on a television, where Taildrive is for
     * films, a stream elsewhere.
     */
    const val KEY_TAILDRIVE_SEEKABLE = "taildrive_seekable"
    fun isTaildriveSeekable(context: Context): Boolean {
        val prefs = getPrefs(context)
        if (prefs.contains(KEY_TAILDRIVE_SEEKABLE)) return prefs.getBoolean(KEY_TAILDRIVE_SEEKABLE, false)
        return DeviceProfile.deviceClass(context) == DeviceClass.TV
    }
    fun setTaildriveSeekable(context: Context, on: Boolean) = setBoolean(context, KEY_TAILDRIVE_SEEKABLE, on)

    /** Settings → Appearance → Interface: what this device is taken for (core/DeviceProfile.kt); auto when unset. */
    const val KEY_DEVICE_OVERRIDE = "ui_device_override"
    fun getDeviceOverride(context: Context): DeviceOverride =
        DeviceOverride.fromId(getPrefs(context).getString(KEY_DEVICE_OVERRIDE, null))
    fun setDeviceOverride(context: Context, override: DeviceOverride) = setString(context, KEY_DEVICE_OVERRIDE, override.id)

    fun isDynamicColorEnabled(context: Context): Boolean = getBoolean(context, KEY_DYNAMIC_COLOR, true)
    fun setDynamicColorEnabled(context: Context, enabled: Boolean) = setBoolean(context, KEY_DYNAMIC_COLOR, enabled)

    /** How QR codes are drawn (ui/QrStyle.kt); rounded, in the theme's colours, when unset. */
    fun getQrStyle(context: Context): QrStyle = QrStyle(
        shape = QrShape.fromId(getPrefs(context).getString(KEY_QR_SHAPE, null)),
        palette = QrPalette.fromId(getPrefs(context).getString(KEY_QR_PALETTE, null))
    )
    fun setQrStyle(context: Context, style: QrStyle) =
        getPrefs(context).edit().putString(KEY_QR_SHAPE, style.shape.id).putString(KEY_QR_PALETTE, style.palette.id).apply()

    // -------------------------------------------------------------------------
    // TUN Mode (Android VpnService; native engine or hev-socks5-tunnel)
    // -------------------------------------------------------------------------

    internal fun saveTunnelMode(context: Context, mode: Int) {
        require(mode in 0..2)
        getPrefs(context).edit().apply {
            if (mode == 2 && isTunModeEnabled(context)) putBoolean("root_tun_enabled", true)
            putBoolean("tun_mode_enabled", mode == 1)
            putBoolean("root_mode_enabled", mode == 2)
        }.apply()
    }

    fun isTunModeEnabled(context: Context): Boolean = getBoolean(context, "tun_mode_enabled", false)
    fun setTunModeEnabled(context: Context, enabled: Boolean) = setBoolean(context, "tun_mode_enabled", enabled)

    private val DEFAULT_EXCLUDED_APPS = setOf(
        "ru.oneme.app",
        "com.vkontakte.android",
        "ru.vk.store.tv",
        "ru.nspk.mirpay",
        "ru.rostel",
        "com.avito.android"
    )

    /** Package names excluded from VPN tunnel (comma-separated). */
    fun getTunExcludedApps(context: Context): Set<String> {
        val prefs = getPrefs(context)
        if (!prefs.contains("tun_excluded_apps")) {
            val defaultStr = DEFAULT_EXCLUDED_APPS.joinToString(",")
            // Not chained: the preview renderer's editor returns null from
            // putString, and this getter runs while a screen is composed.
            val editor = prefs.edit()
            editor.putString("tun_excluded_apps", defaultStr)
            editor.apply()
            return DEFAULT_EXCLUDED_APPS
        }
        val raw = prefs.getString("tun_excluded_apps", "") ?: ""
        return if (raw.isEmpty()) emptySet() else raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }
    fun setTunExcludedApps(context: Context, apps: Set<String>) =
        setString(context, "tun_excluded_apps", apps.joinToString(","))

    /**
     * Which way the per-app list works in TUN mode: [TUN_APPS_EXCLUDE] (the default) keeps the
     * excluded apps out of a tunnel every other app goes through; [TUN_APPS_INCLUDE] sends only
     * the included apps through it. Two lists, so switching back and forth loses neither.
     * Android takes one or the other for a tunnel (Builder.addAllowedApplication or
     * addDisallowedApplication, never both). Root Mode's rules know exclusions only.
     */
    fun isTunAppsInclude(context: Context): Boolean = getString(context, KEY_TUN_APPS_MODE, TUN_APPS_EXCLUDE) == TUN_APPS_INCLUDE
    fun setTunAppsInclude(context: Context, include: Boolean) =
        setString(context, KEY_TUN_APPS_MODE, if (include) TUN_APPS_INCLUDE else TUN_APPS_EXCLUDE)

    /** The apps that alone go through the tunnel in [TUN_APPS_INCLUDE] mode; none at first. */
    fun getTunIncludedApps(context: Context): Set<String> {
        val raw = getString(context, KEY_TUN_INCLUDED_APPS, "")
        return if (raw.isEmpty()) emptySet() else raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }
    fun setTunIncludedApps(context: Context, apps: Set<String>) =
        setString(context, KEY_TUN_INCLUDED_APPS, apps.joinToString(","))

    const val KEY_TUN_APPS_MODE = "tun_apps_mode"
    const val KEY_TUN_INCLUDED_APPS = "tun_included_apps"
    const val TUN_APPS_EXCLUDE = "exclude"
    const val TUN_APPS_INCLUDE = "include"

    /** CIDR ranges excluded from VPN routing (comma-separated, e.g. "192.168.0.0/16,10.0.0.0/8"). */
    fun getTunExcludedCIDRs(context: Context): String = getString(context, "tun_excluded_cidrs", "192.168.0.0/16,10.0.0.0/8,172.16.0.0/12")

    /** TUN interface IP address (default "10.0.0.1/8"). */
    fun getTunAddress(context: Context): String = getString(context, "tun_address", "10.0.0.1/8")

    /** Whether to enable IPv6 routing in TUN mode. */
    /** Whether ALL IPv6 is routed through the tunnel. Off by default: see TunVpnService. */
    fun isTunIpv6Enabled(context: Context): Boolean = getBoolean(context, "tun_ipv6_enabled", false)

    /** Transparent mode, [TunTransparent]: off, under Android's lockdown (the default) or always. */
    fun getTunTransparent(context: Context): String = TunTransparent.resolve(getPrefs(context).getString("tun_transparent", null))

    /**
     * Native engine: a rebuilt device (exit node on or off, other subnet
     * routes) goes to the running daemon in place (patch 24); off, the daemon
     * is relaunched on it, as before the swap existed.
     */
    fun isTunSwapInPlace(context: Context): Boolean = getBoolean(context, "tun_swap_in_place", true)

    /**
     * TUN engine: "native" (tailscaled owns the VpnService device, the default)
     * or "hev" (hev-socks5-tunnel, the compatibility engine). Only an explicit
     * choice is ever stored; see [TunEngines.resolve].
     */
    fun getTunEngine(context: Context): String =
        TunEngines.resolve(getPrefs(context).getString("tun_engine", null))

    /**
     * Whether DNS reaches Tailscale through the app's own DNS proxy, which
     * answers from the fallback servers when Tailscale's resolver does not:
     * proxy mode (AdGuard and the like point at it) and the hev TUN engine.
     * Root routing and the native TUN engine hand the system's DNS to the
     * daemon directly, so there a failing resolver is a failing connection.
     */
    fun dnsHasFallback(context: Context): Boolean =
        !isRootModeEnabled(context) && !(isTunModeEnabled(context) && getTunEngine(context) == TunVpnService.ENGINE_NATIVE)

    @Serializable
    data class ProxyPreset(
        val name: String = "",
        val type: String = "",
        val host: String = "",
        val port: String = "",
        val user: String = "",
        val pass: String = ""
    )

    fun getCPPresets(context: Context): List<ProxyPreset> {
        val json = getPrefs(context).getString("cp_presets", null)
        if (json.isNullOrBlank()) return emptyList()
        return runCatching { AppJson.decodeFromString<List<ProxyPreset>>(json) }.getOrDefault(emptyList())
    }

    fun saveCPPresets(context: Context, presets: List<ProxyPreset>) {
        val json = AppJson.encodeToString(presets)
        getPrefs(context).edit().putString("cp_presets", json).apply()
    }

    // Tasker & Automation Settings
    fun isAutomationEnabled(context: Context): Boolean = getPrefs(context).getBoolean("automation_enabled", true)
    fun setAutomationEnabled(context: Context, enabled: Boolean) = getPrefs(context).edit().putBoolean("automation_enabled", enabled).apply()

    fun getAutomationSecret(context: Context): String = getPrefs(context).getString("automation_secret", "") ?: ""
    fun setAutomationSecret(context: Context, secret: String) = getPrefs(context).edit().putString("automation_secret", secret.trim()).apply()

    // Root Mode Settings
    fun isRootModeEnabled(context: Context): Boolean = getPrefs(context).getBoolean("root_mode_enabled", false)
    fun setRootModeEnabled(context: Context, enabled: Boolean) = getPrefs(context).edit().putBoolean("root_mode_enabled", enabled).apply()

    fun isRootTunEnabled(context: Context): Boolean = getPrefs(context).getBoolean("root_tun_enabled", true)
    fun setRootTunEnabled(context: Context, enabled: Boolean) = getPrefs(context).edit().putBoolean("root_tun_enabled", enabled).apply()

    fun shouldKillRootDaemonOnStop(context: Context): Boolean = getPrefs(context).getBoolean("root_kill_daemon_on_stop", true)
    fun setKillRootDaemonOnStop(context: Context, kill: Boolean) = getPrefs(context).edit().putBoolean("root_kill_daemon_on_stop", kill).apply()

    /**
     * Whether Root Mode redirects the whole device's port 53 to MagicDNS.
     *
     * Turning it off is the escape hatch for coexisting with another VPN or a
     * DNS filtering app: those own the system resolver, and a global redirect
     * takes their queries away from them.
     */
    /**
     * Whether the root daemon marks its own sockets as protected from other
     * VPNs. On by default: without it another VPN client on the phone swallows
     * the daemon's control and DERP connections and both tunnels stall.
     */
    fun isRootVpnBypassEnabled(context: Context): Boolean = getPrefs(context).getBoolean("root_vpn_bypass", true)
    fun setRootVpnBypassEnabled(context: Context, enabled: Boolean) = getPrefs(context).edit().putBoolean("root_vpn_bypass", enabled).apply()

    fun isRootDnsRedirectEnabled(context: Context): Boolean = getPrefs(context).getBoolean("root_dns_redirect", true)
    fun setRootDnsRedirectEnabled(context: Context, enabled: Boolean) = getPrefs(context).edit().putBoolean("root_dns_redirect", enabled).apply()

    /**
     * Whether Root Mode hands a local interface's own prefix back to the
     * platform when an accepted subnet route covers the same prefix.
     *
     * On by default: the pref-200 catch-all sends every locally generated
     * packet through the daemon's table, so a peer advertising the network this
     * device is sitting on would otherwise take the LAN with it. Off lets the
     * accepted route win.
     */
    fun isRootYieldLanEnabled(context: Context): Boolean = getPrefs(context).getBoolean("root_yield_lan", true)

    /**
     * Whether Root Mode takes the default route and the device's port 53 even
     * while another VPN client holds the phone.
     *
     * Off by default, and deliberately so: Android's own per-app VPN rules sit
     * below ours, so the exit-node catch-all and the DNS redirect capture the
     * other tunnel's apps as well and it never finds out. With this off, that
     * situation installs tailnet reachability only — tailnet addresses,
     * MagicDNS names and the loopback proxies keep working, exit nodes and
     * system-wide MagicDNS do not. Turning it on is the user accepting that
     * cost on behalf of the other app.
     */
    fun isRootTakeDeviceAnyway(context: Context): Boolean = getPrefs(context).getBoolean("root_take_device_anyway", false)
    fun setRootTakeDeviceAnyway(context: Context, enabled: Boolean) = getPrefs(context).edit().putBoolean("root_take_device_anyway", enabled).apply()

    /**
     * Whether Root Mode mirrors the active profile's state into `/data/adb/tailsocks/bfu`
     * (`0700 root:root`) so the `service.d` boot script can bring the tailnet up on FBE
     * devices before the first unlock (Direct Boot / BFU).
     *
     * Off by default: storing node keys outside Credential Encrypted storage weakens
     * lock-screen protection against physical access, so it stays device-local (not
     * exported in backups) and requires explicit user consent.
     */
    fun isRootDirectBootEnabled(context: Context): Boolean = getPrefs(context).getBoolean("root_direct_boot", false)
    fun setRootDirectBootEnabled(context: Context, enabled: Boolean) = getPrefs(context).edit().putBoolean("root_direct_boot", enabled).apply()

    /**
     * Records that the last routing apply yielded the default route and the
     * device-wide DNS redirect to another VPN.
     *
     * Written by the service, which is the only place that knows what actually
     * went onto the system, and read by the dashboard so the card and the exit
     * node row do not claim a tunnel that is not there. Like
     * `root_routing_installed` it describes *this* device right now, so it is
     * cleared whenever the rules are removed.
     */
    fun isRootRoutingYielded(context: Context): Boolean = getPrefs(context).getBoolean("root_routing_yielded", false)
    fun setRootRoutingYielded(context: Context, yielded: Boolean) =
        getPrefs(context).edit().putBoolean("root_routing_yielded", yielded).apply()

    /**
     * Records that the last routing apply was the scoped one: another VPN holds
     * the device, and the default route and the DNS redirect were taken only for
     * the apps that client leaves outside its own tunnel.
     *
     * This refines [isRootRoutingYielded] instead of replacing it. The yield flag
     * answers "did another VPN change what we installed", which is true here too;
     * this one answers "is the exit node carrying anything at all", and only the
     * two together tell the three cases apart. Like the other two markers it
     * describes *this* device right now, so it is cleared with the rules.
     */
    fun isRootRoutingShared(context: Context): Boolean = getPrefs(context).getBoolean("root_routing_shared", false)
    fun setRootRoutingShared(context: Context, shared: Boolean) =
        getPrefs(context).edit().putBoolean("root_routing_shared", shared).apply()

    /**
     * Records that firewall and policy-routing rules are currently installed on
     * the system.
     *
     * Cleanup must not depend on Root Mode still being switched on: the user can
     * turn it off, or the app can be killed, while the rules are live. This
     * marker survives both, so the rules can always be found and removed.
     */
    fun isRootRoutingInstalled(context: Context): Boolean = getPrefs(context).getBoolean("root_routing_installed", false)

    /**
     * Whether the last device-wide DNS apply found no IPv6 `nat` table to write
     * into, so the redirect covers IPv4 only. Recorded by [RootUtils] for the
     * diagnostics report; meaningless while Root Mode's DNS tier is off.
     */
    fun isRootDnsV6Unsupported(context: Context): Boolean = getPrefs(context).getBoolean("root_dns_v6_unsupported", false)
    fun setRootDnsV6Unsupported(context: Context, unsupported: Boolean) =
        getPrefs(context).edit().putBoolean("root_dns_v6_unsupported", unsupported).apply()
    fun setRootRoutingInstalled(context: Context, installed: Boolean) =
        getPrefs(context).edit().putBoolean("root_routing_installed", installed).apply()

    // -------------------------------------------------------------------------
    // Connection recovery
    // -------------------------------------------------------------------------

    /**
     * Restart the daemon automatically when it fails to reach a connected state,
     * or when it dies while the user still wants it running.
     */
    fun isAutoReconnectEnabled(context: Context): Boolean = getBoolean(context, "auto_reconnect", false)
    fun setAutoReconnectEnabled(context: Context, enabled: Boolean) = setBoolean(context, "auto_reconnect", enabled)

    /** How many automatic restarts to attempt before giving up (0 = unlimited). */
    fun getAutoReconnectAttempts(context: Context): Int =
        getString(context, "auto_reconnect_attempts", "3").toIntOrNull()?.coerceIn(0, 99) ?: 3

    /**
     * Periodically check that the service is still alive and revive it.
     * Complements START_STICKY, which does not cover OEM task killers.
     */
    fun isServiceWatchdogEnabled(context: Context): Boolean = getBoolean(context, "service_watchdog", true)
    fun setServiceWatchdogEnabled(context: Context, enabled: Boolean) = setBoolean(context, "service_watchdog", enabled)

    // -------------------------------------------------------------------------
    // In-app changelog ("What's new")
    // -------------------------------------------------------------------------

    /**
     * The BuildConfig.VERSION_NAME whose changelog the user has already seen.
     * Empty means the app has never been launched before (fresh install), so
     * the current version is recorded silently and nothing is shown.
     */
    fun getLastSeenChangelogVersion(context: Context): String = getString(context, "last_seen_changelog_version", "")
    fun setLastSeenChangelogVersion(context: Context, version: String) = setString(context, "last_seen_changelog_version", version)

    /** Show the changelog dialog once after the app has been updated. */
    /**
     * Where a link to a web page opens: "sheet" (the browser's partial tab over the app, the
     * default), "tab" (a full Custom Tab) or "browser" (the browser app). See ui/OpenLink.kt.
     */
    fun getLinkOpening(context: Context): String =
        getPrefs(context).getString("link_opening", null)?.takeIf { it in LINK_OPENINGS } ?: LINK_OPENINGS[0]
    fun setLinkOpening(context: Context, mode: String) {
        if (mode in LINK_OPENINGS) getPrefs(context).edit().putString("link_opening", mode).apply()
    }
    val LINK_OPENINGS = listOf("sheet", "tab", "browser")

    /** How many round trips a tap on a peer's ping (or "Ping all") measures. See ui/PeerPing.kt. */
    fun getPingCount(context: Context): Int =
        getPrefs(context).getInt("ping_count", PING_COUNTS[1]).takeIf { it in PING_COUNTS } ?: PING_COUNTS[1]
    fun setPingCount(context: Context, count: Int) {
        if (count in PING_COUNTS) getPrefs(context).edit().putInt("ping_count", count).apply()
    }
    val PING_COUNTS = listOf(1, 3, 5, 10, 20)

    val NETMON_INTERVALS = listOf(10, 30, 60)

    fun netmonMinutes(context: Context): Int =
        getPrefs(context).getInt("netmon_poll_minutes", 10).takeIf { it in NETMON_INTERVALS } ?: 10

    fun setNetmonMinutes(context: Context, minutes: Int) {
        require(minutes in NETMON_INTERVALS)
        getPrefs(context).edit().putInt("netmon_poll_minutes", minutes).apply()
    }

    /** The pause between two of those round trips, and between those of a held ping. */
    fun getPingIntervalMs(context: Context): Int =
        getPrefs(context).getInt("ping_interval_ms", PING_INTERVALS_MS[2]).takeIf { it in PING_INTERVALS_MS } ?: PING_INTERVALS_MS[2]
    fun setPingIntervalMs(context: Context, ms: Int) {
        if (ms in PING_INTERVALS_MS) getPrefs(context).edit().putInt("ping_interval_ms", ms).apply()
    }
    val PING_INTERVALS_MS = listOf(250, 500, 1000, 2000)

    /** How the connection card draws its round trips: "bars", "lines", "dashed" or "graph". */
    fun getPingStyle(context: Context): String =
        getPrefs(context).getString("ping_style", null)?.takeIf { it in PING_STYLES } ?: PING_STYLES[0]
    fun setPingStyle(context: Context, style: String) {
        if (style in PING_STYLES) getPrefs(context).edit().putString("ping_style", style).apply()
    }
    val PING_STYLES = listOf("bars", "lines", "dashed", "graph")

    fun isShowChangelogAfterUpdate(context: Context): Boolean = getBoolean(context, "show_changelog_after_update", true)
    fun setShowChangelogAfterUpdate(context: Context, enabled: Boolean) = setBoolean(context, "show_changelog_after_update", enabled)
    /** The row under a connected status card: device, peers online, exit node, relay. */
    /**
     * Whether the daemon's resolver may ask the fallback DNS servers when the tailnet's own
     * DNS fails (TS_DNS_RESCUE). On keeps the phone resolving through an outage; off is for
     * a tailnet whose DNS is a filter that must not be bypassed.
     */
    fun isDnsRescueEnabled(context: Context): Boolean = getBoolean(context, "dns_rescue", true)
    fun setDnsRescueEnabled(context: Context, on: Boolean) = setBoolean(context, "dns_rescue", on)
    /** Whether an offline exit node is taken off without asking; see ExitNodeGuard. */
    fun isExitNodeAutoDirect(context: Context): Boolean = getBoolean(context, "exit_node_auto_direct", false)
    fun setExitNodeAutoDirect(context: Context, on: Boolean) = setBoolean(context, "exit_node_auto_direct", on)
    fun isConnectionSummaryShown(context: Context): Boolean = getBoolean(context, "show_connection_summary", true)
    fun setConnectionSummaryShown(context: Context, shown: Boolean) = setBoolean(context, "show_connection_summary", shown)

    /** The devices this one manages, on the main screen (ui/ManagedOnMain.kt). */
    fun isManagedOnMainShown(context: Context): Boolean = getBoolean(context, "show_managed_on_main", true)
    fun setManagedOnMainShown(context: Context, shown: Boolean) = setBoolean(context, "show_managed_on_main", shown)

    /** Spacing in dp between blocks/tiles on the main screen. */
    const val KEY_MAIN_BLOCK_GAP = "main_block_gap"
    const val MAIN_BLOCK_GAP_MIN = 0
    const val MAIN_BLOCK_GAP_MAX = 24
    val MAIN_BLOCK_GAPS = listOf(0, 4, 8, 12, 16, 20, 24)
    fun getMainBlockGap(context: Context): Int =
        getPrefs(context).getInt(KEY_MAIN_BLOCK_GAP, 16).coerceIn(MAIN_BLOCK_GAP_MIN, MAIN_BLOCK_GAP_MAX)
    fun setMainBlockGap(context: Context, dp: Int) {
        getPrefs(context).edit().putInt(KEY_MAIN_BLOCK_GAP, dp.coerceIn(MAIN_BLOCK_GAP_MIN, MAIN_BLOCK_GAP_MAX)).apply()
    }

    /** Height in dp of an optional spacer block on the main screen. */
    const val KEY_MAIN_SPACER_HEIGHT = "main_spacer_height"
    const val MAIN_SPACER_MIN = 8
    const val MAIN_SPACER_MAX = 120
    val MAIN_SPACER_HEIGHTS = listOf(8, 16, 24, 40, 64, 96, 120)
    private fun spacerHeightKey(id: String): String =
        if (id == "spacer") KEY_MAIN_SPACER_HEIGHT else "${KEY_MAIN_SPACER_HEIGHT}_$id"
    fun getMainSpacerHeight(context: Context, id: String = "spacer"): Int =
        getPrefs(context).getInt(spacerHeightKey(id), 24).coerceIn(MAIN_SPACER_MIN, MAIN_SPACER_MAX)
    fun setMainSpacerHeight(context: Context, dp: Int, id: String = "spacer") {
        getPrefs(context).edit().putInt(spacerHeightKey(id), dp.coerceIn(MAIN_SPACER_MIN, MAIN_SPACER_MAX)).apply()
    }

    /** Home-screen launcher widget scale in percent (80..125, default 100). */
    const val KEY_WIDGET_SCALE_PCT = "widget_scale_pct"
    const val WIDGET_SCALE_MIN = 80
    const val WIDGET_SCALE_MAX = 125
    const val WIDGET_SCALE_STEP = 5
    fun getWidgetScalePct(context: Context): Int =
        getPrefs(context).getInt(KEY_WIDGET_SCALE_PCT, 100).coerceIn(WIDGET_SCALE_MIN, WIDGET_SCALE_MAX)
    fun setWidgetScalePct(context: Context, pct: Int) {
        getPrefs(context).edit().putInt(KEY_WIDGET_SCALE_PCT, pct.coerceIn(WIDGET_SCALE_MIN, WIDGET_SCALE_MAX)).apply()
        WidgetUpdates.request(context, force = true)
    }
    /**
     * Ask GitHub for a newer release on launch; see UPDATE_CHECK_DEFAULT. Never
     * where the updater is off (UpdateChannel) — a store installed the app —
     * whatever was stored before.
     */
    fun isUpdateCheckOnLaunch(context: Context): Boolean =
        UpdateChannel.selfUpdate(context) &&
            getBoolean(context, "update_check_on_launch", io.github.bropines.tailscaled.BuildConfig.UPDATE_CHECK_DEFAULT)
    fun setUpdateCheckOnLaunch(context: Context, enabled: Boolean) = setBoolean(context, "update_check_on_launch", enabled)
    /**
     * Whether the update check offers betas as well: builds of the next version that are
     * published before it, as pre-releases (docs/RELEASING.md). Off unless asked for; without
     * it only releases are offered, to a beta build too.
     */
    fun isBetaUpdates(context: Context): Boolean = getBoolean(context, "update_beta_channel", false)
    fun setBetaUpdates(context: Context, enabled: Boolean) = setBoolean(context, "update_beta_channel", enabled)

    // -------------------------------------------------------------------------
    // Settings export
    // -------------------------------------------------------------------------

    internal val layoutIntRanges = buildMap {
        put(KEY_WIDGET_SCALE_PCT, WIDGET_SCALE_MIN..WIDGET_SCALE_MAX)
        for (item in MainItem.entries.filter { it.isSpacer }) {
            put(spacerHeightKey(item.id), MAIN_SPACER_MIN..MAIN_SPACER_MAX)
        }
    }

    /**
     * The app-wide settings a plain-text profile export may carry.
     *
     * An allow-list rather than a deny-list: a key added later is left out of
     * backups until someone decides it belongs there, which is the safe default
     * for a file the user hands around. Deliberately absent:
     *
     *  - `automation_secret` — a shared secret, and the reason the whole
     *    `tailsocks_global` file is excluded from cloud backup and device
     *    transfer (res/xml/data_extraction_rules.xml). The Admin API token
     *    (Keystore-sealed in `admin_vault`) and the node keys (`files/states`) live outside this
     *    preference file and are likewise never exported.
     *  - `root_routing_installed`, `root_routing_yielded`, `root_routing_shared`
     *    — markers for the rules installed on *this* device right now; restoring
     *    them elsewhere would strand the cleanup and make the dashboard describe
     *    another phone's tunnels.
     *  - `root_take_device_anyway` — per-device consent to break whatever other
     *    VPN happens to run on *this* phone. A second device may have no other
     *    VPN, or one the user does not want disconnected, so the consent is
     *    given again there or not at all. `root_vpn_bypass` next to it is
     *    exported: it changes only whether our own daemon marks its sockets.
     *  - `taildrop_root_uri` — a SAF grant bound to this device and install.
     *  - `last_seen_changelog_version` — install-local bookkeeping.
     *  - `app_locale` — applied at attachBaseContext, so a restored value only
     *    takes effect after a restart and reads as a glitch until then.
     *  - `ui_device_override` — says what *this* device is taken for; a phone's
     *    backup restored on a television must not make it a phone, nor the
     *    other way round.
     */
    val EXPORTED_KEYS: Set<String> = setOf(
        // Local listeners
        "socks5", "socks5_user", "socks5_pass", "httpproxy", "httpproxy_auth",
        "dns_proxy", "dns_fallbacks", "doh_url", "dns_rescue", "lan_access_enabled",
        // Daemon behaviour
        "accept_routes", "accept_dns", "extra_args_raw", "detailed_logs", "auto_refresh",
        // Control-plane proxy and DPI bypass
        "cp_enabled", "cp_type", "cp_host", "cp_port", "cp_user", "cp_pass", "cp_presets",
        "cp_byedpi_enabled", "cp_byedpi_flags", "cp_byedpi_ipv6_disabled",
        // Lifecycle and recovery
        "force_bg", "sleep_wakeups", "auto_start", KEY_HIDE_FROM_RECENTS, "auto_reconnect", "auto_reconnect_attempts",
        "service_watchdog", "automation_enabled",
        // TUN mode
        "tun_mode_enabled", "tun_full_tunnel", "tun_excluded_apps", "tun_excluded_cidrs",
        "tun_apps_mode", "tun_included_apps",
        "tun_address", "tun_ipv6_enabled", "tun_engine", "tun_transparent", "tun_swap_in_place",
        // Root mode. "Ignore other VPNs" belongs here as much as the rest: it
        // decides how our own daemon marks its sockets, and dropping it silently
        // restored a device that yields where the exported one did not. The
        // take-the-device override is the one coexistence switch that stays
        // behind — see above.
        "root_mode_enabled", "root_tun_enabled", "root_kill_daemon_on_stop", "root_dns_redirect",
        "root_vpn_bypass", "root_yield_lan",
        // The devices in the system share sheet.
        KEY_SHARE_TARGETS, "file_send_method",
        // Taildrive downloads: how many at once. Where they go stays behind — it names a place on this device.
        KEY_TAILDRIVE_PARALLEL,
        // Taildrive in other apps: seekable or a stream.
        KEY_TAILDRIVE_SEEKABLE,
        // What an offline exit node does to the connection.
        "exit_node_auto_direct", ExitKillSwitch.KEY, ExitKillSwitch.KEY_ROOT, ExitKillSwitch.KEY_CGNAT, ExitKillSwitch.KEY_DNS,
        ExitKillSwitch.KEY_ALLOW,
        // Appearance
        "app_theme", "theme_preset", "dynamic_color", "amoled_mode", "show_changelog_after_update", "link_opening", "ping_count", "ping_interval_ms", "ping_style", "update_check_on_launch", "update_beta_channel", "show_connection_summary", "show_managed_on_main",
        "ui_scale", AppIcons.PREF, KEY_QR_SHAPE, KEY_QR_PALETTE
    ) + MainBlock.prefKeys + MainLayoutStore.KEY + Gestures.KEYS + layoutIntRanges.keys

    /** The exportable subset of the global preferences, as stored. */
    fun exportable(context: Context): Map<String, Any?> =
        getPrefs(context).all.filterKeys { it in EXPORTED_KEYS }

    /**
     * Applies global settings read back from an export.
     *
     * Only allow-listed keys are written, so a hand-edited file cannot inject an
     * automation secret or fake the routing marker, and a key the file does not
     * mention keeps its current value. Layout dimensions must be bounded integers.
     */
    fun importValues(context: Context, values: Map<String, Any>) {
        val editor = getPrefs(context).edit()
        for ((key, value) in values) {
            if (key !in EXPORTED_KEYS) continue
            val range = layoutIntRanges[key]
            if (range != null) {
                if (value is Int && value in range) editor.putInt(key, value)
                continue
            }
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
            }
        }
        editor.apply()
        if (KEY_WIDGET_SCALE_PCT in values) WidgetUpdates.request(context, force = true)
        // The launcher shows the restored icon now, not at the next start.
        if (AppIcons.PREF in values) AppIcons.reconcile(context)
        if (KEY_HIDE_FROM_RECENTS in values) TaskRecents.apply(context)
        if (KEY_SHARE_TARGETS in values && !isShareTargetsEnabled(context)) ShareTargets.clear(context)
    }
}


