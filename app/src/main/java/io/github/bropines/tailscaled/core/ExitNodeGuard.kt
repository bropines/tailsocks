package io.github.bropines.tailscaled.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import appctr.Appctr
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.models.PeerData
import io.github.bropines.tailscaled.ui.MainActivity

/**
 * Watches the selected exit node and says so when it drops off the tailnet.
 *
 * An exit node that goes offline takes the device's internet with it — the
 * daemon keeps routing into it, which is the point of an exit node and looks
 * exactly like a dead network. The service asks here whether the node is still
 * online — as the coordination server reports it, and only while this device is
 * itself in touch with that server — when the daemon's change events say
 * something that could change the answer did (ServiceEventRefresher, with
 * [check]; which event reads in which [Watch] is ServiceRefreshPlan.kt's
 * [exitNodeGuardReads]). After [OFFLINE_GRACE_MS] of "no" a
 * notification names the node and offers two ways out:
 *
 * - **Go direct until it's back** — the exit node is taken off and remembered
 *   as *paused*. The guard keeps looking for it and selects it again the moment
 *   the coordination server reports it online, with nothing for the person to
 *   remember.
 * - **Turn off exit node** — an ordinary "None".
 *
 * Nothing is done without that tap: going direct shows the device's own
 * address to the internet, which is not this code's call to make for someone
 * who picked an exit node to hide it. Settings → Account has a switch that
 * gives the tap in advance, off by default.
 *
 * The pause is the active profile's and survives a restart; any exit-node
 * choice made anywhere else ([ExitNodeApply.select]) ends it.
 */
object ExitNodeGuard {
    private const val TAG = "ExitNodeGuard"
    private const val CHANNEL = "exit_node_guard"
    private const val NOTIF_ID = 0x7E60

    const val ACTION_DIRECT = "io.github.bropines.tailscaled.EXIT_GUARD_DIRECT"
    const val ACTION_OFF = "io.github.bropines.tailscaled.EXIT_GUARD_OFF"
    const val ACTION_FORGET = "io.github.bropines.tailscaled.EXIT_GUARD_FORGET"

    internal const val KEY_PAUSED_ID = "exit_node_paused_id"
    internal const val KEY_PAUSED_IP = "exit_node_paused_ip"
    internal const val KEY_PAUSED_NAME = "exit_node_paused_name"

    /** How long the node must stay offline before anyone is told: the coordination
     *  server flips the flag on a reconnect too, and a blip is not an outage. */
    internal const val OFFLINE_GRACE_MS = 20_000L

    enum class Step {
        /** No exit node and none paused, or the node is online: nothing to say. */
        QUIET,
        /** Offline, but not for long enough yet. */
        WAIT,
        /** Offline past the grace: tell the person. */
        WARN,
        /** A paused node is still away. */
        STAY_PAUSED,
        /** A paused node is online again: select it. */
        RESTORE,
    }

    /**
     * Where the guard stands, from the profile's choice and what it last read. Decides
     * which daemon events are worth a full status read and when the next timed look is
     * due (ServiceRefreshPlan.kt: [exitNodeGuardReads], [exitNodeGuardNextLookMs]).
     */
    enum class Watch {
        /** No exit node selected and none paused: nothing to watch, nothing is read. */
        IDLE,
        /**
         * A node is selected, but no read has judged it yet: none since the service
         * started, the profile changed or a node was selected after none, or the last
         * one had no netmap or found this device out of touch with the coordination
         * server.
         */
        UNJUDGED,
        /** The selected node was online at the last read. */
        WATCHING,
        /** The selected node is offline and the grace is running. */
        TIMING,
        /** The selected node is offline past the grace and the person was told. */
        WARNED,
        /** No node selected; a paused one is waited for. */
        PAUSED,
    }

    /**
     * What one [check] found: where the guard stands after it, whether it read the
     * status, and how long the selected node has been seen offline (0 while it is not).
     */
    data class Look(val watch: Watch, val read: Boolean, val offlineForMs: Long)

