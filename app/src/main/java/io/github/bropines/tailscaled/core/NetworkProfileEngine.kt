package io.github.bropines.tailscaled.core

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import android.util.Log
import appctr.Appctr
import io.github.bropines.tailscaled.models.StatusResponse
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A cached netmap while disconnected from control must not trigger a route change. */
internal fun reachableProfileExits(status: StatusResponse?): Map<String, String>? {
    if (status?.self?.online != true || status.peers.isNullOrEmpty()) return null
    return buildMap {
        for (peer in status.peers.values) {
            if (peer.exitNodeOption != true || peer.online != true) continue
            val id = peer.id?.takeIf { it.isNotBlank() } ?: continue
            val ip = peer.tailscaleIPs?.firstOrNull()?.takeIf { it.isNotBlank() } ?: continue
            put(id, ip)
        }
    }
}

/** A probe may have taken several seconds. A recovered primary, a new higher
 * priority exit, or a reassigned address invalidates the previous decision. */
internal fun profileSwitchStillValid(
    profile: NetworkProfile,
    reason: ProfileReason,
    previous: String,
    target: String,
    ip: String,
    blocked: Set<String>,
    fresh: Map<String, String>?,
): Boolean {
    if (fresh == null || fresh[target] != ip || target == previous) return false
    if (profile.exits.firstOrNull { it in fresh && it !in blocked } != target) return false
    return when (reason) {
        ProfileReason.SELECT -> previous.isEmpty() || previous !in profile.exits
        ProfileReason.FAILOVER -> previous !in fresh
        ProfileReason.RETURN -> previous in fresh && profile.autoReturn
        else -> false
    }
}

@Serializable
private data class ProfilePong(
    @SerialName("NodeIP") val ip: String = "",
    @SerialName("Err") val error: String = "",
    @SerialName("LatencySeconds") val latency: Double = 0.0,
)

internal fun profilePingConfirmed(ip: String, raw: String): Boolean = runCatching {
    val reply = AppJson.decodeFromString<ProfilePong>(raw)
    ip.isNotBlank() && reply.ip == ip && reply.error.isEmpty() && reply.latency > 0 && reply.latency.isFinite()
}.getOrDefault(false)

/**
 * Bound to the account that started this daemon. The service tick is the only clock.
 * One IO pass at a time: even an unanswered TSMP probe (bounded by the bridge's
 * LocalAPI timeout) cannot delay service shutdown, TUN maintenance or another tick.
 * A finished pass only proposes a switch; the service's command queue rechecks it.
 */
internal class NetworkProfileEngine(context: Context, private val accountId: String) {
    private val app = context.applicationContext
    private val prefs = AccountManager.profilePrefs(app, accountId)
    private val busy = AtomicBoolean()
    private val policy = ProfileFailover()
    private val attempts = ProfileAttemptRound()
    private var observing: Observation? = null
    private var noCandidate = false

    private data class Observation(
        val config: NetworkProfiles,
        val link: NetworkLink,
        val network: android.net.Network,
        val run: Long,
    )

    private fun reset() {
        observing = null
        noCandidate = false
        policy.reset()
        attempts.reset()
    }

