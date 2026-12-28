package io.github.bropines.tailscaled.core

import android.content.Context
import io.github.bropines.tailscaled.ui.WidgetUpdates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

// Only display metadata. Never persist message bodies, URLs, paths or sender identities here.
@Serializable
internal data class Arrival(val share: Boolean, val at: Long, val kind: String, val size: Long, val count: Int)

@Serializable
internal data class Receipts(val rows: List<Arrival> = emptyList(), val drop: Int = 0, val share: Int = 0) {
    fun add(row: Arrival) = Receipts((listOf(row) + rows).take(12),
        drop + if (row.share) 0 else 1, share + if (row.share) 1 else 0)

    fun seen(tailShare: Boolean) = if (tailShare) copy(share = 0) else copy(drop = 0)
}

internal object TransferFeed {
    private const val KEY = "recent_receipts_v1"
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    fun read(context: Context, profile: String): Receipts {
        val raw = AccountManager.profilePrefs(context, profile).getString(KEY, null) ?: return Receipts()
        return runCatching { AppJson.decodeFromString(Receipts.serializer(), raw) }.getOrDefault(Receipts())
    }

    fun pending(context: Context, profile: String): Int {
        val dir = TailShare.directory(context, profile)?.absolutePath ?: return 0
        return TailShare.incoming.value.count { it.dir == dir && it.kind == "offer" }
    }

    @Synchronized fun changed(context: Context) {
        changes.value++
        WidgetUpdates.request(context)
    }

    @Synchronized private fun edit(context: Context, profile: String, transform: (Receipts) -> Receipts) {
        if (AccountManager.activeId(context) != profile) return
        val before = read(context, profile)
        val after = transform(before)
        if (before == after) return
        AccountManager.profilePrefs(context, profile).edit()
            .putString(KEY, AppJson.encodeToString(Receipts.serializer(), after)).apply()
        changed(context)
    }

    fun received(context: Context, profile: String, size: Long, event: ShareEvent? = null) =
        edit(context, profile) {
            val kind = event?.type?.takeIf { k -> k in setOf("text", "link", "image", "batch") } ?: "file"
            it.add(Arrival(event != null, System.currentTimeMillis(), kind, size, event?.count ?: 1))
        }

    fun seen(context: Context, profile: String, share: Boolean) = edit(context, profile) { it.seen(share) }
}