    /**
     * Where the guard stands, as a plain function of what it holds: the stored choice
     * ([selectedId], [pausedId]), whether the last read could judge the selected node,
     * whether an outage is being timed, and whether it was already told.
     */
    internal fun watch(selectedId: String, pausedId: String, judged: Boolean, timing: Boolean, warned: Boolean): Watch = when {
        selectedId.isNotEmpty() -> when {
            !judged -> Watch.UNJUDGED
            !timing -> Watch.WATCHING
            warned -> Watch.WARNED
            else -> Watch.TIMING
        }
        pausedId.isNotEmpty() -> Watch.PAUSED
        else -> Watch.IDLE
    }

    /**
     * What a look does, from what it read. [online] is the flag of the node in
     * question — the selected one, or the paused one while nothing is selected —
     * and null when the netmap does not list it at all, which is as offline as
     * a node gets. [offlineForMs] is how long the selected node has been seen
     * offline, this look included.
     */
    internal fun step(selectedId: String, pausedId: String, online: Boolean?, offlineForMs: Long): Step = when {
        selectedId.isNotEmpty() -> when {
            online == true -> Step.QUIET
            offlineForMs >= OFFLINE_GRACE_MS -> Step.WARN
            else -> Step.WAIT
        }
        pausedId.isNotEmpty() -> if (online == true) Step.RESTORE else Step.STAY_PAUSED
        else -> Step.QUIET
    }

    /** The name a notification calls a node by: its host name, else the first label of its DNS name. */
    internal fun displayName(peer: PeerData?, fallback: String): String =
        peer?.hostName?.takeIf { it.isNotBlank() }
            ?: peer?.dnsName?.substringBefore('.')?.takeIf { it.isNotBlank() }
            ?: fallback

    /** When the selected node was first seen offline in this outage; 0 while it is not. */
    @Volatile private var offlineSince = 0L
    /** The node the offline warning was posted for, so one outage is one notification. */
    @Volatile private var warnedFor = ""
    // A failover can change the selected node without ever passing through None.
    private var observedId = ""
    /** The node the "going direct" notification is up for. */
    @Volatile private var pausedShownFor = ""
    /** The profile all of the above is about; another one starts from nothing. */
    @Volatile private var watchedProfile = ""
    /**
     * Whether the last read could judge the selected node: there was a netmap and this
     * device was in touch with the coordination server. False until the first such read
     * of a run, a profile or a selection, so that one is never skipped ([Watch.UNJUDGED]).
     */
    @Volatile private var judged = false

    /** A look and the notification's buttons both change the choice; one at a time. */
    private val lock = Any()

