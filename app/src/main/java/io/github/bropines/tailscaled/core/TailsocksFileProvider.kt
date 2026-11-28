package io.github.bropines.tailscaled.core
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.BuildConfig

import io.github.bropines.tailscaled.admin.*
import io.github.bropines.tailscaled.models.*
import io.github.bropines.tailscaled.ui.*

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.util.Locale
import java.text.SimpleDateFormat
import java.util.Date

/** The wait before a tailnet that listed no device is asked again (queryWebDavChildDocuments). */
private const val EMPTY_TAILNET_RETRY_MS = 1_000L

class TailsocksFileProvider : DocumentsProvider() {
    private val DEFAULT_ROOT_ID = "tailsocks_root"

    private val DEFAULT_ROOT_PROJECTION: Array<String> = arrayOf(
        DocumentsContract.Root.COLUMN_ROOT_ID,
        DocumentsContract.Root.COLUMN_MIME_TYPES,
        DocumentsContract.Root.COLUMN_FLAGS,
        DocumentsContract.Root.COLUMN_ICON,
        DocumentsContract.Root.COLUMN_TITLE,
        DocumentsContract.Root.COLUMN_SUMMARY,
        DocumentsContract.Root.COLUMN_DOCUMENT_ID
    )

    private val DEFAULT_DOCUMENT_PROJECTION: Array<String> = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_SUMMARY,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        DocumentsContract.Document.COLUMN_FLAGS,
        DocumentsContract.Document.COLUMN_SIZE
    )

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        
        // Root 1: Taildrop
        result.newRow().apply {
            add(DocumentsContract.Root.COLUMN_ROOT_ID, DEFAULT_ROOT_ID)
            add(DocumentsContract.Root.COLUMN_SUMMARY, "Taildrop files")
            add(DocumentsContract.Root.COLUMN_FLAGS, DocumentsContract.Root.FLAG_LOCAL_ONLY or DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD)
            add(DocumentsContract.Root.COLUMN_TITLE, "TailSocks Taildrop")
            add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, "root")
            add(DocumentsContract.Root.COLUMN_ICON, R.mipmap.ic_launcher)
            add(DocumentsContract.Root.COLUMN_MIME_TYPES, "*/*")
        }
        
        // Root 2: Taildrive
        val activeAccount = AccountManager.getActiveAccount(context ?: return result)
        val driveDocId = "drive_root:${activeAccount.id}"
        result.newRow().apply {
            add(DocumentsContract.Root.COLUMN_ROOT_ID, "taildrive_root")
            add(DocumentsContract.Root.COLUMN_SUMMARY, "Taildrive shares")
            add(DocumentsContract.Root.COLUMN_FLAGS, DocumentsContract.Root.FLAG_SUPPORTS_CREATE or DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD)
            add(DocumentsContract.Root.COLUMN_TITLE, "Taildrive")
            add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, driveDocId)
            add(DocumentsContract.Root.COLUMN_ICON, R.mipmap.ic_launcher)
            add(DocumentsContract.Root.COLUMN_MIME_TYPES, "*/*")
        }
        
        return result
    }

    override fun queryDocument(documentId: String?, projection: Array<out String>?): Cursor {
        val docId = documentId ?: "root"
        if (docId.startsWith("drive_root") || docId.startsWith("drive_account:") || docId.startsWith("drive_path:")) {
            return queryWebDavDocument(docId, projection)
        }

        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val file = getFileForDocId(docId)
        if (!file.exists()) throw FileNotFoundException("no such document")

        val displayName = when {
            docId == "root" -> "TailSocks"
            docId.startsWith("account:") -> {
                val accId = docId.substring("account:".length)
                AccountManager.getAccounts(context!!).find { it.id == accId }?.name ?: file.name
            }
            else -> file.name
        }
        
        var flags = 0
        if (file.isDirectory) {
            // Do not allow creating files externally, only view/delete
        } else if (docId != "root" && !docId.startsWith("account:")) {
            flags = flags or DocumentsContract.Document.FLAG_SUPPORTS_DELETE
        }

        result.newRow().apply {
            add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, docId)
            add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, displayName)
            add(DocumentsContract.Document.COLUMN_SIZE, if (file.isDirectory) 0 else file.length())
            add(DocumentsContract.Document.COLUMN_MIME_TYPE, getTypeForFile(file))
            add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, file.lastModified())
            add(DocumentsContract.Document.COLUMN_FLAGS, flags)
        }
        return result
    }

    private fun queryWebDavDocument(documentId: String, projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val context = context ?: return result
        
        if (documentId.startsWith("drive_root")) {
            result.newRow().apply {
                add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, documentId)
                add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, "Taildrive")
                add(DocumentsContract.Document.COLUMN_SIZE, 0)
                add(DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.MIME_TYPE_DIR)
                add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, 0)
                add(DocumentsContract.Document.COLUMN_FLAGS, 0)
            }
            return result
        }
        
        if (documentId.startsWith(DriveDocId.PREFIX)) {
            val id = driveId(documentId)
            // On a thread of ours: this one carries the caller's StrictMode policy, and a caller on its
            // main thread — a player asking for the name and size of the file it is about to play — has
            // none of the network (see ProviderWorker).
            val client = TaildriveClient(context, id.accountId)
            val document = try {
                ProviderWorker.run { DriveDocuments.resolve(id, client::stat, client::list, this::getMimeTypeForName) }
            } catch (e: FileNotFoundException) {
                throw e
            } catch (e: Exception) {
                // Only the class: a message may carry an address.
                android.util.Log.w("Taildrive", "document query: ${e.javaClass.simpleName}")
                throw FileNotFoundException("Taildrive is not available")
            }
            if (document.size == null) android.util.Log.i("Taildrive", "document answered from its name: the request did not")
            result.newRow().apply {
                add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, documentId)
                add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, document.name)
                add(DocumentsContract.Document.COLUMN_SIZE, document.size)
                add(DocumentsContract.Document.COLUMN_MIME_TYPE, document.mime)
                add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, document.modified)
                add(DocumentsContract.Document.COLUMN_FLAGS, document.flags)
            }
        }
        return result
    }

    override fun queryChildDocuments(parentDocumentId: String?, projection: Array<out String>?, sortOrder: String?): Cursor {
        val parentId = parentDocumentId ?: "root"
        if (parentId.startsWith("drive_root") || parentId.startsWith("drive_account:") || parentId.startsWith("drive_path:")) {
            // Off the binder thread, which carries the caller's StrictMode policy (see ProviderWorker).
            return try {
                ProviderWorker.run { queryWebDavChildDocuments(parentId, projection) }
            } catch (e: Exception) {
                android.util.Log.w("Taildrive", "listing: ${e.javaClass.simpleName}")
                MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
            }
        }

        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val context = context ?: return result
        
        if (parentId == "root") {
            val accounts = AccountManager.getAccounts(context)
            for (account in accounts) {
                val accountDir = TaildropPaths.ensureDir(context, account.id)
                
                result.newRow().apply {
                    add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, "account:${account.id}")
                    add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, account.name)
                    add(DocumentsContract.Document.COLUMN_SIZE, 0)
                    add(DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.MIME_TYPE_DIR)
                    add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, accountDir.lastModified())
                    add(DocumentsContract.Document.COLUMN_FLAGS, 0)
                }
            }
        } else if (parentId.startsWith("account:")) {
            val accId = parentId.substring("account:".length)
            // The id arrives from the SAF client, so it is checked before it
            // becomes a path component.
            if (!TaildropPaths.isSafeAccountId(accId)) return result
            val dir = TaildropPaths.ensureDir(context, accId)
            dir.listFiles()?.forEach { file ->
                if (!file.name.startsWith(".")) {
                    result.newRow().apply {
                        add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, "file:$accId/${file.name}")
                        add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, file.name)
                        add(DocumentsContract.Document.COLUMN_SIZE, file.length())
                        add(DocumentsContract.Document.COLUMN_MIME_TYPE, getTypeForFile(file))
                        add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, file.lastModified())
                        add(DocumentsContract.Document.COLUMN_FLAGS, DocumentsContract.Document.FLAG_SUPPORTS_DELETE)
                    }
                }
            }
        }
        return result
    }

    private fun queryWebDavChildDocuments(parentDocumentId: String, projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val context = context ?: return result

        if (parentDocumentId.startsWith("drive_root") || parentDocumentId.startsWith("drive_account:")) {
            val accId = if (parentDocumentId.startsWith("drive_root")) {
                if (parentDocumentId.contains(":")) {
                    parentDocumentId.substringAfter(":")
                } else {
                    AccountManager.activeId(context)
                }
            } else {
                parentDocumentId.substring("drive_account:".length)
            }
            // The daemon off, or a policy that gives this device no Taildrive: say so before the
            // request that would be closed without an answer.
            TaildriveBrowse.listingBlock(context)?.let { block ->
                result.extras = Bundle().apply { putString(DocumentsContract.EXTRA_ERROR, unavailableReason(context, block)) }
                return result
            }
            val client = TaildriveClient(context, accId)
            try {
                // The root: nothing below it was forwarded, so no stale gateway to ask past.
                val list = client.list("/")
                for (file in list) {
                    val cleanHref = file.href.trimEnd('/')
                    if (cleanHref.isNotEmpty() && cleanHref != "/") addDriveRow(result, accId, file, summary = null)
                }
            } catch (e: Exception) {
                // The class only: a message may carry an address.
                android.util.Log.e("Taildrive", "Error querying drive root children: ${e.javaClass.simpleName}")
                result.extras = Bundle().apply { putString(DocumentsContract.EXTRA_ERROR, unavailableReason(context, e, depth = 0)) }
            }
            return result
        }

        if (parentDocumentId.startsWith("drive_path:")) {
            val parentId = driveId(parentDocumentId)
            val accId = parentId.accountId
            val parentPath = parentId.path
            TaildriveBrowse.listingBlock(context)?.let { block ->
                result.extras = Bundle().apply { putString(DocumentsContract.EXTRA_ERROR, unavailableReason(context, block)) }
                return result
            }
            val client = TaildriveClient(context, accId)
            try {
                // Asked again once, quietly, after a stale gateway from a device or below — the
                // first request after the other device's daemon restarted — as the app's own
                // browser does (TaildriveBrowse.list): the picker showed the error it hides.
                val normalizedParent = parentPath.trimEnd('/')
                fun listChildren() = TaildriveBrowse.retryingStale(depthOf(parentPath)) { client.list(parentPath) }
                    .filter { file ->
                        val cleanHref = file.href.trimEnd('/')
                        cleanHref != normalizedParent && cleanHref.startsWith(normalizedParent)
                    }
                // A tailnet with no device in it is asked once more, a moment later. Just after
                // Taildrive's settings change the daemon answered the tailnet with no devices for
                // a while (seen on the POCO, 2026-11-29), and the picker keeps an empty folder as
                // it got it: "Nothing here" until it was left and opened again.
                val entries = listChildren().ifEmpty {
                    if (depthOf(normalizedParent) == 1) { Thread.sleep(EMPTY_TAILNET_RETRY_MS); listChildren() } else emptyList()
                }
                // A node's share list comes from the node's daemon; the share's contents
                // come from its file server, which on Windows and macOS lives in the
                // Tailscale app. With that app closed the share still lists and then
                // answers 500 to everything inside, so probe each share here and say so.
                val summaries = if (isNodeLevel(normalizedParent)) shareSummaries(context, client, entries) else emptyMap()
                // An empty folder says why when it can: nobody shares, or nothing is shared with us.
                if (entries.isEmpty()) emptyInfo(context, depthOf(normalizedParent))?.let { info ->
                    result.extras = Bundle().apply { putString(DocumentsContract.EXTRA_INFO, info) }
                }

                for (file in entries) addDriveRow(result, accId, file, summaries[file.href.trimEnd('/')])
            } catch (e: Exception) {
                // A device that shares nothing answers its root with 404: an empty device, as in
                // the app's own browser (TaildriveBrowse.sharesNothing), not "not found".
                if (TaildriveBrowse.sharesNothing(e, depthOf(parentPath))) {
                    emptyInfo(context, depthOf(parentPath))?.let { info ->
                        result.extras = Bundle().apply { putString(DocumentsContract.EXTRA_INFO, info) }
                    }
                    return result
                }
                android.util.Log.e("Taildrive", "Error querying drive_path children: ${e.javaClass.simpleName}")
                val name = parentPath.trimEnd('/').substringAfterLast("/")
                result.extras = Bundle().apply {
                    putString(DocumentsContract.EXTRA_ERROR, "$name: ${unavailableReason(context, e, depthOf(parentPath))}")
                }
            }
        }
        return result
    }

    /** One row of a Taildrive listing: [file] of profile [accId], with [summary] under its name when there is one. */
    private fun addDriveRow(result: MatrixCursor, accId: String, file: WebDavFile, summary: String?) {
        val isDir = file.isDirectory
        val name = file.getDisplayName()
        result.newRow().apply {
            add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, "drive_path:$accId:${file.href.trimEnd('/')}")
            add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, name)
            add(DocumentsContract.Document.COLUMN_SUMMARY, summary)
            add(DocumentsContract.Document.COLUMN_SIZE, if (isDir) 0 else file.size)
            add(DocumentsContract.Document.COLUMN_MIME_TYPE, if (isDir) DocumentsContract.Document.MIME_TYPE_DIR else getMimeTypeForName(name))
            add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, file.lastModified)
            add(DocumentsContract.Document.COLUMN_FLAGS, DriveDocuments.flagsOf(isDir))
        }
    }
    /** `/<tailnet>/<node>`: the level whose children are the node's shares. */
    private fun isNodeLevel(path: String): Boolean = depthOf(path) == 2

    /** How many names a path has: the root 0, a tailnet 1, a device 2 (see [DriveError.DEVICE_DEPTH]). */
    private fun depthOf(path: String): Int = path.split('/').count { it.isNotEmpty() }

    /** What an empty folder at [depth] means, for the picker to show; null where there is nothing to say. */
    private fun emptyInfo(context: Context, depth: Int): String? = when (depth) {
        1 -> AppStrings.of(context).getString(R.string.taildrive_browser_empty_devices)
        2 -> AppStrings.of(context).getString(R.string.taildrive_browser_empty_shares)
        else -> null
    }

    /**
     * One OPTIONS per share, in parallel. Returns a reason for every share that did not
     * answer 200, keyed by its href without the trailing slash; nothing for the healthy ones.
     */
    private fun shareSummaries(context: Context, client: TaildriveClient, shares: List<WebDavFile>): Map<String, String> {
        val dirs = shares.filter { it.isDirectory }
        if (dirs.isEmpty()) return emptyMap()
        return runBlocking {
            dirs.map { share ->
                async(Dispatchers.IO) {
                    val reason = try {
                        val code = client.probe(share.href)
                        if (code == 200) null else unavailableReason(context, WebDavHttpException("OPTIONS", code, ""), depthOf(share.href))
                    } catch (e: Exception) {
                        unavailableReason(context, e, depthOf(share.href))
                    }
                    reason?.let { share.href.trimEnd('/') to it }
                }
            }.awaitAll().filterNotNull().toMap()
        }
    }

    /**
     * The reason a share or folder could not be listed, in the user's words: what [DriveError]
     * makes of the failure at [depth], never the exception's own text (it may name an address).
     */
    private fun unavailableReason(context: Context, e: Exception, depth: Int): String =
        unavailableReason(context, DriveError.from(e, depth))

    private fun unavailableReason(context: Context, error: DriveError): String =
        AppStrings.of(context).getString(documentReasonRes(error))

    private fun getMimeTypeForName(name: String): String {
        // The app's own table first: the platform's lacks mkv, opus, m4v on older Android, and the
        // type is what decides which players a file is offered to.
        DriveMime.guess(name).takeIf { it != DriveMime.FALLBACK }?.let { return it }
        val lastDot = name.lastIndexOf('.')
        if (lastDot >= 0) {
            val extension = name.substring(lastDot + 1).lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            if (mime != null) return mime
        }
        return "application/octet-stream"
    }

    override fun openDocument(documentId: String?, mode: String?, signal: CancellationSignal?): ParcelFileDescriptor {
        val docId = documentId ?: throw FileNotFoundException("Document ID is null")
        if (docId.startsWith(DriveDocId.PREFIX)) {
            val id = driveId(docId)
            return if (OpenModes.writes(mode)) {
                openWebDavDocumentWrite(id.accountId, id.path)
            } else {
                openWebDavDocumentRead(id.accountId, id.path)
            }
        }

        val file = getFileForDocId(docId)
        if (file.isDirectory) {
            throw FileNotFoundException("Directory cannot be opened as a file")
        }
        // parseMode throws IllegalArgumentException for a mode it does not know, and a null one a
        // NullPointerException: both would cross the binder as they are.
        val standardMode = mode ?: "r"
        if (!OpenModes.isStandard(standardMode)) throw FileNotFoundException("Unsupported mode")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(standardMode))
    }

    private fun openWebDavDocumentRead(accountId: String, path: String): ParcelFileDescriptor {
        val context = context ?: throw FileNotFoundException("Context is null")
        // With the daemon off there is no tailnet to read from: say so now, not in the first read of a descriptor.
        if (!ProxyState.isActualRunning(context)) throw FileNotFoundException("Taildrive is not running")
        val client = TaildriveClient(context, accountId)
        // Seeking switched on (Settings → Sharing & access): a descriptor the reader can seek in,
        // where the platform has one (API 26) and the share's server answers byte ranges. Every
        // read of it is a round trip through this app, so a copy is slower — much slower with
        // TailSocks off the screen. Otherwise, and as the way out, the pipe below: start to end,
        // at the speed of the network. Only reads come here: openDocument sends every mode with a
        // "w" in it the other way.
        if (TaildriveSeek.contentSeeks(context)) {
            TaildriveDescriptor.open(context) { client.rangeUpstream(path) }?.let { return it }
        }

        val pipe = ParcelFileDescriptor.createReliablePipe()
        val readFd = pipe[0]
        val writeFd = pipe[1]
        // A thread of its own at the highest priority: another app waits on it, and TailSocks is in
        // the background then.
        Thread({
            var input: InputStream? = null
            try {
                input = client.getDownloadStream(path)
                val output = ParcelFileDescriptor.AutoCloseOutputStream(writeFd)
                input.copyTo(output, PIPE_BUFFER)
                output.close()
            } catch (e: Exception) {
                android.util.Log.e("Taildrive", "Error reading file from WebDAV: ${e.javaClass.simpleName}")
                try {
                    writeFd.closeWithError("Read error")
                } catch (ex: Exception) {}
            } finally {
                try { input?.close() } catch (e: Exception) {}
            }
        }, "taildrive-pipe").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
        }.start()
        return readFd
    }

    private fun openWebDavDocumentWrite(accountId: String, path: String): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createReliablePipe()
        val readFd = pipe[0]
        val writeFd = pipe[1]
        
        val client = TaildriveClient(context!!, accountId)
        val scope = CoroutineScope(Dispatchers.IO)
        
        scope.launch {
            var input: ParcelFileDescriptor.AutoCloseInputStream? = null
            var output: BridgeOutputStream? = null
            try {
                output = client.getUploadStream(path)
                input = ParcelFileDescriptor.AutoCloseInputStream(readFd)
                input.copyTo(output)
                // Ends the body and waits for the answer: a refusal is thrown here.
                output.close()
            } catch (e: Exception) {
                android.util.Log.e("Taildrive", "Error writing file to WebDAV: ${e.javaClass.simpleName}")
                // A copy that failed half way must not finish as a shorter file.
                output?.abort()
                try {
                    readFd.closeWithError("Write error")
                } catch (ex: Exception) {}
            } finally {
                try { input?.close() } catch (e: Exception) {}
            }
        }
        return writeFd
    }

    override fun deleteDocument(documentId: String?) {
        val docId = documentId ?: throw FileNotFoundException("Document ID is null")
        if (docId == "root" || docId.startsWith("drive_root") || docId.startsWith("account:") || docId.startsWith("drive_account:")) {
            throw FileNotFoundException("Cannot delete root or account folder")
        }
        
        if (docId.startsWith("drive_path:")) {
            val id = driveId(docId)
            val client = TaildriveClient(context!!, id.accountId)
            try {
                ProviderWorker.run { client.delete(id.path) }
            } catch (e: Exception) {
                throw FileNotFoundException("Failed to delete WebDAV document (${e.javaClass.simpleName})")
            }
            return
        }
        
        val file = getFileForDocId(docId)
        if (file.exists() && !file.isDirectory) {
            file.delete()
        }
    }

    override fun createDocument(
        parentDocumentId: String?,
        mimeType: String?,
        displayName: String?
    ): String {
        val parentId = parentDocumentId ?: throw FileNotFoundException("Parent ID is null")
        val name = displayName ?: throw FileNotFoundException("Display name is null")
        
        if (parentId.startsWith("drive_root") || parentId.startsWith("drive_path:") || parentId.startsWith("drive_account:")) {
            // The name is the caller's and becomes the last step of a path: one name, or nothing.
            if (!DrivePaths.isName(name)) throw FileNotFoundException("Invalid display name")
            val parent = if (parentId.startsWith("drive_path:")) driveId(parentId) else null
            val accId = if (parentId.startsWith("drive_root")) {
                if (parentId.contains(":")) {
                    parentId.substringAfter(":")
                } else {
                    AccountManager.getActiveAccount(context!!)?.id ?: throw FileNotFoundException("No active account")
                }
            } else if (parentId.startsWith("drive_account:")) {
                parentId.substring("drive_account:".length)
            } else {
                parent!!.accountId
            }
            val parentPath = parent?.path ?: ""
            
            val cleanParent = parentPath.trimEnd('/')
            val childPath = "$cleanParent/$name"
            val client = TaildriveClient(context!!, accId)
            
            try {
                ProviderWorker.run {
                    if (DocumentsContract.Document.MIME_TYPE_DIR == mimeType) {
                        client.createFolder(childPath)
                    } else {
                        client.createEmptyFile(childPath)
                    }
                }
                return "drive_path:$accId:$childPath"
            } catch (e: Exception) {
                throw FileNotFoundException("Failed to create WebDAV document (${e.javaClass.simpleName})")
            }
        }
        throw FileNotFoundException("Create document not supported for Taildrop")
    }

    override fun renameDocument(documentId: String?, displayName: String?): String {
        val docId = documentId ?: throw FileNotFoundException("Document ID is null")
        val name = displayName ?: throw FileNotFoundException("Display name is null")
        
        if (docId.startsWith("drive_path:")) {
            // The new name is the caller's and replaces the last step of the path: one name, or nothing.
            if (!DrivePaths.isName(name)) throw FileNotFoundException("Invalid display name")
            val id = driveId(docId)
            val accId = id.accountId
            val oldPath = id.path
            
            val idx = oldPath.trimEnd('/').lastIndexOf('/')
            val parentPath = if (idx >= 0) oldPath.substring(0, idx) else ""
            val newPath = "$parentPath/$name"
            
            val client = TaildriveClient(context!!, accId)
            try {
                ProviderWorker.run { client.move(oldPath, newPath) }
                return "drive_path:$accId:$newPath"
            } catch (e: Exception) {
                throw FileNotFoundException("Failed to rename WebDAV document (${e.javaClass.simpleName})")
            }
        }
        throw FileNotFoundException("Rename not supported for Taildrop")
    }

    override fun moveDocument(
        sourceDocumentId: String?,
        sourceParentDocumentId: String?,
        targetParentDocumentId: String?
    ): String {
        val docId = sourceDocumentId ?: throw FileNotFoundException("Source Document ID is null")
        val targetParentId = targetParentDocumentId ?: throw FileNotFoundException("Target Parent ID is null")
        
        if (docId.startsWith("drive_path:") && targetParentId.startsWith("drive_path:")) {
            val source = driveId(docId)
            val accId = source.accountId
            val oldPath = source.path
            val targetParentPath = driveId(targetParentId).path
            
            val name = source.name
            val newPath = "${targetParentPath.trimEnd('/')}/$name"
            
            val client = TaildriveClient(context!!, accId)
            try {
                ProviderWorker.run { client.move(oldPath, newPath) }
                return "drive_path:$accId:$newPath"
            } catch (e: Exception) {
                throw FileNotFoundException("Failed to move WebDAV document (${e.javaClass.simpleName})")
            }
        }
        throw FileNotFoundException("Move only supported within Taildrive")
    }

    private fun getFileForDocId(docId: String): File {
        val context = context ?: throw FileNotFoundException("Context is null")
        if (docId == "root") {
            return context.filesDir
        }
        if (docId.startsWith("account:")) {
            val accId = docId.substring("account:".length)
            if (!TaildropPaths.isSafeAccountId(accId)) {
                throw FileNotFoundException("Invalid account ID")
            }
            return TaildropPaths.ensureDir(context, accId)
        }
        if (docId.startsWith("file:")) {
            val path = docId.substring("file:".length)
            val parts = path.split("/", limit = 2)
            if (parts.size == 2) {
                val accId = parts[0]
                val fileName = parts[1]
                if (!TaildropPaths.isSafeAccountId(accId) || fileName.contains("/") || fileName.contains("..")) {
                    throw FileNotFoundException("Invalid file path")
                }
                TaildropPaths.migrate(context, accId)
                return File(TaildropPaths.dir(context, accId), fileName)
            }
        }
        throw FileNotFoundException("Document ID not found: $docId")
    }

    // What this provider does not do. The framework's defaults for these throw
    // UnsupportedOperationException, which crosses the binder as it is, and any client with a grant
    // may call them whatever a document's flags say — a file manager asking for a thumbnail of every
    // row, a player for the metadata of the file it opens. Each gets the answer a missing file gets,
    // or an empty one.

    override fun openDocumentThumbnail(documentId: String?, sizeHint: Point?, signal: CancellationSignal?): AssetFileDescriptor? =
        throw FileNotFoundException("No thumbnails")

    override fun getDocumentMetadata(documentId: String): Bundle? = null

    override fun queryRecentDocuments(rootId: String?, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)

    override fun querySearchDocuments(rootId: String?, query: String?, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)

    override fun copyDocument(sourceDocumentId: String?, targetParentDocumentId: String?): String =
        throw FileNotFoundException("Copy not supported")

    override fun removeDocument(documentId: String?, parentDocumentId: String?) {
        throw FileNotFoundException("Remove not supported")
    }

    override fun isChildDocument(parentDocumentId: String?, documentId: String?): Boolean {
        if (parentDocumentId == null || documentId == null) return false
        
        // Handle Taildrop
        if (parentDocumentId == "root") {
            return documentId.startsWith("account:") || documentId.startsWith("file:")
        }
        if (parentDocumentId.startsWith("account:")) {
            val accId = parentDocumentId.substring("account:".length)
            return documentId.startsWith("file:$accId/")
        }
        
        // Handle Taildrive
        if (parentDocumentId.startsWith("drive_root")) {
            val parentParts = parentDocumentId.split(":", limit = 2)
            val parentAccId = if (parentParts.size > 1) parentParts[1] else ""
            
            // Parsed, so that an id with `..` in its path is nobody's child.
            val child = DriveDocId.parse(documentId) ?: return false
            return parentAccId.isEmpty() || parentAccId == child.accountId
        }
        
        if (parentDocumentId.startsWith("drive_path:")) {
            // A grant on a folder covers what this answers true for, so both ids are parsed (no
            // `..` to climb out with) and compared name by name (see DriveDocId.isUnder).
            val parent = DriveDocId.parse(parentDocumentId) ?: return false
            val child = DriveDocId.parse(documentId) ?: return false
            return child.isUnder(parent)
        }
        
        return false
    }

    /**
     * The file or folder of a share that [documentId] names, for every operation on one. Refuses
     * an id that does not parse — a path that is not plain names, see [DriveDocId.parse] — and an
     * id of a profile that is not the running one: the daemon serves only the profile it runs
     * (TaildriveClient takes no account), so a grant saved under another profile would otherwise
     * open the same path in this one's tailnet.
     */
    private fun driveId(documentId: String): DriveDocId {
        val id = DriveDocId.parse(documentId) ?: throw FileNotFoundException("Invalid drive document ID")
        val active = context?.let { runCatching { AccountManager.activeId(it) }.getOrNull() }
        if (id.accountId != active) throw FileNotFoundException("Document of another profile")
        return id
    }

    private fun getTypeForFile(file: File): String {
        if (file.isDirectory) return DocumentsContract.Document.MIME_TYPE_DIR
        val lastDot = file.name.lastIndexOf('.')
        if (lastDot >= 0) {
            val extension = file.name.substring(lastDot + 1).lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            if (mime != null) return mime
        }
        return "application/octet-stream"
    }
}

