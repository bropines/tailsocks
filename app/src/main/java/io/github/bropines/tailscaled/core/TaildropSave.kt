package io.github.bropines.tailscaled.core

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.FileProvider
import appctr.Appctr
import io.github.bropines.tailscaled.models.TaildropFile
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Received files and the default Taildrop folder (Settings → Sharing & access → Storage).
 *
 * With a folder chosen, a received file does not wait in the app: [moveToFolder] copies it
 * there under a free name, removes it from the daemon's directory and notes in the history
 * where it went — on arrival (TaildropEvents), and from the inbox's Save for a file that
 * came in before the folder was chosen or could not be saved then. Without a folder the
 * file stays in the app's storage until the user saves or deletes it.
 *
 * The folder ([TaildropFolder]) is a SAF tree the user granted once or, where the system
 * has no picker to grant one with, a directory by its path; files go into its top level.
 * A grant can be revoked, a drive pulled out and the folder deleted behind the app's back,
 * so every save checks, and a failed one leaves the file in the inbox exactly as it was.
 * Blocking I/O throughout.
 */
object TaildropSave {
    private const val TAG = "TaildropSave"
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"

    sealed interface Result {
        /** No default folder: the file stays in the inbox. */
        data object NoFolder : Result
        /**
         * The copy — a document of the folder's tree, or a `file:` URI in a directory — the
         * folder in the user's words and the copy's name.
         */
        data class Saved(val uri: Uri, val folder: String, val name: String) : Result
        /** The file stayed in the inbox; [reason], in English, is for the log and the history. */
        data class Failed(val folder: String, val reason: String) : Result
    }

    /**
     * One move at a time — the receive thread and the inbox's Save alike — so two files
     * cannot both pick the same free name.
     */
    private val lock = Any()

    /** Moves a received file into the default folder; see [Result]. */
    fun moveToFolder(context: Context, file: TaildropFile): Result = synchronized(lock) {
        val target = TaildropFolder.get(context) ?: return Result.NoFolder
        val folder = TaildropFolder.label(context, target)
        val copy: Uri
        val name: String
        try {
            when (target) {
                is ReceiveFolder.Tree -> {
                    val tree = target.treeUri
                    if (!holdsGrant(context, tree)) throw IOException("no access to the folder any more, choose it again in Settings")
                    val made = try {
                        copyToSink(treeSink(context, tree), File(file.Path), file.Name)
                    } catch (e: Exception) {
                        // The folder may have changed behind the names this sink knew.
                        heldTree = null
                        throw e
                    }
                    copy = Uri.parse(made.ref)
                    name = made.name
                }
                is ReceiveFolder.Dir -> {
                    val saved = copyIntoDir(target.dir, File(file.Path), file.Name)
                    copy = Uri.fromFile(saved)
                    name = saved.name
                }
            }
        } catch (e: Exception) {
            val reason = e.message ?: e.javaClass.simpleName
            log("WARN", "Taildrop: ${file.Name} not saved to $folder ($reason), it stays in the inbox")
            TaildropHistory.markSaveFailed(context, file, reason)
            return Result.Failed(folder, reason)
        }
        // The same unlink the inbox's Delete makes through the bridge (os.Remove, in this
        // process). In Root Mode the file is root's, but the directory is the app's
        // (TaildropPaths.ensureDir), and the directory is what unlinking needs. Should it
        // fail anyway, the file stays listed in the inbox, its entry already marked saved.
        val original = File(file.Path)
        if (!original.delete() && original.exists()) {
            log("WARN", "Taildrop: ${file.Name} saved to $folder, but the original could not be removed")
        }
        TaildropHistory.markSaved(context, file, "$folder/$name", copy.toString())
        log("INFO", "Taildrop: ${file.Name} saved to $folder" + if (name != file.Name) " as $name" else "")
        return Result.Saved(copy, folder, name)
    }