    /**
     * One look, from the service's event refresher while the backend is Running and a
     * network is up. Reads the full status — a LocalAPI round trip and a decode of the
     * whole tailnet, hundreds of peers with Mullvad — only when [mayRead] says the guard's
     * current [Watch] calls for it; free otherwise, and always free while no exit node is
     * selected or paused. Nothing is posted once [current] turns false (a teardown began).
     * Blocking — call it off the main thread.
     */
    fun check(context: Context, mayRead: (Watch) -> Boolean, current: () -> Boolean = { true }): Look {
        val app = context.applicationContext
        val profile = AccountManager.getActiveAccount(app).id
        if (profile != watchedProfile) synchronized(lock) {
            // Another profile's outage, pause and notification are not this one's.
            watchedProfile = profile
            offlineSince = 0L
            judged = false
            dismiss(app)
        }
        val prefs = AccountManager.profilePrefs(app, profile)
        val before = synchronized(lock) {
            val selectedId = prefs.getString("exit_node_id", "").orEmpty()
            val pausedId = prefs.getString(KEY_PAUSED_ID, "").orEmpty()
            if (selectedId != observedId) {
                observedId = selectedId
                judged = false
                offlineSince = 0L
                if (warnedFor.isNotEmpty()) dismiss(app)
            }
            val w = watch(selectedId, pausedId, judged, offlineSince != 0L, warnedFor.isNotEmpty() && warnedFor == selectedId)
            if (w == Watch.IDLE) {
                if (warnedFor.isNotEmpty() || pausedShownFor.isNotEmpty()) dismiss(app)
                offlineSince = 0L
                // A node selected after none is judged afresh.
                judged = false
            }
            w
        }
        if (before == Watch.IDLE || !mayRead(before)) return Look(before, false, offlineFor(System.currentTimeMillis()))

        val now = System.currentTimeMillis()
        val status = DaemonStatus.readOrNull()
        val peers = status?.peers
        // No netmap yet, or no status at all: that says nothing about the node.
        // "Online" is what the coordination server last said. A daemon that
        // started from its cached netmap, or lost the server on the way, holds
        // yesterday's answer: a node that was offline then would be reported
        // dead over a working tunnel. Judge only while this node hears the server.
        val judgeable = !peers.isNullOrEmpty() && status.self?.online == true

        synchronized(lock) {
            // Read again: a button may have changed the choice while the status was fetched.
            val selectedId = prefs.getString("exit_node_id", "").orEmpty()
            val pausedId = prefs.getString(KEY_PAUSED_ID, "").orEmpty()
            if (profile != AccountManager.activeId(app) || selectedId != observedId) {
                return Look(Watch.UNJUDGED, true, 0)
            }
            if (!judgeable) {
                // An unanswered status says nothing and changes nothing: the outage's
                // clock runs on and the watch stays where it was. A server out of touch
                // restarts the clock, as its "offline" cannot be trusted, and the next
                // read is the one that judges again.
                if (!peers.isNullOrEmpty()) {
                    offlineSince = 0L
                    judged = false
                }
                // Either way the next look is the fallback's, not the grace's: a status that
                // did not answer must not be asked again at once.
                val w = watch(selectedId, pausedId, judged, offlineSince != 0L, warnedFor == selectedId && selectedId.isNotEmpty())
                return Look(if (w == Watch.IDLE || w == Watch.PAUSED) w else Watch.UNJUDGED, true, offlineFor(now))
            }
            judged = true
            if (!current()) return Look(watch(selectedId, pausedId, true, offlineSince != 0L, warnedFor == selectedId && selectedId.isNotEmpty()), true, offlineFor(now))
            val watchedId = selectedId.ifEmpty { pausedId }
            val peer = peers.values.firstOrNull { it.id == watchedId }
            if (selectedId.isNotEmpty() && peer?.online != true) {
                if (offlineSince == 0L) offlineSince = now
            } else {
                offlineSince = 0L
            }
            val offlineFor = offlineFor(now)

            when (step(selectedId, pausedId, peer?.online, offlineFor)) {
                Step.QUIET -> if (warnedFor.isNotEmpty() || pausedShownFor.isNotEmpty()) dismiss(app)
                Step.WAIT -> Unit
                Step.WARN -> if (warnedFor != selectedId) {
                    val ip = prefs.getString("exit_node_ip", "").orEmpty()
                    val name = displayName(peer, ip)
                    Log.i(TAG, "Exit node $name has been offline for ${offlineFor / 1000} s")
                    Appctr.logAndroid("WARN", "CORE", "Exit node $name is offline — this device has no internet until it returns or another one is chosen")
                    warnedFor = selectedId
                    // Asked for in Settings: the tap was given in advance.
                    // An opted-in profile may be confirming a backup. Never
                    // clear its selected exit automatically, even during a total
                    // outage. A deliberate notification action still wins.
                    if (ExitKillSwitch.autoDirect(app) && !NetworkProfileStore.read(app, profile).enabled) {
                        pause(app, profile, ExitNodeApply.Pause(selectedId, ip, name), current)
                    } else postOffline(app, name, selectedId)
                }
                Step.STAY_PAUSED -> if (pausedShownFor != pausedId) {
                    pausedShownFor = pausedId
                    postPaused(app, prefs.getString(KEY_PAUSED_NAME, "").orEmpty(), pausedId)
                }
                Step.RESTORE -> restore(app, profile, prefs, pausedId, peer, current)
            }
            // Where it stands now: a warning, a pause or a restore may have moved it.
            val nowSelected = prefs.getString("exit_node_id", "").orEmpty()
            val nowPaused = prefs.getString(KEY_PAUSED_ID, "").orEmpty()
            return Look(
                watch(nowSelected, nowPaused, true, offlineSince != 0L, warnedFor == nowSelected && nowSelected.isNotEmpty()),
                true, offlineFor(System.currentTimeMillis())
            )
        }
    }

