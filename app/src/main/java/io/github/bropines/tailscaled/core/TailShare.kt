package io.github.bropines.tailscaled.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import appctr.Appctr
import appctr.ShareDelegate
import appctr.StartOptions
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.ui.TailShareActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
internal data class PartialDownload(
    val Key: String, val Name: String, val Done: Long, val Total: Long,
)

@Serializable
internal data class ShareReply(
    val ok: Boolean = false,
    val error: String = "",
    val dir: String = "",
    val listening: Boolean = false,
    val partials: List<PartialDownload> = emptyList(),
    val self: String = "",
    val fingerprint: String = "",
    val pins: Map<String, String> = emptyMap(),
    val route: String = "auto",
    @kotlinx.serialization.Transient val links: Map<String, String> = emptyMap(),
    val lanIP: String = "",
    val lanFingerprint: String = "",
    val lanError: String = "",
    val streams: Int = 4,
    val effectiveStreams: Int = 4,
    val quota: Long = 8L shl 30,
    val rate: Long = 0,
    val peers: List<ShareNeighbor> = emptyList(),
) {
    val discoveryActive: Boolean get() = lanIP.isNotEmpty() && lanError.isEmpty()

    // Capture the rendered identity before crossing to IO. The bridge compares
    // this snapshot to its active session, even if the UI has already refreshed.
    fun recipient(peer: String): ShareRecipient? {
        if (!ShareRoutes.allowed(route, peer)) return null
        val pin = pins[peer]?.takeIf { it.isNotBlank() } ?: return null
        if (!listening || self.isBlank() || dir.isBlank() || peer.isBlank()) return null
        return ShareRecipient(dir, peer, self, pin)
    }
}

internal data class ShareRecipient(val dir: String, val peer: String, val self: String, val pin: String)

@Serializable
internal data class ShareEvent(
    val kind: String,
    val dir: String,
    val id: String = "",
    val peerId: String = "",
    val url: String = "",
    val size: Long = 0,
    val self: String = "",
    val type: String = "link",
    val text: String = "",
    val name: String = "",
    val mime: String = "",
    val path: String = "",
    val inFolder: Boolean = false,
    val saveFailed: Boolean = false,
    val done: Long = 0,
    val count: Int = 0,
    val rate: Long = 0,
    val eta: Long = 0,
    val outbound: Boolean = false,
    val uuid: String = "",
)

/** One opt-in and one identity per account. Neither is included in preference backups. */
internal object TailShare {
    private const val CHANNEL = "tailshare"
    private const val NOTIFICATION = 28116
    private val main = Handler(Looper.getMainLooper())
    private val storage = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inbox = MutableStateFlow<List<ShareEvent>>(emptyList())
    val incoming = inbox.asStateFlow()
    // A blocking JNI send can outlive a composition (rotation, back, notification).
    // Only the profile directory survives here. Never retain the URL or an activity.
    private val activeSend = MutableStateFlow<String?>(null)
    val sending = activeSend.asStateFlow()

    fun send(target: ShareRecipient, value: String, link: Boolean): String {
        val (dir, peer, self, pin) = target
        if (!activeSend.compareAndSet(null, dir)) return """{"ok":false,"error":"busy"}"""
        return try {
            if (link) Appctr.shareSendLink(dir, peer, value, self, pin) else Appctr.shareSendText(dir, peer, value, self, pin)
        } finally {
            activeSend.compareAndSet(dir, null)
        }
    }

    fun directory(context: Context, id: String): File? =
        if (id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) File(context.noBackupFilesDir, "tailshare/$id").also {
            ShareFiles.bind(it, File(context.cacheDir, "tailshare/$id"))
        } else null

    fun supported(context: Context) =
        !GlobalSettings.isRootModeEnabled(context) && !GlobalSettings.isTunModeEnabled(context)

    fun enabled(dir: File) = File(dir, "enabled").isFile

