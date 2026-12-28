package io.github.bropines.tailscaled.core

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.util.UUID

/** An opaque, short-lived capability. Never expose a filesystem root or trust a URI path. */
internal class ShareViewerGrants {
    private data class Grant(val event: ShareEvent, val issued: Long)
    private val grants = linkedMapOf<String, Grant>()

    @Synchronized
    fun issue(event: ShareEvent, now: Long): String {
        require(event.type == "file" || event.type == "image")
        ShareFiles.received(event)
        while (grants.size >= 32) grants.remove(grants.keys.first())
        val token = UUID.randomUUID().toString()
        grants[token] = Grant(event, now)
        return token
    }

    @Synchronized
    fun resolve(token: String, dir: String, now: Long): ShareEvent? {
        val grant = grants[token] ?: return null
        if (now - grant.issued !in 0L until 15 * 60_000L || grant.event.dir != dir) {
            grants.remove(token)
            return null
        }
        return grant.event
    }

    @Synchronized
    fun revoke(dir: String) {
        grants.entries.removeAll { it.value.event.dir == dir }
    }
}

class TailShareViewer : ContentProvider() {
    companion object {
        internal val grants = ShareViewerGrants()

        internal fun openIntent(app: Context, event: ShareEvent): Intent {
            val active = TailShare.directory(app, AccountManager.activeId(app))
            require(active != null && active.absolutePath == event.dir && TailShare.enabled(active))
            val token = grants.issue(event, SystemClock.elapsedRealtime())
            val uri = Uri.Builder().scheme("content").authority(app.packageName + ".tailshare")
                .appendPath(token).build()
            return Intent.createChooser(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, ShareFiles.mime(event.mime))
                clipData = ClipData.newRawUri("TailShare", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, null)
        }
    }

    override fun onCreate() = true

    private fun resolve(uri: Uri): ShareEvent {
        val app = requireNotNull(context)
        val active = TailShare.directory(app, AccountManager.activeId(app)) ?: throw FileNotFoundException()
        val token = uri.pathSegments.singleOrNull() ?: throw FileNotFoundException()
        val event = grants.resolve(token, active.absolutePath, SystemClock.elapsedRealtime())
        if (event == null || !TailShare.enabled(active)) throw FileNotFoundException()
        return event
    }

    override fun getType(uri: Uri): String? =
        runCatching { ShareFiles.mime(resolve(uri).mime) }.getOrNull()

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val event = resolve(uri)
        val fields = mapOf(OpenableColumns.DISPLAY_NAME to ShareFiles.name(event.name), OpenableColumns.SIZE to event.size)
        val names = projection?.filter { it in fields } ?: fields.keys.toList()
        return MatrixCursor(names.toTypedArray(), 1).apply { addRow(names.map { fields[it] }) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        val file = runCatching { ShareFiles.received(resolve(uri)) }.getOrNull() ?: throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
}
