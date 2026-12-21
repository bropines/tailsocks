package io.github.bropines.tailscaled.core

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import appctr.Appctr
import io.github.bropines.tailscaled.ui.WidgetUpdates
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Selecting the active profile's exit node — the one way the main screen, Settings, the
 * widgets, remote management, Tasker and the AppFunctions all do it.
 *
 * Both halves are stored: the address the app shows and compares, and the StableID the
 * daemon routes by (the settings sync sends only the ID). The choice then goes live —
 * straight to an attached daemon, or through the service when only it can reach the daemon
 * (Root Mode after the app was killed). A TUN device carries the default route only behind
 * an exit node and Android fixes its routes at establish(), so the VPN is told to look again;
 * it refuses on its own while the connection is stopped.
 *
 * Blocking (JNI, LocalAPI): call it off the main thread.
 */
object ExitNodeApply {
    private const val TAG = "ExitNodeApply"

    sealed interface Result {
        /** Stored, and sent to the daemon when one is up. */
        data object Applied : Result
        /** An address without a StableID, or the other way round: nothing was changed. */
        data object Incomplete : Result
        /** The daemon or Android refused the live change. */
        data class Refused(val message: String, val saved: Boolean) : Result
    }

    /**
     * Whether ([id], [ip]) can be selected: both empty (no exit node) or both known. An
     * address alone would be stored as routed while the empty ID sent with it clears the
     * exit node in the daemon.
     */
    fun isSelectable(id: String, ip: String): Boolean = id.isEmpty() == ip.isEmpty()

    /**
     * Makes ([id], [ip]) the exit node; two empty strings clear it. With [pushFirst] the
     * daemon is asked before anything is stored, so a refusal leaves the old choice in place.
     */
    @Synchronized
    fun select(
        context: Context, id: String, ip: String, pushFirst: Boolean = false,
        accountId: String = AccountManager.activeId(context),
    ): Result {
        if (!isSelectable(id, ip)) return Result.Incomplete
        val app = context.applicationContext
        if (accountId != AccountManager.activeId(app)) return Result.Incomplete
        if (pushFirst) {
            pushToDaemon(app, id)?.let { return Result.Refused(it, saved = false) }
        }
        synchronized(NetworkProfileStore) {
            if (accountId != AccountManager.activeId(app)) return Result.Incomplete
            NetworkProfileStore.manual(app, accountId)
            store(app, accountId, id, ip)
        }
        val refusal = if (pushFirst) null else pushToDaemon(app, id)
        if (GlobalSettings.isTunModeEnabled(app)) notifyTunnel(app)
        return refusal?.let { Result.Refused(it, saved = true) } ?: Result.Applied
    }

    /**
     * Serialized with manual selections. A choice made while a probe ran wins, even
     * choosing "None" when no exit was selected. If made during the PATCH it runs
     * immediately after it. Never take the UI's profile-store lock across a JNI call.
     */
    @Synchronized
    internal fun selectFromProfile(
        app: Context, accountId: String, id: String, ip: String, current: () -> Boolean,
    ): Result? {
        if (id.isBlank() || ip.isBlank()) return Result.Incomplete
        if (!current()) return null
        patchExit(id)?.let { return Result.Refused(it, saved = false) }
        // The daemon accepted this route. Keep its saved counterpart in the same
        // account even if an account switch or profile edit began during the call.
        synchronized(NetworkProfileStore) { store(app, accountId, id, ip) }
        if (accountId == AccountManager.activeId(app) && GlobalSettings.isTunModeEnabled(app) &&
            !GlobalSettings.isRootModeEnabled(app) && !TunVpnService.isDisplaced(app)
        ) notifyTunnel(app)
        return Result.Applied
    }

    /** The paused node and the empty selection belong in one preference transaction. */
    internal data class Pause(val id: String, val ip: String, val name: String)

