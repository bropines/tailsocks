package io.github.bropines.tailscaled.core

import android.content.Context
import appctr.Appctr

/**
 * The exit node kill switch: while an exit node is selected and there is no route through
 * it, nothing the daemon dials for the user goes around it — connections through the
 * proxies (and so the hev engine), names, the daemon's DNS and the app's DNS proxy. The
 * daemon does it (patch 31; TS_EXIT_GUARD, read at its start), so a change restarts it.
 *
 * Two switches, both off by default, because they are not equally tried: one for the
 * proxy and VPN modes (beta) and one for Root Mode (experimental), where the daemon also
 * keeps an unreachable default route under the exit node's own. Only the switch of the
 * mode in use counts.
 *
 * Not to be confused with [ExitNodeGuard], which tells the person that the exit node is
 * offline and can take it off. Taking it off by itself is what this switch exists to
 * prevent, so [autoDirect] is off while it is on; the person's own tap still works.
 */
object ExitKillSwitch {
    const val KEY = "exit_kill_switch"
    const val KEY_ROOT = "exit_kill_switch_root"
    const val KEY_CGNAT = "exit_kill_switch_cgnat"
    const val KEY_DNS = "exit_kill_switch_dns"
    const val KEY_ALLOW = "exit_kill_switch_allow"

    /** Which of the two switches decides in the mode in use. */
    internal fun effective(rootMode: Boolean, switch: Boolean, rootSwitch: Boolean): Boolean =
        if (rootMode) rootSwitch else switch

    fun isOn(context: Context): Boolean = effective(
        GlobalSettings.isRootModeEnabled(context),
        GlobalSettings.getBoolean(context, KEY, false),
        GlobalSettings.getBoolean(context, KEY_ROOT, false),
    )

    /** Whether 100.64.0.0/10 addresses that no device of the tailnet has may be opened directly. */
    fun isCgnatAllowed(context: Context): Boolean = GlobalSettings.getBoolean(context, KEY_CGNAT, false)

    /**
     * Whether public names may be asked on the device's own network once DNS through the
     * exit node has failed (TS_EXIT_GUARD_DNS). Connections stay blocked. It does nothing
     * with the fallback DNS off ([GlobalSettings.isDnsRescueEnabled]): a direct question
     * would go past the filtering resolver that switch is for.
     */
    fun isDirectDnsAllowed(context: Context): Boolean =
        directDns(GlobalSettings.getBoolean(context, KEY_DNS, false), GlobalSettings.isDnsRescueEnabled(context))

    internal fun directDns(setting: Boolean, dnsRescue: Boolean): Boolean = setting && dnsRescue

    /**
     * Networks that are dialed directly under the kill switch (TS_EXIT_GUARD_ALLOW),
     * comma-separated; empty by default, and nothing fills it but the person. Only what
     * the daemon dials follows it: the proxies (and so the hev engine) and its DNS, not
     * the native engine's and the system-wide tunnel's app traffic.
     */
    fun allowedNetworks(context: Context): String = GlobalSettings.getString(context, KEY_ALLOW, "").trim()

    /** What is wrong with [list], by the daemon's own check, or null when the daemon takes it. */
    fun allowProblem(list: String): String? = Appctr.exitGuardAllowProblem(list.trim()).ifEmpty { null }

    /** Whether an offline exit node may be taken off without asking. */
    fun autoDirect(context: Context): Boolean = autoDirect(GlobalSettings.isExitNodeAutoDirect(context), isOn(context))

    internal fun autoDirect(setting: Boolean, killSwitch: Boolean): Boolean = setting && !killSwitch

    /**
     * Root Mode: whether the routing rules stay while the daemon is not connected. They
     * are what sends the device's traffic to the unreachable route; removed, it would go
     * out directly. Without an exit node there is nothing to hold, and rules that were
     * yielded to another VPN hold nothing.
     */
    internal fun holdsRootRules(on: Boolean, exitNodeId: String, yielded: Boolean): Boolean =
        on && exitNodeId.isNotEmpty() && !yielded

    fun holdsRootRules(context: Context): Boolean {
        val account = AccountManager.getActiveAccount(context)
        val exitNodeId = context.getSharedPreferences("appctr_${account.id}", Context.MODE_PRIVATE)
            .getString("exit_node_id", "").orEmpty()
        return holdsRootRules(isOn(context), exitNodeId, GlobalSettings.isRootRoutingYielded(context))
    }
}