data class WebDavFile(
    val href: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    /** Whether the server sent the length (getcontentlength); [size] is 0 when it did not. */
    val sized: Boolean = true
) {
    fun getDisplayName(): String {
        val clean = href.trimEnd('/')
        val idx = clean.lastIndexOf('/')
        return if (idx >= 0) clean.substring(idx + 1) else clean
    }
}

/** A WebDAV request the daemon answered with an error status; [body] is the first line it sent. */
/** What the provider's pipe copies at a time. */
private const val PIPE_BUFFER = 256 * 1024

class WebDavHttpException(method: String, val code: Int, val body: String) :
    Exception("WebDAV $method failed: HTTP $code" + if (body.isNotEmpty()) " ($body)" else "")

/**
 * The app's Taildrive client: the share browser, the downloads and this provider. Every request
 * is a call into the bridge, which makes it over the daemon's Taildrive socket (TaildriveBridge.kt,
 * appctr/drive_client.go) — no SOCKS5 port, no proxy, no HTTP spoken here. Paths are plain, not
 * percent-encoded: the bridge escapes them.
 */
class TaildriveClient internal constructor(
    private val calls: DriveCalls,
    /** Where a PROPFIND answer is parsed; the platform's parser, or one a unit test brings. */
    private val newParser: () -> XmlPullParser = { XmlPullParserFactory.newInstance().newPullParser() }
) {
    /** The daemon serves the profile it runs; [context] and [accountId] name where the request came from. */
    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context, accountId: String) : this(GoDriveCalls)

    private fun slashed(path: String) = if (path.startsWith("/")) path else "/$path"

    /** One request with no body; throws what the app makes of a failure, returns any answer. */
    private fun request(method: String, path: String, depth: String = "", destination: String = "", timeoutMs: Int = REQUEST_TIMEOUT_MS): DriveAnswer =
        calls.newCall().request(method, slashed(path), depth, destination, timeoutMs).also { it.throwIfFailed() }

    /** PROPFIND Depth 1: the entry of [path] and those of its children. */
    fun list(path: String): List<WebDavFile> = propfind(path, "1")

    /**
     * PROPFIND Depth 0: the entry of [path] alone — what the provider needs to describe one
     * document, without a folder's whole listing (DriveDocuments.resolve, which falls back to
     * [list] when the answer is not what it expects).
     */
    fun stat(path: String): List<WebDavFile> = propfind(path, "0")

    private fun propfind(path: String, depth: String): List<WebDavFile> {
        val answer = request("PROPFIND", path, depth = depth, timeoutMs = LIST_TIMEOUT_MS)
        if (answer.status != 207 && answer.status != 200) {
            throw WebDavHttpException("PROPFIND", answer.status, answer.firstLine())
        }
        return parsePropFindXml(answer.body.inputStream(), newParser())
    }

    /**
     * OPTIONS on [path]; the status code. Unlike a Depth-0 PROPFIND, which the sharing
     * node answers from its own share table, OPTIONS is forwarded to the node's file
     * server, so 200 means the share's contents are actually reachable.
     */
    fun probe(path: String): Int = request("OPTIONS", path, timeoutMs = PROBE_TIMEOUT_MS).status

    fun delete(path: String) {
        val code = request("DELETE", path).status
        if (code != 200 && code != 204) throw Exception("WebDAV DELETE failed: HTTP $code")
    }

    fun createFolder(path: String) {
        val code = request("MKCOL", path).status
        if (code != 201) throw Exception("WebDAV MKCOL failed: HTTP $code")
    }

    fun createEmptyFile(path: String) {
        val code = request("PUT", path).status
        if (code != 201 && code != 200 && code != 204) throw Exception("WebDAV PUT empty failed: HTTP $code")
    }

    fun move(fromPath: String, toPath: String) {
        val code = request("MOVE", fromPath, destination = slashed(toPath)).status
        if (code != 201 && code != 204 && code != 200) throw Exception("WebDAV MOVE failed: HTTP $code")
    }

    /** The whole file from its start, for a server that keeps to whole files. */
    fun getDownloadStream(path: String): InputStream {
        val stream = calls.newCall().open(slashed(path), REQUEST_TIMEOUT_MS)
        try {
            stream.answer.throwIfFailed()
            if (stream.answer.status != 200) throw Exception("WebDAV GET failed: HTTP ${stream.answer.status}")
        } catch (e: Exception) {
            stream.close()
            throw e
        }
        return BridgeInputStream(stream)
    }

    /**
     * The file at [path] a range at a time, for a descriptor a player can seek in
     * ([TaildriveDescriptor]) and for the downloads ([RangedFile]).
     */
    fun rangeUpstream(path: String): RangeUpstream = BridgeRangeUpstream(calls, slashed(path))

    /** A PUT of [path]: what is written is the file; closing waits for the answer and throws a refusal. */
    fun getUploadStream(path: String): BridgeOutputStream = BridgeOutputStream(calls.newCall().upload(slashed(path)))

    private companion object {
        const val REQUEST_TIMEOUT_MS = 15_000
        const val LIST_TIMEOUT_MS = 15_000
        const val PROBE_TIMEOUT_MS = 10_000
    }
}

