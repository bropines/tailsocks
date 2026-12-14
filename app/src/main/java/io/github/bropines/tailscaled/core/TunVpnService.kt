package io.github.bropines.tailscaled.core

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import appctr.Appctr
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors

/**
 * TUN mode: the Android VpnService behind "VPN (TUN)", with two engines.
 *
 * Native (the default, [TunEngines]): the Builder gets what the daemon's router
 * would install — the node's own addresses, the tailnet ranges, accepted subnet
 * routes, the default route behind an exit node, MagicDNS — and a duplicate of
 * the fd goes to the bridge, which relaunches tailscaled with
 * `--tun=android-vpn` on it (patches 17–19). The daemon reads and writes the
 * device itself; DNS, split DNS and the exit node are its own.
 *
 * hev (the compatibility engine): the Builder gets a private gateway address and
 * the same routes, hev-socks5-tunnel reads the device and pushes every packet
 * into the daemon's SOCKS5 port, DNS at 100.100.100.100 included.
 *
 * Lifecycle:
 *  1. TailscaledService sends ACTION_START once the daemon is up (or before its
 *     first launch, on the native engine with cached addresses); the system
 *     sends [VpnService.SERVICE_INTERFACE] when TailSocks is the always-on VPN.
 *  2. Android fixes a VPN's routes at establish(), so a change in what the
 *     device must route rebuilds it. On the native engine the new device is
 *     established beside the old one and the running daemon moves onto it in
 *     place (Appctr.swapNativeTun, patch 24); only when it cannot is the
 *     daemon relaunched on it. [rebuildReason] is how the main service's tick
 *     notices changes that come from the tailnet rather than from a setting.
 *  3. ACTION_STOP or onRevoke() takes the device down.
 */
class TunVpnService : VpnService() {