    fun configure(context: Context, profile: String, options: StartOptions) {
        val dir = directory(context, profile) ?: return
        val app = context.applicationContext
        ShareFiles.migrate(dir)
        options.shareCacheDir = ShareFiles.payload(dir).absolutePath
        ShareQueue.startup(dir)
        options.shareDir = dir.absolutePath
        options.shareEnabled = supported(context) && enabled(dir)
        options.shareLanIP = if (options.shareEnabled) "managed" else ""
        // The SDK fixes the stream budget at engine creation. Never restart
        // a running transfer on a power or thermal transition.
        options.shareConserve = options.shareEnabled && runCatching {
            val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            power.isPowerSaveMode || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE)
        }.getOrDefault(false)
        if (options.shareEnabled) {
            // The callback can run under bridge lifecycle locks. Never re-enter it here.
            Appctr.setShareDelegate(object : ShareDelegate {
                override fun onShareEvent(json: String) {
                    main.post {
                        val event = runCatching { AppJson.decodeFromString<ShareEvent>(json) }.getOrNull()
                        if (event != null) receive(app, event)
                    }
                }
            })
        }
    }

    fun setEnabled(context: Context, profile: String, on: Boolean): Boolean {
        if (profile != AccountManager.getActiveAccount(context).id || (on && !supported(context))) return false
        val dir = directory(context, profile) ?: return false
        val flag = File(dir, "enabled")
        val saved = runCatching {
            if (on) {
                dir.mkdirs()
                flag.createNewFile() || flag.isFile
            } else !flag.exists() || flag.delete()
        }.getOrDefault(false)
        if (!saved) return false
        if (!on) {
            Appctr.shareDisable(dir.absolutePath)
            File(dir, "lan-ip").delete()
            main.post { clear(context.applicationContext, dir.absolutePath) }
            return true
        }
        return !ProxyState.isActualRunning(context) || TailscaledService.requestApplySettings(context)
    }

    private fun receive(app: Context, event: ShareEvent, processed: Boolean = false) {
        if (event.kind == "closed") return clear(app, event.dir)
        val profile = AccountManager.activeId(app)
        val dir = directory(app, profile) ?: return
        if (event.dir != dir.absolutePath || event.id.isEmpty()) return
        if (event.outbound) {
            ShareQueue.progress(event)
            return
        }
        if (event.kind == "progress") {
            inbox.value = inbox.value.map {
                if (it.id == event.id && it.dir == event.dir) it.copy(kind = "progress", done = event.done, rate = event.rate, eta = event.eta) else it
            }
            return
        }
        if (!enabled(dir)) return
        when (event.kind) {
            "offer", "received" -> {
                if (!processed && event.kind == "received" && event.path.isNotEmpty()) {
                    storage.launch {
                        runCatching { ShareFiles.rememberIncoming(event) }
                        val delivery = runCatching {
                            val ask = event.type != "image" && GlobalSettings.getBoolean(app, "tailshare_offer_save", false)
                            val folder = if (ask) null else TaildropFolder.get(app)
                            if (folder == null) event else {
                                check(AccountManager.activeId(app) == profile)
                                TaildropSave.saveShare(app, folder, event)
                                event.copy(path = "", inFolder = true)
                            }
                        }.getOrElse { event.copy(saveFailed = true) }
                        main.post { receive(app, delivery, processed = true) }
                    }
                    return
                }
                // Do not evict a pending consent prompt to make room for completed messages.
                val all = listOf(event) + inbox.value.filterNot { it.id == event.id && it.dir == event.dir }
                val older = all.filter { it.kind == "received" }.drop(16)
                older.forEach { cancelNotification(app, it) }
                val duplicate = inbox.value.any { it.dir == event.dir && it.id == event.id && it.kind == "received" }
                inbox.value = all - older.toSet()
                if (event.kind == "received" && !duplicate) TransferFeed.received(app, profile, event.size, event)
                else TransferFeed.changed(app)
                runCatching { notify(app, event) }
            }
            "failed" -> {
                inbox.value = inbox.value.map {
                    if (it.id == event.id && it.dir == event.dir && it.kind != "received") it.copy(kind = "failed") else it
                }.let { all -> all - all.filter { it.kind == "failed" }.drop(8).toSet() }
                TransferFeed.changed(app)
                cancelNotification(app, event)
            }
            "expired", "cancelled", "rejected" -> inbox.value.firstOrNull {
                it.id == event.id && it.dir == event.dir && it.kind != "received"
            }?.let { dismiss(app, it) }
        }
    }

    private fun clear(context: Context, dir: String) {
        TailShareViewer.grants.revoke(dir)
        ShareQueue.pausePending(dir)
        inbox.value.filter { it.dir == dir }.forEach { dismiss(context, it) }
    }

    fun decision(context: Context, event: ShareEvent, accept: Boolean) {
        if (event !in inbox.value) return
        if (!accept || event.type !in setOf("image", "file", "batch")) return dismiss(context, event)
        inbox.value = inbox.value.map { if (it == event) it.copy(kind = "progress") else it }
        TransferFeed.changed(context)
        cancelNotification(context, event)
    }

    fun dismiss(context: Context, event: ShareEvent) {
        if (event !in inbox.value) return
        inbox.value = inbox.value - event
        if (event.kind == "offer") TransferFeed.changed(context)
        cancelNotification(context, event)
    }

    private fun cancelNotification(context: Context, event: ShareEvent) {
        NotificationManagerCompat.from(context).cancel(event.id, NOTIFICATION)
    }

    fun canNotify(context: Context): Boolean {
        val manager = NotificationManagerCompat.from(context)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannelCompat(CHANNEL)?.importance != NotificationManagerCompat.IMPORTANCE_NONE
    }

    private fun notify(app: Context, event: ShareEvent) {
        if (!canNotify(app)) return
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val res = wrapContextWithLocale(app)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, res.getString(R.string.tailshare), NotificationManager.IMPORTANCE_HIGH))
        }
        val open = PendingIntent.getActivity(app, NOTIFICATION, Intent(app, TailShareActivity::class.java).putExtra(io.github.bropines.tailscaled.ui.SHARE_INBOX, true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val offer = event.kind == "offer"
        val notification = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_qs_tile)
            .setContentTitle(res.getString(R.string.tailshare))
            .setContentText(res.getString(if (offer) R.string.ts_offer else R.string.ts_received))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setTimeoutAfter(if (offer) 60_000L else 0L)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(event.id, NOTIFICATION, notification)
        } catch (_: SecurityException) {
            // Notifications revoked since canNotify(). The offer remains available in the app.
        }
    }
}
