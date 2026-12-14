package io.github.bropines.tailscaled.appfunctions

import android.content.Context
import androidx.appfunctions.AppFunction
import androidx.appfunctions.AppFunctionContext
import androidx.appfunctions.AppFunctionSerializable
import io.github.bropines.tailscaled.core.AccountManager
import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.ProxyState
import io.github.bropines.tailscaled.core.requestAutomationCommand
import io.github.bropines.tailscaled.core.tunAutomationRefusal
import io.github.bropines.tailscaled.core.TailscaledService
import io.github.bropines.tailscaled.core.DaemonStatus
import io.github.bropines.tailscaled.core.ExitNodeApply
import io.github.bropines.tailscaled.core.ExitNodeSuggestion
import appctr.Appctr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay

@AppFunctionSerializable
data class TailSocksStatus(
    val isConnected: Boolean,
    val activeAccountName: String,
    val activeExitNodeIp: String,
    val isTunMode: Boolean,
    val isByeDpiEnabled: Boolean,
    val isMagicDnsEnabled: Boolean,
    val isAllowLanAccess: Boolean
)

@AppFunctionSerializable
data class ExitNodeItem(
    val name: String,
    val ip: String,
    val isOnline: Boolean,
    val isActive: Boolean
)

@AppFunctionSerializable
data class ExitNodesResult(
    val count: Int,
    val activeExitNodeIp: String,
    val exitNodes: List<ExitNodeItem>
)

@AppFunctionSerializable
data class PeerItem(
    val name: String,
    val ip: String,
    val os: String,
    val isOnline: Boolean
)

@AppFunctionSerializable
data class PeersResult(
    val count: Int,
    val peers: List<PeerItem>
)

@AppFunctionSerializable
data class AccountItem(
    val id: String,
    val name: String,
    val isActive: Boolean
)

@AppFunctionSerializable
data class AccountsResult(
    val count: Int,
    val activeAccountId: String,
    val accounts: List<AccountItem>
)

@AppFunctionSerializable
data class ConnectionResult(
    val success: Boolean,
    val isConnected: Boolean,
    val message: String
)

@AppFunctionSerializable
data class AccountSwitchResult(
    val success: Boolean,
    val activeAccountId: String,
    val activeAccountName: String,
    val message: String
)

@AppFunctionSerializable
data class SettingsResult(
    val success: Boolean,
    val settingName: String,
    val enabled: Boolean,
    val message: String
)

/** The empty argument preserves the selection. Only selectExitNode accepts a recommendation. */
internal fun connectInputProblem(raw: String): String? = when {
    raw.isNotEmpty() && raw.isBlank() -> "Specify an exit node IP or an empty string to keep the current selection."
    raw.trim().equals("best", ignoreCase = true) -> "Use selectExitNode(best) after connecting."
    else -> null
}

class TailSocksFunctions {

    private fun connected() = runCatching { Appctr.isRunning() && Appctr.getBackendState() == "Running" }.getOrDefault(false)

    private fun settingsResult(context: Context, name: String, enabled: Boolean): SettingsResult {
        val running = ProxyState.isActualRunning(context)
        val accepted = !running || requestAutomationCommand(context, TailscaledService.ACTION_APPLY_SETTINGS)
        val message = when {
            !accepted -> "$name saved. Android refused to apply the change to the running service."
            !running -> "$name saved for the next start."
            else -> "$name saved. Application of the setting was requested."
        }
        return SettingsResult(accepted, name, enabled, message)
    }

    /** True when the on-device automation surface is turned off in settings. */
    private fun automationOff(context: Context): Boolean = !GlobalSettings.isAutomationEnabled(context)

    private fun blockedConnection() = ConnectionResult(
        success = false, isConnected = false,
        message = "External automation is disabled in TailSocks settings."
    )

    private fun blockedSettings(name: String) = SettingsResult(
        success = false, settingName = name, enabled = false,
        message = "External automation is disabled in TailSocks settings."
    )

    /**
     * Applies an exit node selection the way every screen does (ExitNodeApply). [knownId]
     * skips the lookup when the caller already has the StableID; an address no known exit
     * node holds changes nothing and comes back as Incomplete.
     */
    private fun applyExitNode(context: Context, ip: String, knownId: String? = null): ExitNodeApply.Result {
        val id = if (ip.isEmpty()) "" else knownId ?: ExitNodeApply.resolveId(context, ip)
        // An attached daemon can reject the change before we save it. A detached
        // Root service must instead be able to read the new choice when it attaches.
        return ExitNodeApply.select(context, id, ip, pushFirst = Appctr.isRunning())
    }