    /**
     * Copies a file of the inbox into [dir], a folder picked for this one file in the app's
     * browser — the Save of a device without the system's Save dialog. The file stays in
     * the inbox, as it does after that dialog, with a note of where the copy went.
     */
    fun copyToDir(context: Context, file: TaildropFile, dir: File): Result = synchronized(lock) {
        val folder = TaildropFolder.pathLabel(dir)
        try {
            val saved = copyIntoDir(dir, File(file.Path), file.Name)
            TaildropHistory.markSaved(context, file, "$folder/${saved.name}")
            Result.Saved(Uri.fromFile(saved), folder, saved.name)
        } catch (e: Exception) {
            Result.Failed(folder, e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Copies a file of the inbox to [document], which the system's Save dialog created for
     * it; the file stays in the inbox. A [Result.Saved] names the copy as the history
     * will: by its path under the storage root when the external-storage provider holds
     * it — it names its documents by path ("primary:Download/a.jpg") — and otherwise by
     * the document's display name, all an opaque provider tells.
     */
    fun copyToDocument(context: Context, file: TaildropFile, document: Uri): Result = try {
        File(file.Path).inputStream().use { input ->
            val output = context.contentResolver.openOutputStream(document) ?: throw IOException(document.toString())
            output.use { input.copyTo(it); it.flush() }
        }
        val path = if (document.authority == EXTERNAL_STORAGE) {
            runCatching { DocumentsContract.getDocumentId(document) }.getOrNull()?.substringAfter(':', "")?.takeIf { it.isNotEmpty() }
        } else null
        val where = path ?: runCatching { getFileName(context, document) }.getOrNull() ?: file.Name
        TaildropHistory.markSaved(context, file, where)
        Result.Saved(document, where.substringBeforeLast('/', ""), where.substringAfterLast('/'))
    } catch (e: Exception) {
        Result.Failed("", e.message ?: e.javaClass.simpleName)
    }

    /** Whether the app still holds the write grant on [tree] it took when the folder was chosen. */
    fun holdsGrant(context: Context, tree: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }

    /**
     * The folder as the user knows it: "Download/Taildrop" on the device's storage, else
     * the name its provider gives it. Asks the provider; see [quickFolderLabel].
     */
    fun folderLabel(context: Context, tree: Uri): String =
        quickFolderLabel(tree)
            ?: runCatching { displayName(context, folderDocument(tree)) }.getOrNull()
            ?: tree.lastPathSegment
            ?: tree.toString()

    /**
     * [folderLabel] from the URI alone, for the device's own storage, whose document ids are
     * paths ("primary:Download/Taildrop"). Null for any other provider and for a storage
     * volume's root, whose name only the provider knows.
     */
    fun quickFolderLabel(tree: Uri): String? {
        if (tree.authority != EXTERNAL_STORAGE) return null
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
        return id.substringAfter(':', "").trim('/').takeIf { it.isNotEmpty() }
    }

    /**
     * VIEW of a saved copy, passing on the read grant the app holds through the folder. A
     * copy in a directory is a path, which cannot be handed to another app: the
     * FileProvider's "storage" root (res/xml/file_paths.xml) stands in for it, and throws
     * IllegalArgumentException for a path that is not on shared storage.
     */
    fun viewIntent(context: Context, saved: Uri, mime: String?): Intent {
        val data = pathOf(saved)?.let { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) } ?: saved
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(data, mime ?: "application/octet-stream")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** The file behind a copy saved into a directory; null for a document of a SAF tree. */
    fun pathOf(saved: Uri): File? =
        if (saved.scheme == ContentResolver.SCHEME_FILE) saved.path?.let(::File) else null

    /**
     * VIEW of the folder a saved copy sits in, for the system's file manager (DocumentsUI
     * takes a directory document); null when [saved] is not a document of a tree — a copy
     * in a directory has no document to hand over.
     */
    fun folderIntent(saved: Uri): Intent? = runCatching {
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(folderDocument(saved), DocumentsContract.Document.MIME_TYPE_DIR)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }.getOrNull()

    /**
     * The file-system path of the folder a saved copy sits in — "/storage/emulated/0/Download/
     * Taildrop" — for a file manager that cannot be handed a folder (MT Manager takes files
     * only) and needs it pasted. Null for any provider but the device's own storage.
     */
    fun folderPath(saved: Uri): String? {
        pathOf(saved)?.let { return it.parent }
        if (saved.authority != EXTERNAL_STORAGE) return null
        val id = runCatching { DocumentsContract.getTreeDocumentId(saved) }.getOrNull() ?: return null
        val volume = id.substringBefore(':', "").ifEmpty { return null }
        val path = id.substringAfter(':', "").trim('/')
        val root = if (volume == "primary") "/storage/emulated/0" else "/storage/$volume"
        return if (path.isEmpty()) root else "$root/$path"
    }

    /** The top folder of the tree [uri] belongs to — the default folder itself, for a saved copy. */
    private fun folderDocument(uri: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))

    /**
     * Copies [source] into the top of [sink]'s folder as [name], or as "name (1).ext" and on
     * when that is taken — the name claimed, the file created and written the way a Taildrive
     * download is (DownloadSink: DirSink for a directory, TreeSink for a SAF tree, which also
     * gives the file its real type so the device's storage provider does not keep ".jpg" as
     * part of the base name). A copy shorter than the file is removed: half a file under the
     * right name is worse than none.
     */
    internal fun saveShare(context: Context, target: ReceiveFolder, event: ShareEvent) = synchronized(lock) {
        if (target is ReceiveFolder.Tree) {
            require(holdsGrant(context, target.treeUri) && ShareFiles.allowed(context, target.treeUri))
        }
        heldTree = null
        moveShare(DownloadSink.of(context, target), event)
    }

    internal fun moveShare(sink: DownloadSink, event: ShareEvent) = ShareFiles.withIncoming(event) { file ->
        if (event.type == "batch") {
            val entries = ShareFolder.contents(file)
            require(entries.sumOf { if (it.isFile) it.length() else 0L } == event.size)
            val root = sink.newFolder(null, "TailShare-${file.nameWithoutExtension.take(8)}")
            val dirs = mutableMapOf(file to root)
            for (item in entries) {
                val parent = dirs.getValue(requireNotNull(item.parentFile))
                if (item.isDirectory) dirs[item] = sink.newFolder(parent, ShareFiles.name(item.name))
                else copyToSink(sink, item, ShareFiles.name(item.name), parent)
            }
        } else {
            copyToSink(sink, file, ShareFiles.name(event.name))
        }
        // Only remove the verified source after every destination stream has closed.
        ShareFiles.deleteReceived(event, file)
    }

    private fun copyToSink(sink: DownloadSink, source: File, name: String, parent: SinkNode? = null): SinkNode {
        if (!source.isFile) throw IOException("the received file is gone")
        val made = sink.newFile(parent, name)
        try {
            val copied = source.inputStream().use { input -> sink.write(made).use { input.copyTo(it, 128 * 1024) } }
            if (copied != source.length()) throw IOException("copied $copied of ${source.length()} bytes")
        } catch (e: Exception) {
            sink.discard(made)
            throw e
        }
        return made
    }

    /**
     * Copies [source] into [dir] — made when it is missing — as [name], or as "name (1).ext"
     * and on when that is taken. The name is claimed by creating the file: from Android 11,
     * without access to all files, the listing holds only the app's own files, and a name
     * another app took shows up only then (DirSink).
     */
    internal fun copyIntoDir(dir: File, source: File, name: String): File =
        File(copyToSink(DirSink(dir), source, name).ref)

    /**
     * The sink of the receive folder [tree], kept for a burst of arrivals: a TreeSink lists the
     * folder once and then keeps its names up as it adds, where asking the provider for the
     * whole folder at every file cost a full listing per file — two hundred photos into a folder
     * of thousands. Dropped after [TREE_SINK_IDLE_MS] without an arrival, and after a failure:
     * the folder can change behind the app, and a fresh sink lists it again. Under [lock].
     */
    private fun treeSink(context: Context, tree: Uri): DownloadSink {
        val now = SystemClock.elapsedRealtime()
        val held = heldTree?.takeIf { it.first == tree && now - heldTreeAt < TREE_SINK_IDLE_MS }?.second
            ?: TreeSink(context, tree).also { heldTree = tree to it }
        heldTreeAt = now
        return held
    }

    private var heldTree: Pair<Uri, DownloadSink>? = null
    private var heldTreeAt = 0L
    private const val TREE_SINK_IDLE_MS = 10_000L

    /**
     * [name] as shared storage and a FAT stick will take it: the characters they refuse
     * become "_", as the system's documents provider makes them on the SAF road.
     */
    internal fun storableName(name: String): String {
        val cleaned = buildString(name.length) {
            for (c in name) append(if (c.code < 0x20 || c.code == 0x7f || c in UNSTORABLE) '_' else c)
        }
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "_" else cleaned
    }

    private const val UNSTORABLE = "\"*/:<>?\\|"


    /**
     * [name], or "name (1).ext", "name (2).ext"… — the first not in [taken]. Compared without
     * case: shared storage and memory cards do not tell "A.jpg" from "a.jpg".
     */
    internal fun freeName(name: String, taken: Set<String>): String {
        val used = taken.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        if (name.lowercase(Locale.ROOT) !in used) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val ext = name.substring(dot)
        var n = 1
        while (true) {
            val candidate = "$base ($n)$ext"
            if (candidate.lowercase(Locale.ROOT) !in used) return candidate
            n++
        }
    }

    private fun displayName(context: Context, doc: Uri): String? = runCatching {
        context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** To the app's log (Logs → CORE) and logcat. */
    private fun log(level: String, message: String) {
        if (level == "INFO") Log.i(TAG, message) else Log.w(TAG, message)
        runCatching { Appctr.logAndroid(level, "CORE", message) }
    }
}