fun parsePropFindXml(
    inputStream: java.io.InputStream,
    parser: XmlPullParser = XmlPullParserFactory.newInstance().newPullParser()
): List<WebDavFile> {
    val files = mutableListOf<WebDavFile>()
    parser.setInput(inputStream, "UTF-8")

    var eventType = parser.eventType
    var currentTag = ""

    var href = ""
    var isDirectory = false
    var size = 0L
    var sized = false
    var lastModified = 0L

    val dateFormat = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US)

    while (eventType != XmlPullParser.END_DOCUMENT) {
        when (eventType) {
            XmlPullParser.START_TAG -> {
                currentTag = parser.name.substringAfter(":")
                if (currentTag.equals("response", ignoreCase = true)) {
                    href = ""
                    isDirectory = false
                    size = 0L
                    sized = false
                    lastModified = 0L
                } else if (currentTag.equals("collection", ignoreCase = true)) {
                    isDirectory = true
                }
            }
            XmlPullParser.TEXT -> {
                val text = parser.text.trim()
                if (text.isNotEmpty()) {
                    when {
                        currentTag.equals("href", ignoreCase = true) -> href = text
                        currentTag.equals("getcontentlength", ignoreCase = true) -> {
                            size = text.toLongOrNull() ?: 0L
                            sized = text.toLongOrNull() != null
                        }
                        currentTag.equals("getlastmodified", ignoreCase = true) -> {
                            try {
                                lastModified = dateFormat.parse(text)?.time ?: 0L
                            } catch (e: Exception) {
                                lastModified = 0L
                            }
                        }
                    }
                }
            }
            XmlPullParser.END_TAG -> {
                val tag = parser.name.substringAfter(":")
                if (tag.equals("response", ignoreCase = true)) {
                    if (href.isNotEmpty()) {
                        // An href is a percent-encoded path, where "+" is a literal plus;
                        // URLDecoder is form decoding and would turn it into a space.
                        val decodedHref = URLDecoder.decode(href.replace("+", "%2B"), "UTF-8")
                        files.add(WebDavFile(decodedHref, isDirectory, size, lastModified, sized))

                    }
                }
                currentTag = ""
            }
        }
        eventType = parser.next()
    }
    return files
}
