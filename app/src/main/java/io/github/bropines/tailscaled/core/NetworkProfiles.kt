package io.github.bropines.tailscaled.core

import kotlinx.serialization.Serializable

@Serializable
internal enum class ProfileTransport { ANY, WIFI, MOBILE, ETHERNET }

/** A physical network. A redacted or unavailable Wi-Fi name is null. */
internal data class NetworkLink(val transport: ProfileTransport, val ssid: String? = null)

/** Exit StableIDs are scoped to one account and ordered from most to least preferred. */
@Serializable
internal data class NetworkProfile(
    val id: String,
    val name: String = "",
    val transport: ProfileTransport = ProfileTransport.ANY,
    val ssid: String = "",
    val exits: List<String> = emptyList(),
    val autoReturn: Boolean = true,
)

@Serializable
internal data class NetworkProfiles(
    val enabled: Boolean = false,
    val pinned: String? = null,
    val entries: List<NetworkProfile> = emptyList(),
) {
    /** Pin, exact Wi-Fi name, transport, then any network. Ties follow the displayed order. */
    fun match(link: NetworkLink?): NetworkProfile? {
        if (!enabled) return null
        if (pinned != null) return entries.firstOrNull { it.id == pinned }
        link ?: return null
        if (link.transport == ProfileTransport.WIFI && !link.ssid.isNullOrEmpty() &&
            link.ssid != "<unknown ssid>"
        ) {
            entries.firstOrNull { it.transport == ProfileTransport.WIFI && it.ssid == link.ssid }?.let { return it }
        }
        return entries.firstOrNull { it.transport == link.transport && it.ssid.isEmpty() }
            ?: entries.firstOrNull { it.transport == ProfileTransport.ANY && it.ssid.isEmpty() }
    }

    /** Removing an explicit pin must not silently activate a different profile. */
    fun without(id: String): NetworkProfiles {
        val remaining = entries.filterNot { it.id == id }
        return copy(
            entries = remaining,
            pinned = pinned?.takeUnless { it == id },
            enabled = enabled && remaining.isNotEmpty() && pinned != id,
        )
    }
}

internal enum class ProfileReason { SELECT, FAILOVER, RETURN, WAIT_FAILURE, WAIT_RETURN, NO_CANDIDATE, STAY }

/** A null target always leaves the current route alone, including during a complete outage. */
internal data class ProfileDecision(
    val reason: ProfileReason,
    val targetId: String? = null,
    val retryInMs: Long? = null,
)

/**
 * Try every eligible exit once before starting a new pass. Individual cooldowns
 * would let a slow first and second probe starve the third candidate forever.
 * Never confuse a temporarily blocked backup with a failure of the current node.
 */
internal class ProfileAttemptRound {
    private val attempted = mutableSetOf<String>()
    private var retryAt = 0L
    private var lastSelection: String? = null
    private var wasOnline = false

    fun reset() {
        attempted.clear()
        retryAt = 0L
    }

    fun tried(id: String, nowMs: Long) {
        attempted += id
        retryAt = nowMs + ProfileFailover.RETURN_GRACE_MS
    }

    fun blocked(profile: NetworkProfile, current: String, available: Set<String>, nowMs: Long): Set<String> {
        val online = current in available
        // With a working current exit, only higher priorities are candidates.
        val eligible = if (online) profile.exits.takeWhile { it != current } else profile.exits
        if (lastSelection != current || wasOnline != online ||
            (nowMs >= retryAt && eligible.none { it in available && it !in attempted })
        ) reset()
        lastSelection = current
        wasOnline = online
        return attempted.toSet()
    }
}

/**
 * One instance per service, called serially with fresh observations and monotonic time.
 * Reset on account or link changes, manual override and loss of trustworthy status.
 * The caller supplies eligible exit nodes only. No fallback to an unlisted node or direct mode.
 */
internal class ProfileFailover {
    private data class Pending(
        val profile: NetworkProfile,
        val currentId: String,
        val returningTo: String?,
        val sinceMs: Long,
    )

    private var pending: Pending? = null

    fun reset() {
        pending = null
    }

    fun evaluate(
        profile: NetworkProfile,
        currentId: String?,
        online: Set<String>,
        nowMs: Long,
    ): ProfileDecision {
        val previous = pending
        reset()
        val preferred = profile.exits.firstOrNull { it.isNotBlank() && it in online }
            ?: return ProfileDecision(ProfileReason.NO_CANDIDATE)
        if (currentId.isNullOrBlank() || currentId !in profile.exits) {
            return ProfileDecision(ProfileReason.SELECT, preferred)
        }
        val returning = currentId in online
        if (currentId == preferred || (returning && !profile.autoReturn)) {
            return ProfileDecision(ProfileReason.STAY)
        }

        // Confirm failure of the current node independently of which backup is available.
        // On recovery, require the same higher-priority node for the whole return interval.
        val returningTo = preferred.takeIf { returning }
        val observation = previous?.takeIf {
            it.profile == profile && it.currentId == currentId &&
                it.returningTo == returningTo && nowMs >= it.sinceMs
        } ?: Pending(profile, currentId, returningTo, nowMs)
        val grace = if (returning) RETURN_GRACE_MS else FAILURE_GRACE_MS
        val remaining = grace - (nowMs - observation.sinceMs)
        if (remaining > 0) {
            pending = observation
            return ProfileDecision(
                if (returning) ProfileReason.WAIT_RETURN else ProfileReason.WAIT_FAILURE,
                retryInMs = remaining,
            )
        }
        // The failure belongs to the old exit, not the candidate. Keep it
        // confirmed while trying another backup if this one fails the probe.
        if (!returning) pending = observation
        return ProfileDecision(if (returning) ProfileReason.RETURN else ProfileReason.FAILOVER, preferred)
    }

    companion object {
        const val FAILURE_GRACE_MS = 20_000L
        const val RETURN_GRACE_MS = 60_000L
    }
}