    /** Called off main. No network lookup, status read or worker for disabled profiles. */
    fun tick(ready: Boolean, current: () -> Boolean, submit: (() -> Unit) -> Unit) {
        if (!busy.compareAndSet(false, true)) return
        if (!ready || !prefs.contains(NetworkProfileStore.KEY) ||
            !NetworkProfileStore.read(app, accountId).enabled
        ) {
            reset()
            busy.set(false)
            return
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                check(current, submit)
            } catch (e: Exception) {
                reset()
                Log.w("NetworkProfiles", "Skipping an unconfirmed exit decision", e)
            } finally {
                busy.set(false)
            }
        }
    }

    private fun observe(): Observation? {
        if (AccountManager.activeId(app) != accountId ||
            !prefs.getString(ExitNodeGuard.KEY_PAUSED_ID, null).isNullOrEmpty()
        ) return null
        val config = NetworkProfileStore.read(app, accountId)
        if (!config.enabled) return null
        val network = app.getSystemService(ConnectivityManager::class.java)?.activeNetwork ?: return null
        val needSsid = config.pinned == null && config.entries.any { it.ssid.isNotEmpty() }
        val link = ProfileNetwork.current(app, needSsid) ?: return null
        return Observation(config, link, network, Appctr.getDaemonStartTime())
    }

    private fun selected() = prefs.getString("exit_node_id", "").orEmpty()

    private fun check(current: () -> Boolean, submit: (() -> Unit) -> Unit) {
        if (!current()) return reset()
        val observation = observe() ?: return reset()
        val (config, link) = observation
        val profile = config.match(link)
        if (observing != observation) {
            reset()
            observing = observation
            if (link.transport == ProfileTransport.WIFI && link.ssid == null &&
                config.pinned == null && config.entries.any { it.ssid.isNotEmpty() }
            ) NetworkProfileStore.record(app, accountId, ProfileEventReason.SSID_UNAVAILABLE)
            val reason = if (profile == null) ProfileEventReason.NO_MATCH else ProfileEventReason.MATCH
            NetworkProfileStore.record(app, accountId, reason, profile?.id.orEmpty())
        }
        if (profile == null) return

        val previous = selected()
        val exits = reachableProfileExits(DaemonStatus.readOrNull()) ?: return policy.reset()
        val now = SystemClock.elapsedRealtime()
        val blocked = attempts.blocked(profile, previous, exits.keys, now)
        val decision = policy.evaluate(profile, previous, exits.keys - blocked, now)
        if (decision.reason == ProfileReason.NO_CANDIDATE) {
            if (!noCandidate) NetworkProfileStore.record(app, accountId, ProfileEventReason.NO_CANDIDATE, profile.id)
            noCandidate = true
            return
        }
        noCandidate = false
        val target = decision.targetId ?: return
        val ip = exits[target] ?: return
        fun valid() = current() && previous == selected() && observation == observe() &&
            Appctr.isRunning() && Appctr.getBackendState() == "Running"
        if (!valid()) return reset()

        // Confirm a replacement over the tailnet, never by contacting a public site.
        // On a miss keep routing via the old exit, then try the next trusted candidate.
        if (previous.isNotEmpty()) {
            val reply = runCatching { Appctr.pingTarget(ip, "TSMP") }.getOrNull()
            if (!valid()) return reset()
            if (reply == null || !profilePingConfirmed(ip, reply)) {
                attempts.tried(target, SystemClock.elapsedRealtime())
                NetworkProfileStore.record(app, accountId, ProfileEventReason.NO_CANDIDATE, profile.id, target)
                return
            }
        }
        val reason = when (decision.reason) {
            ProfileReason.SELECT -> ProfileEventReason.SELECT
            ProfileReason.FAILOVER -> ProfileEventReason.FAILOVER
            ProfileReason.RETURN -> ProfileEventReason.RETURN
            else -> return
        }
        // Avoid retrying a refused or queued request on every tick. A successful
        // change clears this on the next look by making target the current exit.
        attempts.tried(target, SystemClock.elapsedRealtime())
        submit {
            try {
                if (!valid()) return@submit
                val fresh = reachableProfileExits(DaemonStatus.readOrNull())
                if (!profileSwitchStillValid(profile, decision.reason, previous, target, ip, blocked, fresh)) return@submit
                val result = ExitNodeApply.selectFromProfile(app, accountId, target, ip, ::valid) ?: return@submit
                NetworkProfileStore.record(
                    app, accountId, if (result == ExitNodeApply.Result.Applied) reason else ProfileEventReason.REFUSED,
                    profile.id, target,
                )
            } catch (e: Exception) {
                Log.w("NetworkProfiles", "Cannot apply the chosen exit", e)
            }
        }
    }
}