    /**
     * The guard may have waited for a netmap read or a manual change. Validate
     * the *same* selection under the same lock as select and profile edits.
     * A restore is never a manual choice. An explicit "go direct" tap is.
     */
    @Synchronized
    internal fun changePause(
        app: Context, accountId: String, pause: Pause, restoring: Boolean,
        current: () -> Boolean, manual: Boolean = false,
    ): Result? {
        val prefs = AccountManager.profilePrefs(app, accountId)
        fun valid() = current() && ExitNodeGuard.canChangePause(
            accountId, AccountManager.activeId(app), pause.id,
            prefs.getString("exit_node_id", "").orEmpty(),
            prefs.getString(ExitNodeGuard.KEY_PAUSED_ID, "").orEmpty(),
            restoring, manual, NetworkProfileStore.read(app, accountId).enabled,
            ExitKillSwitch.autoDirect(app),
        )
        if (pause.ip.isEmpty()) {
            synchronized(NetworkProfileStore) {
                if (!valid()) return null
                if (restoring) prefs.edit { with(ExitNodeGuard) { clearPause() } }
            }
            return Result.Incomplete
        }
        val result = patchPause(
            valid = ::valid,
            patch = { patchExit(if (restoring) pause.id else "") },
            commit = {
                if (restoring) {
                    store(app, accountId, pause.id, pause.ip)
                } else {
                    if (manual) NetworkProfileStore.manual(app, accountId)
                    store(app, accountId, "", "", pause)
                }
            },
        )
        if (result == Result.Applied && accountId == AccountManager.activeId(app) &&
            GlobalSettings.isTunModeEnabled(app)
        ) notifyTunnel(app)
        return result
    }

    /** Called under the selection monitor. A refusal or timeout never claims direct
     * routing. Keep the saved choice intact until the daemon confirms the PATCH. */
    internal fun patchPause(valid: () -> Boolean, patch: () -> String?, commit: () -> Unit): Result? {
        synchronized(NetworkProfileStore) { if (!valid()) return null }
        patch()?.let { return Result.Refused(it, saved = false) }
        synchronized(NetworkProfileStore) {
            if (!valid()) return null
            commit()
        }
        return Result.Applied
    }

    private fun store(app: Context, accountId: String, id: String, ip: String, pause: Pause? = null) {
        val prefs = AccountManager.profilePrefs(app, accountId)
        prefs.edit {
            val currentIp = prefs.getString("exit_node_ip", "").orEmpty()
            val currentId = prefs.getString("exit_node_id", "").orEmpty()
            putString("exit_node_ip", ip)
            putString("exit_node_id", id)
            // Any choice ends a pause the guard was holding: the person, a widget
            // or a remote manager decided, and the node must not come back by itself.
            if (pause == null) with(ExitNodeGuard) { clearPause() } else {
                putString(ExitNodeGuard.KEY_PAUSED_ID, pause.id)
                putString(ExitNodeGuard.KEY_PAUSED_IP, pause.ip)
                putString(ExitNodeGuard.KEY_PAUSED_NAME, pause.name)
            }
            // The last node in use, which the widget lists while it knows of no other.
            when {
                ip.isNotEmpty() -> { putString("last_exit_node_ip", ip); putString("last_exit_node_id", id) }
                currentIp.isNotEmpty() && currentId.isNotEmpty() -> {
                    putString("last_exit_node_ip", currentIp); putString("last_exit_node_id", currentId)
                }
            }
        }
        WidgetUpdates.request(app)
    }

    private fun notifyTunnel(app: Context) {
        try {
            app.startService(Intent(app, TunVpnService::class.java).apply { action = TunVpnService.ACTION_START })
        } catch (e: Exception) {
            // A background start of a stopped service is refused; then there is no tunnel to rebuild.
            Log.w(TAG, "The tunnel was not told about the exit node: ${e.message}")
        }
    }

    /**
     * The StableID of the exit node at [ip]: from the daemon when this process is attached to
     * one, otherwise from the profile's cached exit nodes; "" when neither knows it.
     */
    fun resolveId(context: Context, ip: String): String {
        if (ip.isEmpty()) return ""
        if (Appctr.isRunning()) {
            DaemonStatus.readOrNull()?.peers?.values?.firstOrNull { it.tailscaleIPs?.contains(ip) == true }?.id
                ?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return ExitNodeCache.idFor(profilePrefs(context.applicationContext), ip).orEmpty()
    }

    private fun patchExit(id: String): String? {
        val patch = buildJsonObject { put("ExitNodeID", id); put("ExitNodeIDSet", true) }.toString()
        val res = try { Appctr.setPrefs(patch) } catch (e: Exception) { e.message ?: e.toString() }
        return if (res == "OK") null else res
    }

    /** Sends the choice to the daemon; the refusal's text, or null when it took it or none is up. */
    private fun pushToDaemon(context: Context, id: String): String? {
        if (Appctr.isRunning()) return patchExit(id)
        if (ProxyState.isActualRunning(context) && !TailscaledService.requestApplySettings(context)) {
            return "Android refused to apply the selection to the running service."
        }
        return null
    }

    private fun profilePrefs(context: Context) =
        context.getSharedPreferences("appctr_${AccountManager.getActiveAccount(context).id}", Context.MODE_PRIVATE)
}