    companion object {
        const val ACTION_START = "io.github.bropines.tailscaled.TUN_START"
        const val ACTION_STOP  = "io.github.bropines.tailscaled.TUN_STOP"
        /**
         * ACTION_STOP's extra: the daemon outlives the tunnel, so the native
         * engine's daemon is relaunched in userspace mode ([relaunchAfterTunStop]).
         * Absent means the caller tears the daemon down next.
         */
        const val EXTRA_DAEMON_STAYS = "daemon_stays"

        /** MagicDNS; hev carries it to the daemon over SOCKS5 UDP, the native engine answers it itself. */
        const val TUN_DNS_IP   = "100.100.100.100"

        /** hev's gateway / device address. */
        const val TUN_ADDR_V6  = "fd00::1"
        const val TUN_PREFIX_V6 = 64
        const val TUN_MTU      = 1500

        /** Native engine: tailscaled owns the device; Tailscale's default TUN MTU. */
        const val TUN_MTU_NATIVE = 1280
        const val TUN_DNS_IP_V6  = "fd7a:115c:a1e0::53"
        const val ENGINE_HEV     = TunEngines.HEV
        const val ENGINE_NATIVE  = TunEngines.NATIVE

        internal const val NOTIF_ID     = 2
        private const val TAG           = "TunVpnService"

        /**
         * True while a device is up. Lets TailscaledService skip ACTION_STOP
         * when there is nothing to stop: starting this VpnService just to stop
         * it again posted a foreground notification that stayed behind, and
         * did that on every stop for users who never use TUN.
         */
        @Volatile var isRunning = false
            private set

        /**
         * The native engine was asked to start before the node had addresses —
         * a first connect, a fresh login — and established nothing. The main
         * service's tick starts it again once the netmap is in; hev never
         * waits, it needs no addresses of the node.
         */
        @Volatile var waitingForAddresses = false
            private set

        // What the running device was built from, for [rebuildReason].
        @Volatile private var builtEngine: String? = null
        @Volatile private var builtSelfIps: List<String> = emptyList()
        @Volatile private var builtDefaultV4 = false
        @Volatile private var builtDefaultV6 = false
        @Volatile private var builtFullTunnel = false
        @Volatile private var builtTransparent = false
        @Volatile private var builtExclusions: List<TunRoutes.Cidr> = emptyList()
        @Volatile private var builtRoutes = ""
        /** The DNS search domains the device was given, comma-separated (see [searchDomainsNow]). */
        @Volatile private var builtSearchDomains = ""
        /** The last search domains the daemon answered with, for a start while it cannot answer. */
        private val searchDomains = TunSearchDomains()

        // Both JNI engines are process-wide. The queue must outlive a service
        // instance so that a new start waits for the previous engine's stop.
        private val executor = Executors.newSingleThreadExecutor()
        private val owner = TunOwner<TunVpnService>()
        @Volatile private var lastRouteCheckAt = 0L
        @Volatile private var lastRouteRebuildAt = 0L
        /** The routes revision ([DaemonEvents.revision]) the last check read. */
        @Volatile private var checkedRoutesRevision = 0L
        /** The last check found a change it had to hold back for the minimum gap. */
        @Volatile private var routeRebuildHeld = false

        /**
         * At most one route-driven rebuild per this long while a rebuild may cost
         * a daemon relaunch: an app connector can change its advertised routes
         * every few minutes. A settings change is not held back by this: it
         * sends its own start.
         */
        private const val ROUTE_REBUILD_MIN_GAP_MS = 5 * 60_000L

        /** The same gap while the native engine's last rebuild moved the daemon in place, which costs nothing. */
        private const val ROUTE_SWAP_MIN_GAP_MS = 30_000L

        /** The running service, for [lockdownOn]: Android answers that only to the VPN service itself. */
        @Volatile private var live: TunVpnService? = null

        /** Whether Android's always-on VPN has "Block connections without VPN" on for this app. */
        private fun lockdownOn(): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && runCatching { live?.isLockdownEnabled }.getOrNull() == true

        /**
         * Transparent mode ([TunTransparent]): the device takes all traffic
         * without an exit node, and what is not for the tailnet goes out
         * directly — on the native engine the daemon's netstack dials it (patch
         * 25, switched with the device it is handed), on hev the SOCKS5 proxy
         * does, as it always has. By default only under Android's lockdown,
         * which refuses every connection not routed into the VPN — without an
         * exit node, the whole internet. Off while an exit node carries it all.
         */
        private fun wantTransparent(context: Context, fullTunnel: Boolean): Boolean = !fullTunnel &&
            when (GlobalSettings.getTunTransparent(context)) {
                TunTransparent.ALWAYS -> true
                TunTransparent.LOCKDOWN -> lockdownOn()
                else -> false
            }

        /**
         * Another VPN app took the slot ([onRevoke]) while the connection is
         * wanted. The daemon runs on as a proxy, and the slot is not taken back
         * behind the user's back — a settings change leaves it — only by a start
         * they make (Connect, the always-on VPN, TUN mode switched on again).
         * Stored, so the main screen can say so.
         */
        fun isDisplaced(context: Context): Boolean = GlobalSettings.getBoolean(context, DISPLACED_PREF, false)

        fun setDisplaced(context: Context, displaced: Boolean) {
            if (isDisplaced(context) != displaced) GlobalSettings.setBoolean(context, DISPLACED_PREF, displaced)
        }

        const val DISPLACED_PREF = "tun_displaced"

        /** Whether the native engine's last rebuild moved the running daemon onto the new device. */
        @Volatile private var lastSwapWorked = false

        private const val SELF_IPS_PREF = "native_tun_self_ips"
        private const val ROUTES_PREF = "tun_offered_routes"

        private fun profilePrefs(context: Context, profileId: String) =
            context.getSharedPreferences("appctr_$profileId", Context.MODE_PRIVATE)

        /** The node's addresses from the last native start, per profile; lets the VPN come up before the daemon. */
        fun cachedSelfIps(context: Context): List<String> =
            cachedSelfIps(context, AccountManager.getActiveAccount(context).id)

        private fun cachedSelfIps(context: Context, profileId: String): List<String> =
            profilePrefs(context, profileId).getString(SELF_IPS_PREF, "")!!.split(",").map { it.trim() }.filter { it.isNotEmpty() }

        /** The subnet routes the tailnet offered when last asked, per profile; for a device built before the daemon answers. */
        private fun cachedOfferedRoutes(context: Context, profileId: String): List<TunRoutes.Cidr> =
            TunRoutes.decode(profilePrefs(context, profileId).getString(ROUTES_PREF, ""))

        private fun cacheOfferedRoutes(context: Context, profileId: String, routes: List<TunRoutes.Cidr>) {
            val encoded = TunRoutes.encode(routes)
            val prefs = profilePrefs(context, profileId)
            if (prefs.getString(ROUTES_PREF, "") != encoded) prefs.edit().putString(ROUTES_PREF, encoded).apply()
        }

        /**
         * Accept routes and use Tailscale DNS: the running daemon's prefs, which
         * the extra arguments may have changed, else the app's own settings.
         */
        private fun routePrefs(context: Context): Pair<Boolean, Boolean> {
            val live = if (Appctr.isRunning()) {
                runCatching { TunRoutes.daemonPrefs(Appctr.getPrefsJSON()) }.getOrNull()
            } else null
            return live ?: (GlobalSettings.getBoolean(context, "accept_routes", false) to
                GlobalSettings.getBoolean(context, "accept_dns", true))
        }

        /**
         * The subnet routes the tailnet offers this node, or none while it does
         * not accept them. Live from the daemon when it can answer, cached per
         * profile otherwise.
         */
        private fun offeredRoutesNow(context: Context, profileId: String, routeAll: Boolean): List<TunRoutes.Cidr> {
            if (!routeAll) return emptyList()
            val live = if (Appctr.isRunning()) {
                runCatching { TunRoutes.offeredRoutes(Appctr.getStatusFromAPI()) }.getOrNull()
            } else null
            if (live != null) {
                cacheOfferedRoutes(context, profileId, live)
                return live
            }
            return cachedOfferedRoutes(context, profileId)
        }

        /**
         * The DNS search domains for the device: the MagicDNS suffix and the
         * admin's search domains, while "Use Tailscale DNS" is on. Tailscale 1.106
         * no longer answers a one-word name such as `nas` at 100.100.100.100 — the
         * system is expected to add the search domain first, which it does only
         * for domains the device was given (Appctr.getSearchDomains). Live from
         * the daemon when it can answer, the last answer otherwise; null when the
         * daemon runs but could not be asked, so a check leaves the device alone.
         */
        private fun searchDomainsNow(profileId: String, corpDns: Boolean, fallback: Boolean): List<String>? =
            searchDomains.read(profileId, corpDns, fallback) {
                if (!Appctr.isRunning()) null
                else runCatching { Appctr.getSearchDomainsForProfile(profileId) }.getOrNull()
            }

        /** "Excluded IP ranges" that Android will actually apply: behind an exit node, on 13+. */
        private fun appliedExclusions(context: Context, fullTunnel: Boolean): List<TunRoutes.Cidr> {
            if (!fullTunnel || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyList()
            return GlobalSettings.getTunExcludedCIDRs(context).split(",").mapNotNull { TunRoutes.parse(it) }
        }

        /** Only the requested profile’s live addresses. */
        private fun selfIpsNow(profileId: String): List<String> =
            (try { Appctr.getSelfIPsForProfile(profileId) } catch (e: Exception) { "" })
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }

        /**
         * Why the device should be built again now, or null. Called from the
         * main service's refresh tick while the backend is Running; the caller
         * then sends ACTION_START, and the start compares everything again.
         *
         *  - a native start that waited for the node's addresses can go ahead;
         *  - the node's addresses are no longer the ones the device carries (a
         *    new login on the same profile);
         *  - the tailnet's accepted subnet routes changed — a router came or
         *    went, the user accepted routes — throttled, see the constants.
         *
         * Never while the VPN permission is missing: the prompt belongs to a
         * start the user made, not to a background tick. And never by
         * VpnService.prepare(), which takes the slot from another VPN app
         * (see [VpnConsent]): a device that is up holds the slot already, and a
         * start that waits goes ahead only with the consent given and no other
         * VPN up.
         */
        fun rebuildReason(context: Context): String? {
            if (!GlobalSettings.isTunModeEnabled(context) || GlobalSettings.isRootModeEnabled(context)) return null
            if (!ProxyState.isUserLetRunning(context)) return null
            val profileId = AccountManager.getActiveAccount(context).id
            if (waitingForAddresses) {
                if (VpnConsent.given(context) != true || VpnConsent.vpnUp(context)) return null
                return if (selfIpsNow(profileId).isNotEmpty()) "the node's addresses are known now" else null
            }
            if (!isRunning) return null
            if (builtEngine == ENGINE_NATIVE) {
                val live = selfIpsNow(profileId)
                if (live.isNotEmpty() && live.toSet() != builtSelfIps.toSet()) return "the node's addresses changed"
            }
            // Android's lockdown is switched in Android's settings, which tell
            // nobody: transparent mode follows it from here.
            val transparent = wantTransparent(context, builtFullTunnel)
            if (transparent != builtTransparent) {
                return if (transparent) "transparent mode is wanted now (Android's lockdown, or the setting)"
                else "transparent mode is no longer wanted"
            }
            val now = SystemClock.elapsedRealtime()
            val revision = DaemonEvents.revision.value.routes
            if (!tunRouteCheckDue(now, lastRouteCheckAt, revision, checkedRoutesRevision, routeRebuildHeld)) return null
            lastRouteCheckAt = now
            checkedRoutesRevision = revision
            routeRebuildHeld = false
            val (routeAll, corpDns) = routePrefs(context)
            val domains = searchDomainsNow(profileId, corpDns, fallback = false)?.joinToString(",")
            if (domains != null && domains != builtSearchDomains) {
                return "the DNS search domains changed ([$builtSearchDomains] -> [$domains])"
            }
            if (!routeAll && builtRoutes.isEmpty()) return null
            val offered = if (routeAll) {
                runCatching { TunRoutes.offeredRoutes(Appctr.getStatusFromAPI()) }.getOrNull() ?: return null
            } else emptyList()
            cacheOfferedRoutes(context, profileId, offered)
            val want = TunRoutes.encode(TunRoutes.forDevice(offered, builtDefaultV4, builtDefaultV6, builtExclusions))
            if (want == builtRoutes) return null
            val gap = if (builtEngine == ENGINE_NATIVE && lastSwapWorked) ROUTE_SWAP_MIN_GAP_MS else ROUTE_REBUILD_MIN_GAP_MS
            if (lastRouteRebuildAt != 0L && now - lastRouteRebuildAt < gap) {
                Log.i(TAG, "Accepted subnet routes changed; rebuilding after the minimum gap")
                routeRebuildHeld = true
                return null
            }
            lastRouteRebuildAt = now
            return "the accepted subnet routes changed ([$builtRoutes] -> [$want])"
        }

        // JNI interface (hev-socks5-tunnel)
        @JvmStatic external fun TProxyStartService(configPath: String, fd: Int): Int
        @JvmStatic external fun TProxyStopService()
        @JvmStatic external fun TProxyGetStats(): LongArray

        /** Whether libhev-socks5-tunnel loaded. Only the hev engine needs it. */
        var hevLoaded = false
            private set

        init {
            try {
                System.loadLibrary("hev-socks5-tunnel")
                hevLoaded = true
            } catch (e: LinkageError) {
                // UnsatisfiedLinkError when the .so is missing, but also
                // NoSuchMethodError when RegisterNatives in JNI_OnLoad cannot
                // find one of the Kotlin externals (an R8 keep-rule mismatch).
                // Either way the hev engine is unavailable; the native engine
                // does not use the library, and the whole app must not die just
                // because this class was touched during a stop.
                Log.e(TAG, "libhev-socks5-tunnel failed to load, the hev engine is unavailable: $e")
            }
        }
    }

