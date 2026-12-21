package io.github.bropines.tailscaled.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal enum class ProfileEventReason {
    MATCH, NO_MATCH, SELECT, FAILOVER, RETURN, NO_CANDIDATE, MANUAL, REFUSED, DISABLED, SSID_UNAVAILABLE
}

/** Resolve labels only for display. Never copy SSIDs, addresses or raw errors into the journal. */
@Serializable
internal data class ProfileEvent(
    val timeMs: Long,
    val reason: ProfileEventReason,
    val profileId: String = "",
    val exitId: String = "",
)

internal object NetworkProfileStore {
    const val KEY = "network_profiles_v1"
    const val JOURNAL = "network_profile_events_v1"
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    // Unknown transport values must never become ANY, even on a downgrade.
    private val codec = Json { encodeDefaults = true }

    internal fun decode(raw: String?): NetworkProfiles = raw?.let {
        runCatching { codec.decodeFromString<NetworkProfiles>(it) }.getOrNull()
    } ?: NetworkProfiles()

    fun read(context: Context, accountId: String): NetworkProfiles =
        decode(AccountManager.profilePrefs(context, accountId).getString(KEY, null))

    // A profile may be enabled just as an old exit recovers. Order edits with
    // the whole daemon PATCH + preference transaction, without waiting on the UI.
    private val edits = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    fun update(context: Context, accountId: String, transform: (NetworkProfiles) -> NetworkProfiles) {
        val app = context.applicationContext
        edits.launch {
            synchronized(ExitNodeApply) {
                if (AccountManager.activeId(app) != accountId) return@launch
                save(app, accountId, transform(read(app, accountId)))
            }
        }
    }

    @Synchronized
    private fun save(context: Context, accountId: String, profiles: NetworkProfiles) {
        val old = read(context, accountId)
        if (old == profiles) return
        write(context, accountId, profiles)
        if (old.enabled && !profiles.enabled) record(context, accountId, ProfileEventReason.DISABLED)
    }

    private fun write(context: Context, accountId: String, profiles: NetworkProfiles) {
        val editor = AccountManager.profilePrefs(context, accountId).edit()
        // Opting in supersedes a temporary direct route. A late recovery of the
        // old, paused exit must not disable the new profile or select an unlisted node.
        if (profiles.enabled) with(ExitNodeGuard) { editor.clearPause() }
        editor.putString(KEY, codec.encodeToString(profiles)).apply()
        revision.value++
    }

    @Synchronized
    fun manual(context: Context, accountId: String) {
        val old = read(context, accountId)
        if (!old.enabled) return
        write(context, accountId, old.copy(enabled = false))
        record(context, accountId, ProfileEventReason.MANUAL)
    }

    fun journal(context: Context, accountId: String): List<ProfileEvent> {
        val raw = AccountManager.profilePrefs(context, accountId).getString(JOURNAL, null) ?: return emptyList()
        return runCatching { codec.decodeFromString<List<ProfileEvent>>(raw) }.getOrDefault(emptyList())
    }

    internal fun prepend(events: List<ProfileEvent>, event: ProfileEvent): List<ProfileEvent> {
        if (events.firstOrNull()?.copy(timeMs = event.timeMs) == event) return events
        return listOf(event) + events.take(49)
    }

    @Synchronized
    fun record(context: Context, accountId: String, reason: ProfileEventReason, profileId: String = "", exitId: String = "") {
        val old = journal(context, accountId)
        val updated = prepend(old, ProfileEvent(System.currentTimeMillis(), reason, profileId, exitId))
        if (old === updated) return
        AccountManager.profilePrefs(context, accountId).edit().putString(JOURNAL, codec.encodeToString(updated)).apply()
        revision.value++
    }

    @Synchronized
    fun clearJournal(context: Context, accountId: String) {
        AccountManager.profilePrefs(context, accountId).edit().remove(JOURNAL).apply()
        revision.value++
    }
}