    private fun offlineFor(now: Long): Long = offlineSince.let { if (it == 0L) 0L else (now - it).coerceAtLeast(0L) }

    /** The service stopped: nothing is watched, so nothing is claimed. A pause stays stored. */
    fun onStopped(context: Context) = synchronized(lock) {
        offlineSince = 0L
        judged = false
        dismiss(context.applicationContext)
    }

    internal fun canChangePause(
        account: String, active: String, expected: String, selected: String, paused: String,
        restoring: Boolean, manual: Boolean, profilesEnabled: Boolean, autoDirect: Boolean,
    ): Boolean {
        if (account != active || expected.isEmpty()) return false
        if (restoring) return !profilesEnabled && paused == expected && selected.isEmpty()
        return selected == expected && paused.isEmpty() && (manual || (autoDirect && !profilesEnabled))
    }

    /** The name is from the status we already checked. Never re-read it while holding the guard lock. */
    private fun pause(
        app: Context, profile: String, node: ExitNodeApply.Pause,
        current: () -> Boolean, manual: Boolean = false,
    ) {
        val result = ExitNodeApply.changePause(app, profile, node, restoring = false, current, manual) ?: return
        if (result != ExitNodeApply.Result.Applied) {
            Log.w(TAG, "Failed to pause exit")
            // WARN was already consumed. If the automatic fallback failed,
            // keep the ordinary offline warning and its manual actions available.
            if (!manual && current() && AccountManager.activeId(app) == profile &&
                AccountManager.profilePrefs(app, profile).getString("exit_node_id", null) == node.id
            ) postOffline(app, node.name, node.id)
            return
        }
        offlineSince = 0L
        warnedFor = ""
        pausedShownFor = node.id
        Appctr.logAndroid("INFO", "CORE", "Exit node ${node.name} is offline: going direct until it is back, as asked")
        postPaused(app, node.name, node.id)
    }

    /** Removes a pause as part of someone else's edit; see [ExitNodeApply.select]. */
    internal fun SharedPreferences.Editor.clearPause() {
        remove(KEY_PAUSED_ID)
        remove(KEY_PAUSED_IP)
        remove(KEY_PAUSED_NAME)
    }

    private fun restore(
        app: Context, profile: String, prefs: SharedPreferences, id: String, peer: PeerData?, current: () -> Boolean,
    ) {
        val ip = prefs.getString(KEY_PAUSED_IP, "").orEmpty()
        val name = displayName(peer, prefs.getString(KEY_PAUSED_NAME, "").orEmpty().ifEmpty { ip })
        // Asked first: a refusal leaves the pause standing, and the next look tries again.
        val node = ExitNodeApply.Pause(id, ip, name)
        when (val result = ExitNodeApply.changePause(app, profile, node, restoring = true, current)) {
            null -> return
            ExitNodeApply.Result.Applied -> {
                pausedShownFor = ""
                Log.i(TAG, "Exit node $name is back online; selected again")
                Appctr.logAndroid("INFO", "CORE", "Exit node $name is back online — traffic goes through it again")
                postRestored(app, name)
            }
            ExitNodeApply.Result.Incomplete -> {
                // A pause without its address cannot be put back; do not wait for ever.
                dismiss(app)
            }
            is ExitNodeApply.Result.Refused ->
                Log.w(TAG, "The daemon refused to take exit node $name back: ${result.message}")
        }
    }

    private fun dismiss(app: Context) {
        warnedFor = ""
        pausedShownFor = ""
        runCatching { NotificationManagerCompat.from(app).cancel(NOTIF_ID) }
    }

    private fun postOffline(app: Context, name: String, id: String) {
        val res = TailscaledService.localized(app)
        val text = res.getString(R.string.exitguard_offline_text, name)
        post(app) {
            setContentTitle(res.getString(R.string.exitguard_offline_title, name))
            setContentText(text)
            setStyle(NotificationCompat.BigTextStyle().bigText(text))
            setPriority(NotificationCompat.PRIORITY_HIGH)
            addAction(0, res.getString(R.string.exitguard_action_direct), action(app, ACTION_DIRECT, id, name))
            addAction(0, res.getString(R.string.exitguard_action_off), action(app, ACTION_OFF, id))
        }
    }