    @Volatile private var latestStartId = 0
    private var currentProfileId: String? = null
    private var tunFd: ParcelFileDescriptor? = null
    private var currentExitNodeId: String? = null
    /** Whether the device carries the default route; the only exit-node fact the Builder knows. */
    private var currentFullTunnel: Boolean? = null
    private var currentEngine: String? = null
    /** Everything else the Builder was given (exclusions, IPv6, address, routes, DNS); a change means a rebuild. */
    private var currentBuilderInputs: String? = null
    /** Addresses the native device was established with; a restart reuses them, the daemon is down then. */
    private var nativeSelfIps: List<String> = emptyList()

    /** What a start has decided the device must look like. */
    private class Plan(
        val profileId: String,
        val engine: String,
        val exitNodeId: String,
        val routes: List<TunRoutes.Cidr>,
        /** Native only: whether the device's DNS is MagicDNS, see [startNativeTunInternal]. */
        val tailscaleDns: Boolean,
        /** All traffic into the device without an exit node; see [wantTransparent]. */
        val transparent: Boolean = false,
        /** DNS search domains for the device, see [searchDomainsNow]. */
        val searchDomains: List<String> = emptyList(),
    ) {
        val fullTunnel get() = exitNodeId.isNotEmpty()
    }

    /** The Builder's inputs beyond engine and default route, as one comparable string. */
    private fun builderInputs(plan: Plan): String = listOf(
        plan.profileId,
        GlobalSettings.getTunExcludedApps(this).sorted().joinToString(","),
        GlobalSettings.isTunAppsInclude(this).toString(),
        GlobalSettings.getTunIncludedApps(this).sorted().joinToString(","),
        GlobalSettings.getTunExcludedCIDRs(this),
        GlobalSettings.isTunIpv6Enabled(this).toString(),
        GlobalSettings.getTunAddress(this),
        TunRoutes.encode(plan.routes),
        plan.tailscaleDns.toString(),
        plan.transparent.toString(),
        plan.searchDomains.joinToString(","),
    ).joinToString("|")