    /** What went wrong with an exit node choice, for a result's message; null when it was applied. */
    private fun exitNodeProblem(result: ExitNodeApply.Result, ip: String): String? = when (result) {
        ExitNodeApply.Result.Applied -> null
        ExitNodeApply.Result.Incomplete -> "No exit node at $ip is known to this device"
        is ExitNodeApply.Result.Refused -> if (result.saved) "Selection saved but not applied. ${result.message}"
            else "Selection unchanged. ${result.message}"
    }

    /**
     * Returns current status of TailSocks VPN/proxy service, active account name, active exit node, and enabled features.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun getStatus(appFunctionContext: AppFunctionContext): TailSocksStatus {
        val context = appFunctionContext.context
        val activeAccount = AccountManager.getActiveAccount(context)
        val prefs = context.getSharedPreferences("appctr_${activeAccount.id}", Context.MODE_PRIVATE)
        
        val isConnected = connected()
        val activeExitNodeIp = prefs.getString("exit_node_ip", "") ?: ""
        val isTunMode = GlobalSettings.isTunModeEnabled(context)
        val isByeDpiEnabled = GlobalSettings.isCPByeDpiEnabled(context)
        // Read the settings the daemon actually uses, not orphan per-profile keys.
        val isMagicDnsEnabled = GlobalSettings.getBoolean(context, "accept_dns", true)
        val isAllowLanAccess = GlobalSettings.isLanAccessEnabled(context)

        return TailSocksStatus(
            isConnected = isConnected,
            activeAccountName = activeAccount.name,
            activeExitNodeIp = activeExitNodeIp,
            isTunMode = isTunMode,
            isByeDpiEnabled = isByeDpiEnabled,
            isMagicDnsEnabled = isMagicDnsEnabled,
            isAllowLanAccess = isAllowLanAccess
        )
    }

    /**
     * Returns list of available Exit Nodes in the tailnet.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun getAvailableExitNodes(appFunctionContext: AppFunctionContext): ExitNodesResult {
        val context = appFunctionContext.context
        val activeAccount = AccountManager.getActiveAccount(context)
        val prefs = context.getSharedPreferences("appctr_${activeAccount.id}", Context.MODE_PRIVATE)
        val activeExitNodeIp = prefs.getString("exit_node_ip", "") ?: ""
        
        val exitNodeItems = mutableListOf<ExitNodeItem>()
        try {
            val status = DaemonStatus.readOrNull()
            if (status != null) {
                val peers = status.peers ?: emptyMap()

                for ((_, p) in peers) {
                    val isExitNode = p.exitNode ?: false
                    val exitNodeOption = p.exitNodeOption ?: false
                    if (isExitNode || exitNodeOption) {
                        val name = p.hostName ?: p.dnsName ?: "Exit Node"
                        val ip = p.tailscaleIPs?.firstOrNull() ?: ""
                        val isOnline = p.online ?: false
                        exitNodeItems.add(
                            ExitNodeItem(
                                name = name.removeSuffix("."),
                                ip = ip,
                                isOnline = isOnline,
                                isActive = ip == activeExitNodeIp
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return ExitNodesResult(
            count = exitNodeItems.size,
            activeExitNodeIp = activeExitNodeIp,
            exitNodes = exitNodeItems
        )
    }

    /**
     * Returns list of all tailnet peer devices.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun getTailnetPeers(appFunctionContext: AppFunctionContext): PeersResult {
        val peerItems = mutableListOf<PeerItem>()
        try {
            val status = DaemonStatus.readOrNull()
            if (status != null) {
                val peers = status.peers ?: emptyMap()

                for ((_, p) in peers) {
                    val name = p.hostName ?: p.dnsName ?: "Peer"
                    val ip = p.tailscaleIPs?.firstOrNull() ?: ""
                    val os = p.os ?: "unknown"
                    val isOnline = p.online ?: false
                    peerItems.add(
                        PeerItem(
                            name = name.removeSuffix("."),
                            ip = ip,
                            os = os,
                            isOnline = isOnline
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return PeersResult(count = peerItems.size, peers = peerItems)
    }

    /**
     * Returns list of configured accounts/profiles.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun getAccounts(appFunctionContext: AppFunctionContext): AccountsResult {
        val context = appFunctionContext.context
        val accounts = AccountManager.getAccounts(context)
        val activeAccount = AccountManager.getActiveAccount(context)
        val items = accounts.map {
            AccountItem(id = it.id, name = it.name, isActive = it.id == activeAccount.id)
        }
        return AccountsResult(count = items.size, activeAccountId = activeAccount.id, accounts = items)
    }

    /**
     * Connects or starts TailSocks service. Optionally selects an exit node IP.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun connect(appFunctionContext: AppFunctionContext, exitNodeIp: String): ConnectionResult {
        val context = appFunctionContext.context
        if (automationOff(context)) return blockedConnection()

        connectInputProblem(exitNodeIp)?.let { return ConnectionResult(false, connected(), it) }
        val ip = exitNodeIp.trim()
        if (ip.isNotEmpty()) {
            val result = applyExitNode(context, ip)
            exitNodeProblem(result, ip)?.let { return ConnectionResult(false, connected(), it) }
        }
        // Only the service records desired_running once the start has reached it.
        if (!requestAutomationCommand(context, "START_ACTION")) {
            val saved = if (ip.isEmpty()) "" else " Exit node selection saved."
            return ConnectionResult(false, connected(), "Android refused to start TailSocks.$saved")
        }

        repeat(15) {
            if (connected()) return ConnectionResult(true, true, "Connected to TailSocks")
            delay(400)
        }
        return if (connected()) ConnectionResult(true, true, "Connected to TailSocks")
        else ConnectionResult(false, false, "Start requested. TailSocks is not connected yet.")
    }

    /**
     * Disconnects or stops TailSocks service.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun disconnect(appFunctionContext: AppFunctionContext): ConnectionResult {
        val context = appFunctionContext.context
        if (automationOff(context)) return blockedConnection()
        if (!requestAutomationCommand(context, "STOP_ACTION")) {
            return ConnectionResult(false, connected(), "Android refused to stop TailSocks.")
        }
        return ConnectionResult(true, connected(), "Stop requested.")
    }

    /**
     * Toggles TailSocks service on or off.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun toggle(appFunctionContext: AppFunctionContext): ConnectionResult {
        val context = appFunctionContext.context
        val currentlyRunning = ProxyState.isActualRunning(context)
        return if (currentlyRunning) disconnect(appFunctionContext) else connect(appFunctionContext, "")
    }

    /**
     * Selects active exit node IP, "best" for the exit node Tailscale recommends, or clears it if "off" or empty string is passed.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun selectExitNode(appFunctionContext: AppFunctionContext, exitNodeIp: String): ConnectionResult {
        val context = appFunctionContext.context
        if (automationOff(context)) return blockedConnection()
        if (exitNodeIp.trim().equals("best", ignoreCase = true)) {
            return when (val best = withContext(Dispatchers.IO) { ExitNodeSuggestion.fetch() }) {
                is ExitNodeSuggestion.Outcome.Suggested -> {
                    val problem = exitNodeProblem(applyExitNode(context, best.ip, best.id), best.ip)
                    ConnectionResult(
                        success = problem == null,
                        isConnected = connected(),
                        message = problem ?: "Exit Node set to ${best.name} (${best.ip}), recommended by Tailscale"
                    )
                }
                is ExitNodeSuggestion.Outcome.Unavailable -> ConnectionResult(
                    success = false,
                    isConnected = connected(),
                    message = "No recommended exit node: ${best.reason.name.lowercase().replace('_', ' ')}"
                )
            }
        }
        if (exitNodeIp.isNotEmpty() && exitNodeIp.isBlank()) {
            return ConnectionResult(false, connected(), "Use off or an empty string to clear the exit node.")
        }
        val value = exitNodeIp.trim()
        val ipToSet = if (value.equals("off", ignoreCase = true) || value.equals("none", ignoreCase = true)) "" else value

        // Writes both exit_node_ip and the StableID the daemon routes by, and
        // pushes it live — writing only the IP changed nothing.
        val problem = exitNodeProblem(applyExitNode(context, ipToSet), ipToSet)

        return ConnectionResult(
            success = problem == null,
            isConnected = connected(),
            message = problem ?: if (ipToSet.isEmpty()) "Exit Node cleared" else "Exit Node set to $ipToSet"
        )
    }

    /**
     * Clears current active exit node (routes traffic directly).
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun clearExitNode(appFunctionContext: AppFunctionContext): ConnectionResult = selectExitNode(appFunctionContext, "")

    /**
     * Switches active account profile by name or ID.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun switchAccount(appFunctionContext: AppFunctionContext, accountNameOrId: String): AccountSwitchResult {
        val context = appFunctionContext.context
        if (automationOff(context)) return AccountSwitchResult(false, AccountManager.getActiveAccount(context).id, AccountManager.getActiveAccount(context).name, "External automation is disabled in TailSocks settings.")
        val accounts = AccountManager.getAccounts(context)
        val found = accounts.find {
            it.id.equals(accountNameOrId, ignoreCase = true) || it.name.equals(accountNameOrId, ignoreCase = true)
        }

        if (found == null) {
            return AccountSwitchResult(
                success = false,
                activeAccountId = AccountManager.getActiveAccount(context).id,
                activeAccountName = AccountManager.getActiveAccount(context).name,
                message = "Account '$accountNameOrId' not found"
            )
        }

        // The same path as Tasker's switch (TaskerReceiver.handleSwitchAccount):
        // the profile is changed first, then a running service is restarted in
        // place with RESTART_ACTION. This used to be STOP followed by START,
        // which ran the whole manual-stop path in between — desired_running
        // cleared, the watchdog cancelled, Tailcat suspended — and worked only
        // because the START happened to join the stop's teardown. Switching to
        // the profile that is already active restarts nothing, as in Tasker.
        val current = AccountManager.getActiveAccount(context)
        if (found.id != current.id) {
            AccountManager.setActiveAccount(context, found.id)
            if (ProxyState.isActualRunning(context) && !requestAutomationCommand(context, "RESTART_ACTION")) {
                return AccountSwitchResult(false, found.id, found.name, "Account saved. Android refused to restart the service.")
            }
        }

        return AccountSwitchResult(
            success = true,
            activeAccountId = found.id,
            activeAccountName = found.name,
            message = "Switched active account to ${found.name}"
        )
    }

    /**
     * Enables or disables ByeDPI DPI bypass.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun setByeDpi(appFunctionContext: AppFunctionContext, enabled: Boolean, flags: String): SettingsResult {
        val context = appFunctionContext.context
        if (automationOff(context)) return blockedSettings("ByeDPI")
        GlobalSettings.setCPByeDpiEnabled(context, enabled)
        if (flags.isNotBlank()) {
            GlobalSettings.setCPByeDpiFlags(context, flags)
        }
        return settingsResult(context, "ByeDPI", enabled)
    }

    /**
     * Enables or disables transparent TUN mode.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun setTunMode(appFunctionContext: AppFunctionContext, enabled: Boolean): SettingsResult {
        val context = appFunctionContext.context
        if (automationOff(context)) return blockedSettings("TUN Mode")
        tunAutomationRefusal(context, enabled)?.let {
            return SettingsResult(false, "TUN Mode", GlobalSettings.isTunModeEnabled(context), it)
        }
        GlobalSettings.setTunModeEnabled(context, enabled)
        return settingsResult(context, "TUN Mode", enabled)
    }

    /**
     * Enables or disables local network access (allow LAN).
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun setAllowLanAccess(appFunctionContext: AppFunctionContext, enabled: Boolean): SettingsResult {
        val context = appFunctionContext.context
        if (automationOff(context)) return blockedSettings("Allow LAN Access")
        GlobalSettings.setLanAccessEnabled(context, enabled)
        return settingsResult(context, "Allow LAN Access", enabled)
    }

    /**
     * Enables or disables MagicDNS resolution.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun setMagicDns(appFunctionContext: AppFunctionContext, enabled: Boolean): SettingsResult {
        val context = appFunctionContext.context
        if (automationOff(context)) return blockedSettings("MagicDNS")
        GlobalSettings.setBoolean(context, "accept_dns", enabled)
        return settingsResult(context, "MagicDNS", enabled)
    }
}