    private fun postPaused(app: Context, name: String, id: String) {
        val res = TailscaledService.localized(app)
        val text = res.getString(R.string.exitguard_paused_text, name)
        post(app) {
            setContentTitle(res.getString(R.string.exitguard_paused_title, name))
            setContentText(text)
            setStyle(NotificationCompat.BigTextStyle().bigText(text))
            setOnlyAlertOnce(true)
            setSilent(true)
            // A state, not an event: while it stands, the node will come back by itself.
            setOngoing(true)
            addAction(0, res.getString(R.string.exitguard_action_forget), action(app, ACTION_FORGET, id))
        }
    }

    private fun postRestored(app: Context, name: String) {
        val res = TailscaledService.localized(app)
        post(app) {
            setContentTitle(res.getString(R.string.exitguard_restored_title, name))
            setContentText(res.getString(R.string.exitguard_restored_text))
            setSilent(true)
            setAutoCancel(true)
            setTimeoutAfter(60_000L)
        }
    }

    private fun post(app: Context, build: NotificationCompat.Builder.() -> Unit) {
        try {
            val nm = NotificationManagerCompat.from(app)
            if (!nm.areNotificationsEnabled()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL,
                        TailscaledService.localized(app).getString(R.string.exitguard_channel),
                        // The one alert here that is worth a banner: the phone just lost its internet.
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
            }
            val tap = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val notification = NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_qs_tile)
                .setContentIntent(
                    PendingIntent.getActivity(app, NOTIF_ID, tap, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                )
                .apply(build)
                .build()
            nm.notify(NOTIF_ID, notification)
        } catch (e: Exception) {
            // POST_NOTIFICATIONS can be denied; the log line above still says it.
            Log.w(TAG, "Exit-node notification not posted: ${e.message}")
        }
    }

    // Buttons belong to the exit shown, including while a profile is
    // switching to another one or a second account is taking over.
    internal fun act(app: Context, intent: Intent): Unit = synchronized(lock) {
        synchronized(ExitNodeApply) {
            val profile = intent.getStringExtra("account") ?: return
            if (profile != AccountManager.activeId(app)) return
            val key = if (intent.action == ACTION_FORGET) KEY_PAUSED_ID else "exit_node_id"
            val prefs = AccountManager.profilePrefs(app, profile)
            val id = prefs.getString(key, null)
            if (id.isNullOrEmpty() || id != intent.getStringExtra("exit")) return
            when (intent.action) {
                ACTION_DIRECT -> {
                    val ip = prefs.getString("exit_node_ip", "").orEmpty()
                    val node = ExitNodeApply.Pause(id, ip, intent.getStringExtra("name") ?: ip)
                    pause(app, profile, node, { true }, manual = true)
                }
                ACTION_OFF -> {
                    ExitNodeApply.select(app, "", "", accountId = profile)
                    offlineSince = 0L
                    dismiss(app)
                }
                ACTION_FORGET -> {
                    synchronized(NetworkProfileStore) { prefs.edit { clearPause() } }
                    dismiss(app)
                }
                else -> Unit
            }
        }
    }

    private fun action(app: Context, action: String, id: String, name: String? = null): PendingIntent =
        PendingIntent.getBroadcast(
            app, listOf(action, watchedProfile, id).hashCode(),
            Intent(app, ExitNodeGuardReceiver::class.java).setAction(action)
                .putExtra("account", watchedProfile).putExtra("exit", id).putExtra("name", name),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

}

/** The notification's buttons. Each one talks to the daemon, so the work leaves the main thread. */
class ExitNodeGuardReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try {
                ExitNodeGuard.act(context.applicationContext, intent)
            } catch (e: Exception) {
                Log.w("ExitNodeGuard", "${intent.action} failed: ${e.message}")
            } finally {
                pending.finish()
            }
        }.start()
    }
}