    // -------------------------------------------------------------------------
    // Service lifecycle
    // -------------------------------------------------------------------------

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        // One card for the whole app: this service goes foreground on the main
        // service's notification id, so the two do not stack. On stop it detaches
        // instead of removing, leaving the card to the main service.
        val notification = TailscaledService.buildStatusNotification(this, TailscaledService.statusText(this, "Active"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                TailscaledService.MAIN_NOTIF_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(TailscaledService.MAIN_NOTIF_ID, notification)
        }
        // Drop the separate TUN card older builds left behind.
        (getSystemService(NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIF_ID)

        val action = intent?.action

        if (action != ACTION_STOP) {
            val refusal = startRefusal(action)
            if (refusal != null) {
                Log.w(TAG, "Not establishing the tunnel (${action ?: "restart"}): $refusal")
                if (action == VpnService.SERVICE_INTERFACE) {
                    runCatching { Appctr.logAndroid("WARN", "CORE", "Always-on VPN start ignored: $refusal") }
                }
                // The card is the main service's whenever it runs.
                stopForeground(if (Appctr.isRunning()) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            if (action == VpnService.SERVICE_INTERFACE) startCoreForAlwaysOn()
        }

        val daemonStays = intent?.getBooleanExtra(EXTRA_DAEMON_STAYS, false) == true
        executor.execute {
            if (live !== this) return@execute
            try {
                if (action == ACTION_STOP) {
                    waitingForAddresses = false
                    owner.release(this) {
                        stopTunInternal(relaunchDaemon = relaunchAfterTunStop(daemonStays, ProxyState.isUserLetRunning(this)))
                    }
                    finishCommand(startId)
                } else {
                    owner.claim(this) { previous -> previous.stopTunInternal(relaunchDaemon = false) }
                    if (!startTunInternal()) {
                        owner.release(this) { stopTunInternal() }
                        finishCommand(startId)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error processing action $action in background", e)
                owner.release(this) { stopTunInternal() }
                finishCommand(startId)
            }
        }
        return START_STICKY
    }

    /**
     * Why a start must not establish anything, or null when it may.
     *
     * A start from inside the app or a sticky restart needs the user to want
     * the connection: picking an exit node or editing the excluded apps sends
     * ACTION_START whenever TUN mode is on, and with the connection stopped
     * that raised a tunnel no daemon served — behind an exit node, a device-wide
     * black hole. The always-on start is the system acting on the user's own
     * standing order, so it counts as one (see [startCoreForAlwaysOn]); a mode
     * other than TUN is still not switched behind the user's back.
     */
    private fun startRefusal(action: String?): String? {
        if (!GlobalSettings.isTunModeEnabled(this)) return "TUN mode is off (proxy mode)"
        if (GlobalSettings.isRootModeEnabled(this)) return "Root mode routes the device instead"
        if (GlobalSettings.getTunEngine(this) == ENGINE_HEV && !hevLoaded) return "the hev engine's library did not load"
        if (action == VpnService.SERVICE_INTERFACE) return null
        return if (ProxyState.isUserLetRunning(this)) null else "the connection is stopped"
    }

    /**
     * Always-on VPN: Android starts this service at boot and whenever the user
     * picks TailSocks as the always-on VPN, without the main service. A device
     * with no daemon behind it carries nothing — with "Block connections without
     * VPN" it is the only network the phone has — so the connection is started
     * as if the user had tapped Connect. Repeating START on a running service is
     * harmless; it only refreshes the card.
     */
    private fun startCoreForAlwaysOn() {
        Log.i(TAG, "Started as the always-on VPN; starting the connection")
        ProxyState.setUserState(this, true)
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, TailscaledService::class.java).apply { action = "START_ACTION" }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Always-on: starting the main service failed: ${e.message}")
        }
    }

    private fun finishCommand(startId: Int) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (live !== this || latestStartId != startId) return@post
            stopForeground(if (ProxyState.isUserLetRunning(this)) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
        }
    }

    override fun onRevoke() {
        Log.i(TAG, "VPN permission revoked by system")
        val startId = latestStartId
        executor.execute {
            if (live !== this || latestStartId != startId) return@execute
            waitingForAddresses = false
            owner.release(this) { stopTunInternal() }
            if (ProxyState.isUserLetRunning(this)) setDisplaced(this, true)
            // VpnService's default onRevoke calls stopSelf unconditionally.
            finishCommand(startId)
        }
    }

    override fun onCreate() {
        super.onCreate()
        live = this
    }

    override fun onDestroy() {
        if (live === this) live = null
        executor.execute { owner.release(this) { stopTunInternal() } }
        super.onDestroy()
    }

    // -------------------------------------------------------------------------
    // Start / Stop Internal (Runs on executor thread)
    // -------------------------------------------------------------------------

    private fun startTunInternal(): Boolean {
        val profileId = AccountManager.getActiveAccount(this).id
        val profilePrefs = profilePrefs(this, profileId)
        val exitNodeId = profilePrefs.getString("exit_node_id", "") ?: ""

        val engine = GlobalSettings.getTunEngine(this)
        val wantFullTunnel = exitNodeId.isNotEmpty()
        val (routeAll, corpDns) = routePrefs(this)
        val exclusions = appliedExclusions(this, wantFullTunnel)
        val transparent = wantTransparent(this, wantFullTunnel)
        // The default routes the device will carry, per family; see the engines' builders.
        val defaultV4 = wantFullTunnel || transparent
        val defaultV6 = (wantFullTunnel || transparent) && GlobalSettings.isTunIpv6Enabled(this)
        val plan = Plan(
            profileId = profileId,
            engine = engine,
            exitNodeId = exitNodeId,
            routes = TunRoutes.forDevice(offeredRoutesNow(this, profileId, routeAll), defaultV4, defaultV6, exclusions),
            tailscaleDns = engine != ENGINE_NATIVE || corpDns,
            transparent = transparent,
            searchDomains = searchDomainsNow(profileId, corpDns, fallback = true).orEmpty(),
        )
        val wantInputs = builderInputs(plan)
        var knownIps = if (currentProfileId == profileId) nativeSelfIps else emptyList()
        // The native engine with a daemon up: the new device goes up beside the
        // old one and the daemon moves onto it, see [startNativeTunInternal].
        var replace = false
        if (tunFd != null) {
            // Android fixes a VPN's routes at establish(): the device must be
            // rebuilt when the default route comes or goes (exit node on/off), when
            // the engine changes, when the routes or the DNS it was given change,
            // or when the daemon's netmap disagrees with the addresses the device
            // was established from. Switching from one exit node to another
            // changes none of that — the daemon re-points WireGuard itself, the
            // tunnel stays up.
            val liveIps = if (currentEngine == ENGINE_NATIVE) selfIpsNow(profileId) else emptyList()
            val ipsChanged = liveIps.isNotEmpty() && liveIps.toSet() != nativeSelfIps.toSet()
            val inputsChanged = currentBuilderInputs != wantInputs
            if (currentFullTunnel == wantFullTunnel && currentEngine == engine && !ipsChanged && !inputsChanged) {
                if (currentExitNodeId != exitNodeId) Log.i(TAG, "Exit node '$currentExitNodeId' -> '$exitNodeId': routes unchanged, keeping the device")
                currentExitNodeId = exitNodeId
                return true
            }
            if (ipsChanged) knownIps = liveIps
            replace = currentProfileId == profileId && currentEngine == ENGINE_NATIVE && engine == ENGINE_NATIVE &&
                GlobalSettings.isTunSwapInPlace(this) &&
                runCatching { Appctr.isRunning() }.getOrDefault(false)
            Log.i(TAG, "TUN parameters changed (default route $currentFullTunnel -> $wantFullTunnel, engine '$currentEngine' -> '$engine', addresses ${if (ipsChanged) "changed" else "same"}, exclusions/IPv6/address/routes/DNS ${if (inputsChanged) "changed" else "same"}), ${if (replace) "replacing the device in place" else "restarting TUN interface"}...")
            if (!replace) stopTunInternal(nativeStartFollows = engine == ENGINE_NATIVE)
        }
        currentExitNodeId = exitNodeId
        currentProfileId = profileId
        currentFullTunnel = wantFullTunnel
        currentEngine = engine
        currentBuilderInputs = wantInputs

        val started = if (engine == ENGINE_NATIVE) startNativeTunInternal(plan, knownIps, replace) else startHevTunInternal(plan)
        if (!started) return false
        setDisplaced(this, false)
        builtEngine = engine
        builtSelfIps = if (engine == ENGINE_NATIVE) nativeSelfIps else emptyList()
        builtDefaultV4 = defaultV4
        builtDefaultV6 = defaultV6
        builtFullTunnel = wantFullTunnel
        builtTransparent = transparent
        builtExclusions = exclusions
        builtRoutes = TunRoutes.encode(plan.routes)
        builtSearchDomains = plan.searchDomains.joinToString(",")
        return true
    }

    /** hev-socks5-tunnel on a device with a private gateway address. Returns false when nothing was established. */
    private fun startHevTunInternal(plan: Plan): Boolean {
        val socksAddr = GlobalSettings.getString(this, "socks5", "127.0.0.1:48115")
        // The tunnel dials the proxy locally; a wildcard bind is reached via loopback.
        val socksHost = NetAddr.dialableHost(socksAddr)
        val socksPort = NetAddr.port(socksAddr) ?: 48115
        val mtu       = TUN_MTU
        val fullTunnel = plan.fullTunnel
        val excludedApps = GlobalSettings.getTunExcludedApps(this)
        val excludedCIDRs = GlobalSettings.getTunExcludedCIDRs(this)
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }

        val tunAddrRaw = GlobalSettings.getTunAddress(this)
        val (tunIp, tunPrefix) = hevAddress(tunAddrRaw) ?: run {
            Log.e(TAG, "Invalid HEV interface address")
            return false
        }

        // The tailnet's own IPv6 always rides the tunnel: the daemon carries it to
        // peers and it works. The world's IPv6 is a different promise — handing
        // Android a global route we cannot serve makes every AAAA-capable site
        // hang until it times out instead of quietly falling back to IPv4, which
        // is what happened on WSA behind an exit node. So ::/0 goes in only when
        // the user asks for it.
        val ipv6Enabled = true
        val ipv6DefaultRoute = GlobalSettings.isTunIpv6Enabled(this)

        // Build VPN interface.
        val builder = Builder()
            .setSession("TailSocks TUN")
            .setMtu(mtu)
            .addAddress(tunIp, tunPrefix)

        if (ipv6Enabled) {
            builder.addAddress(TUN_ADDR_V6, TUN_PREFIX_V6)
        }

        builder.addDnsServer(TUN_DNS_IP)
            .addRoute(TUN_DNS_IP, 32)  // route fake DNS IP through VPN
        applySearchDomains(builder, plan.searchDomains)

        // Routing mode. Transparent mode takes everything too: the SOCKS5 proxy
        // dials what is not for the tailnet directly, as it does for any app.
        // The world's IPv6 only on request here as well: hev accepts a TCP
        // connection before the proxy dials it, so an unreachable IPv6 fails
        // after the connect and an app never falls back to IPv4.
        if (fullTunnel || plan.transparent) {
            builder.addRoute("0.0.0.0", 0)
            if (ipv6DefaultRoute) {
                builder.addRoute("::", 0)
            }
            // Tailnet IPv6 still goes through us even when the world's does not.
            builder.addRoute("fd7a:115c:a1e0::", 48)
        } else {
            // Tailscale IPv4 space
            builder.addRoute("100.64.0.0", 10)
            if (ipv6Enabled) {
                // Tailscale IPv6 space
                builder.addRoute("fd7a:115c:a1e0::", 48)
            }
        }
        applySubnetRoutes(builder, plan.routes)

        applyCommon(builder)
        applyAppSplit(builder, excludedApps)
        applyRouteExclusions(builder, excludedCIDRs, fullTunnel)

        val fd = establishOrNull(builder) ?: return false
        tunFd = fd

        // Write hev-socks5-tunnel YAML config.
        val configFile = File(cacheDir, "tun.conf")
        val socksUser = GlobalSettings.getString(this, "socks5_user", "")
        val socksPass = GlobalSettings.getString(this, "socks5_pass", "")
        if (!writeHevConfig(configFile, socksHost, socksPort, mtu, socksUser, socksPass)) {
            try { fd.close() } catch (_: Exception) {}
            tunFd = null
            return false
        }

        // Start hev tunnel (JNI).
        Log.i(TAG, "Calling TProxyStartService JNI...")
        val result = TProxyStartService(configFile.absolutePath, fd.fd)
        if (result != 0) {
            Log.e(TAG, "HEV initialization failed ($result)")
            return false
        }
        isRunning = true
        waitingForAddresses = false
        Log.i(TAG, "TUN started (hev): socks=$socksAddr mtu=$mtu full=$fullTunnel transparent=${plan.transparent} subnets=${plan.routes.size}")
        return true
    }

    /**
     * What every device gets, whichever engine reads it.
     *
     * Not metered: a VPN of an app that targets Android 10+ is metered unless it
     * says otherwise, and with the device up every app on Wi-Fi would have been
     * told its network costs money — downloads held for "Wi-Fi only", sync
     * deferred. Unmetered here means "as metered as the networks underneath".
     */
    /**
     * The tailnet's DNS search domains, so `nas` is asked as `nas.<tailnet>.ts.net`
     * (see [searchDomainsNow]). A domain Android refuses is skipped, not the device.
     */
    private fun applySearchDomains(builder: Builder, domains: List<String>) {
        for (domain in domains) {
            try {
                builder.addSearchDomain(domain)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Search domain ignored: $domain (${e.message})")
            }
        }
        if (domains.isNotEmpty()) Log.i(TAG, "DNS search domains on the device: ${domains.joinToString(" ")}")
    }

    private fun applyCommon(builder: Builder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
    }

    /** establish(), with the refusals it can throw for a bad route or address turned into null. */
    private fun establishOrNull(builder: Builder): ParcelFileDescriptor? {
        val fd = try {
            builder.establish()
        } catch (e: RuntimeException) {
            Log.e(TAG, "establish() refused the device: $e")
            null
        }
        if (fd == null) Log.e(TAG, "Failed to establish VPN interface (no permission, or another VPN took it)")
        return fd
    }

    /**
     * Accepted subnet routes (see [TunRoutes]). An entry Android refuses is
     * skipped rather than costing the whole device.
     */
    private fun applySubnetRoutes(builder: Builder, routes: List<TunRoutes.Cidr>) {
        for (route in routes) {
            try {
                builder.addRoute(route.address(), route.bits)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Subnet route ignored: $route (${e.message})")
            }
        }
        if (routes.isNotEmpty()) Log.i(TAG, "Accepted subnet routes on the device: ${routes.joinToString(" ")}")
    }

    /**
     * The per-app split: only the chosen apps through the tunnel when the user asked for that
     * (Settings → Tunnel → apps, "Only the selected apps") and at least one of them is installed,
     * the exclusions otherwise. Android allows one kind per tunnel, never both. An include list
     * leaves our own packages out by itself — the daemon is our uid, and it must not route its
     * own traffic into the tunnel it carries.
     *
     * An include list with nothing installed on it falls back to the exclusions rather than
     * taking every app: Builder with no allowed app at all means all of them, the very
     * opposite of what was asked.
     */
    private fun applyAppSplit(builder: Builder, excludedApps: Set<String>) {
        if (GlobalSettings.isTunAppsInclude(this)) {
            val allowed = GlobalSettings.getTunIncludedApps(this)
                .filter { !it.startsWith("io.github.bropines.tailscaled") }
                .filter { pkg ->
                    try { builder.addAllowedApplication(pkg); true }
                    catch (e: PackageManager.NameNotFoundException) { Log.w(TAG, "Included app not found: $pkg"); false }
                }
            if (allowed.isNotEmpty()) {
                Log.i(TAG, "Only these apps go through the tunnel: ${allowed.joinToString(", ")}")
                return
            }
            Log.w(TAG, "Only-selected-apps mode with none of them installed: using the exclusions instead")
        }
        applyAppExclusions(builder, excludedApps)
    }

    /** Our own packages always bypass the tunnel (routing loop), then the user's list. */
    private fun applyAppExclusions(builder: Builder, excludedApps: Set<String>) {
        // Always exclude all TailSocks packages to avoid routing loops.
        val pm = packageManager
        try {
            // No flags: only the package names are read. GET_META_DATA made every
            // tunnel (re)build carry each installed app's metadata over binder.
            pm.getInstalledApplications(0).forEach { info ->
                if (info.packageName.startsWith("io.github.bropines.tailscaled")) {
                    try {
                        builder.addDisallowedApplication(info.packageName)
                        Log.i(TAG, "Automatically excluded TailSocks package: ${info.packageName}")
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to exclude package ${info.packageName}: ${e.message}")
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to query installed apps for auto-exclusion: ${e.message}")
            // Fallback to current packageName
            try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        }

        // User-defined app exclusions.
        for (pkg in excludedApps) {
            try { builder.addDisallowedApplication(pkg) }
            catch (e: PackageManager.NameNotFoundException) { Log.w(TAG, "Excluded app not found: $pkg") }
        }
    }

    /**
     * The "Excluded IP ranges" setting: subnets that keep going out through the
     * real network. Android can carve them out of the tunnel only since 13
     * (Builder.excludeRoute), and only when a route covers them — with the
     * default route behind an exit node. Without an exit node the tunnel only
     * takes the tailnet ranges and accepted subnet routes, so private subnets
     * already bypass it. An accepted subnet route inside a range is more
     * specific and still goes to the tailnet.
     */
    private fun applyRouteExclusions(builder: Builder, cidrs: List<String>, fullTunnel: Boolean) {
        if (cidrs.isEmpty() || !fullTunnel) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Log.w(TAG, "Excluded IP ranges need Android 13+, ignoring: $cidrs")
            return
        }
        for (cidr in cidrs) {
            try {
                val (addr, len) = cidr.split("/").let {
                    android.net.InetAddresses.parseNumericAddress(it[0].trim()) to
                        (it.getOrNull(1)?.trim()?.toInt() ?: if (it[0].contains(':')) 128 else 32)
                }
                builder.excludeRoute(android.net.IpPrefix(addr, len))
                Log.i(TAG, "Excluded IP range from the tunnel: $cidr")
            } catch (e: Exception) {
                Log.w(TAG, "Excluded IP range ignored: $cidr (${e.message})")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Native engine: tailscaled owns the device
    // -------------------------------------------------------------------------

    /**
     * Establishes the VPN with what the daemon's router would otherwise install
     * — the node's own addresses, the tailnet ranges, accepted subnet routes,
     * the default route behind an exit node, MagicDNS at 100.100.100.100 — and
     * hands a duplicate of the fd to the bridge, which relaunches tailscaled on
     * it (--tun=android-vpn). hev is not started. Returns false when nothing was
     * established.
     *
     * With [replace] the current device stays up while the new one is
     * established — Android takes the old one down at that moment — and the
     * running daemon moves onto the new one in place ([moveDaemonTo]); the old
     * fd is closed only after that. On false the old device is still
     * [tunFd], for the caller to stop.
     *
     * DNS: with "Use MagicDNS" (CorpDNS) off the daemon's resolver forwards nothing
     * (no routes, so every name outside the tailnet is SERVFAIL), so the device
     * then names no DNS server at all and Android resolves through the
     * underlying network, the way it does for any VPN without DNS.
     */
    private fun startNativeTunInternal(plan: Plan, knownIps: List<String>, replace: Boolean = false): Boolean {
        val selfIps = knownIps.ifEmpty { waitForSelfIps(plan.profileId) }
        if (selfIps.isEmpty()) {
            waitingForAddresses = true
            Log.w(TAG, "Native TUN: the node's addresses are unknown (no netmap yet); starting once it has them")
            Appctr.logAndroid("WARN", "CORE", "Native TUN: waiting for the node's addresses (not signed in, or no netmap yet)")
            return false
        }
        val fullTunnel = plan.fullTunnel
        val ipv6DefaultRoute = GlobalSettings.isTunIpv6Enabled(this)
        val hasV6 = selfIps.any { ':' in it }

        val builder = Builder()
            .setSession("TailSocks TUN (native)")
            .setMtu(TUN_MTU_NATIVE)
        for (ip in selfIps) {
            builder.addAddress(ip, if (':' in ip) 128 else 32)
        }
        if (plan.tailscaleDns) {
            builder.addDnsServer(TUN_DNS_IP)
            if (hasV6) builder.addDnsServer(TUN_DNS_IP_V6)
            applySearchDomains(builder, plan.searchDomains)
        }
        if (fullTunnel || plan.transparent) {
            // The world's IPv6 only on request, behind an exit node and in
            // transparent mode alike: a route Android is handed makes apps try
            // IPv6 first, and on a network without it they wait on every site.
            builder.addRoute("0.0.0.0", 0)
            if (ipv6DefaultRoute) builder.addRoute("::", 0)
            builder.addRoute("fd7a:115c:a1e0::", 48)
        } else {
            builder.addRoute("100.64.0.0", 10)
            builder.addRoute("fd7a:115c:a1e0::", 48)
        }
        applySubnetRoutes(builder, plan.routes)
        applyCommon(builder)
        applyAppSplit(builder, GlobalSettings.getTunExcludedApps(this))
        applyRouteExclusions(builder, GlobalSettings.getTunExcludedCIDRs(this)
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }, fullTunnel)

        val old = if (replace) tunFd else null
        val fd = establishOrNull(builder) ?: return false
        val err = if (old != null) moveDaemonTo(fd, plan.transparent) else relaunchDaemonOn(fd, plan.transparent)
        if (err.isNotEmpty()) {
            Log.e(TAG, "Native TUN: the bridge refused the device: $err")
            Appctr.logAndroid("ERROR", "CORE", "Native TUN: $err")
            try { fd.close() } catch (_: Exception) {}
            tunFd = old
            return false
        }
        tunFd = fd
        if (old != null) {
            // The daemon and the bridge have let go of their copies: this was the
            // last one, and closing it removes the old interface.
            try { old.close() } catch (e: Exception) { Log.w(TAG, "Native TUN: closing the previous device: ${e.message}") }
        }
        isRunning = true
        waitingForAddresses = false
        nativeSelfIps = selfIps
        profilePrefs(this, plan.profileId).edit().putString(SELF_IPS_PREF, selfIps.joinToString(",")).apply()
        Log.i(TAG, "Native TUN started: addrs=$selfIps full=$fullTunnel transparent=${plan.transparent} subnets=${plan.routes.size} dns=${plan.tailscaleDns} mtu=$TUN_MTU_NATIVE")
        return true
    }

    /** The bridge relaunches the daemon on [fd]'s device, transparent when [egress]. "" when it took it. */
    private fun relaunchDaemonOn(fd: ParcelFileDescriptor, egress: Boolean): String = try {
        Appctr.setNativeTun(fd.dup().detachFd(), egress)
    } catch (e: Exception) {
        "hand-over failed: $e"
    }

    /**
     * The running daemon moves onto [fd]'s device without a restart; when it
     * cannot — an older daemon, a refused device, no answer — it is relaunched
     * on it, as before the swap existed. "" when one of the two took it.
     */
    private fun moveDaemonTo(fd: ParcelFileDescriptor, egress: Boolean): String {
        val swapErr = try {
            Appctr.swapNativeTun(fd.dup().detachFd(), egress)
        } catch (e: Exception) {
            "hand-over failed: $e"
        }
        lastSwapWorked = swapErr.isEmpty()
        if (swapErr.isEmpty()) {
            Log.i(TAG, "Native TUN: the daemon moved to the new device in place")
            return ""
        }
        Log.w(TAG, "Native TUN: the daemon could not move in place ($swapErr); relaunching it on the new device")
        Appctr.logAndroid("WARN", "CORE", "Native TUN: in-place device swap failed ($swapErr); relaunching the daemon")
        return relaunchDaemonOn(fd, egress)
    }

    /**
     * With a daemon up, the netmap brings the addresses within moments — wait for
     * it. Without one (the VPN is being established before the first daemon
     * start) fall back to the addresses cached from the last native run.
     */
    private fun waitForSelfIps(profileId: String, timeoutMs: Long = 8000L): List<String> {
        val daemonUp = try { Appctr.isRunning() } catch (e: Exception) { false }
        if (!daemonUp) {
            val ips = cachedSelfIps(this, profileId)
            if (ips.isNotEmpty()) Log.i(TAG, "Native TUN: no daemon yet, using the cached addresses $ips")
            return ips
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val ips = selfIpsNow(profileId)
            if (ips.isNotEmpty() || System.currentTimeMillis() >= deadline) return ips
            try { Thread.sleep(250) } catch (_: InterruptedException) { return emptyList() }
        }
    }

    /**
     * nativeStartFollows: this stop is the first half of a restart into the
     * native engine. The daemon is then stopped once and started once, on the
     * new device, by the SetNativeTun that follows — instead of a relaunch in
     * userspace mode in between and a second one right after.
     *
     * relaunchDaemon: with the native engine, the daemon is started again in
     * userspace mode once the device is gone. Its default keeps the daemon for
     * as long as the connection is wanted (a revoke by another VPN app, a
     * failed replacement); ACTION_STOP says explicitly, because the main
     * service's restart, recovery and stops kill the daemon right after.
     */
    private fun stopTunInternal(
        nativeStartFollows: Boolean = false,
        relaunchDaemon: Boolean = ProxyState.isUserLetRunning(this),
    ) {
        Log.i(TAG, "Stopping TUN...")
        isRunning = false
        builtEngine = null
        builtSelfIps = emptyList()
        builtRoutes = ""
        builtSearchDomains = ""

        // Stop the native tunnel first, then close the fd. The lwip task keeps
        // read()/write()ing the raw fd number until TProxyStopService joins its
        // thread; closing the fd before that frees the number for immediate reuse
        // by another thread (the Go daemon opens sockets constantly), so the
        // tunnel would read and write an unrelated socket.
        if (currentEngine == ENGINE_NATIVE) {
            // tailscaled holds its own copy of the device. For a restart into
            // the native engine the bridge only stops the daemon; otherwise it
            // relaunches it in userspace mode when the daemon is to outlive
            // the tunnel (relaunchDaemon).
            try {
                if (nativeStartFollows) Appctr.releaseNativeTunForSwap()
                else Appctr.clearNativeTun(relaunchDaemon)
            } catch (e: Exception) {
                Log.w(TAG, "Native TUN: releasing the device failed: $e")
            }
        } else if (hevLoaded && currentEngine == ENGINE_HEV && tunFd != null) {
            try {
                Log.d(TAG, "Calling TProxyStopService JNI...")
                TProxyStopService()
                Log.i(TAG, "TProxyStopService completed successfully")
            } catch (e: Exception) {
                Log.e(TAG, "Error in TProxyStopService: ${e.message}")
            }
        }

        try {
            tunFd?.close()
            Log.d(TAG, "tunFd closed")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to close tunFd: ${e.message}")
        }
        tunFd = null

        currentEngine = null
        currentProfileId = null
        nativeSelfIps = emptyList()
        currentBuilderInputs = null
        // Only finishCommand may detach the notification. A rebuild keeps it.
        Log.i(TAG, "TUN service stop sequence completed")
    }

    // -------------------------------------------------------------------------
    // hev config writer
    // -------------------------------------------------------------------------

    /**
     * Writes a minimal hev-socks5-tunnel YAML config.
     * We exclude mapdns section so DNS queries on 100.100.100.100:53 are routed
     * natively through SOCKS5 UDP association to Tailscale daemon, returning
     * real IPs and supporting Split Tunnel seamlessly.
     */
    private fun writeHevConfig(
        file: File,
        socksHost: String,
        socksPort: Int,
        mtu: Int,
        user: String,
        pass: String,
    ): Boolean {
        return try {
            file.createNewFile()
            FileOutputStream(file, false).use { fos ->
                fos.write(HevConfig.text(socksHost, socksPort, mtu, user, pass).toByteArray())
            }
            Log.d(TAG, "hev config written: ${file.absolutePath}")
            true
        } catch (e: IOException) {
            Log.e(TAG, "Failed to write hev config: ${e.message}")
            false
        }
    }
}

/**
 * The hev-socks5-tunnel YAML [TunVpnService] writes for the compatibility engine.
 * Every string goes out as a single-quoted scalar through [quoted]: the SOCKS5
 * credentials are free text from Settings, and written verbatim a password with
 * a `'` in it produced a config that failed to parse (or parsed into something
 * else), and the hev engine did not start.
 */
internal object HevConfig {
    /**
     * A minimal config. The mapdns section is left out so DNS queries on
     * 100.100.100.100:53 are routed natively through the SOCKS5 UDP association
     * to the daemon, returning real IPs and supporting Split Tunnel.
     */
    fun text(socksHost: String, socksPort: Int, mtu: Int, user: String, pass: String): String {
        var cfg = """
tunnel:
  mtu: $mtu

socks5:
  address: ${quoted(socksHost)}
  port: $socksPort
  udp: 'udp'
""".trimIndent()

        if (user.isNotEmpty() && pass.isNotEmpty()) {
            cfg += "\n  username: ${quoted(user)}\n  password: ${quoted(pass)}\n"
        }
        return cfg
    }

    /**
     * A YAML single-quoted scalar: the only escape inside one is `''` for a
     * quote. Line breaks are dropped rather than folded — no host, user or
     * password legitimately holds one, and inside a quoted scalar YAML would
     * turn it into a space.
     */
    fun quoted(value: String): String =
        "'" + value.replace("\r", "").replace("\n", "").replace("'", "''") + "'"
}
