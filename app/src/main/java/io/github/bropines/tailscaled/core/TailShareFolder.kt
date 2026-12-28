package io.github.bropines.tailscaled.core

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import java.io.File
import java.text.Normalizer

@Serializable
internal data class ShareEntry(
    val name: String,
    val mime: String = "",
    val dir: Boolean = false,
    val size: Long = 0,
)

/** Only the tree chosen by ACTION_OPEN_DOCUMENT_TREE can enter this path. */
internal object ShareFolder {
    data class Entry(val id: String, val name: String, val folder: Boolean, val mime: String = "")
    const val MAX_ENTRIES = 4096
    private val reserved = Regex("""(?:CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|(?:COM|LPT)[0-9¹²³])""")

    fun component(name: String): String {
        require(name.isNotEmpty() && name != "." && name != ".." && name == name.trim() && !name.endsWith('.'))
        require(name.toByteArray().size <= 240 && !Regex("""[\p{Cc}\p{Cf}/\\:*?"<>|]""").containsMatchIn(name))
        require(!reserved.matches(name.substringBefore('.').trimEnd().uppercase()))
        return name
    }

    fun describe(context: Context, tree: Uri): ShareSource {
        require(ShareFiles.allowed(context, tree) && DocumentsContract.isTreeUri(tree))
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val name = context.contentResolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        return ShareSource(tree, component(name ?: "folder"), Document.MIME_TYPE_DIR, folder = true)
    }

    suspend fun stage(context: Context, sources: List<ShareSource>, target: File, limit: Long, progress: (Long) -> Unit): List<ShareEntry> {
        val resolver = context.contentResolver
        val entries = mutableListOf<ShareEntry>()
        var total = 0L
        suspend fun append(path: String, mime: String, uri: Uri?) {
            currentCoroutineContext().ensureActive()
            require(entries.size < MAX_ENTRIES)
            if (uri == null) {
                entries.add(ShareEntry(path, dir = true))
                return
            }
            require(ShareFiles.allowed(context, uri))
            val output = File(target, entries.size.toString())
            require(output.createNewFile())
            val size = requireNotNull(resolver.openInputStream(uri)).use { input ->
                output.outputStream().use { out ->
                    ShareFiles.copy(input, out, limit - total) { progress(total + it) }
                }
            }
            entries.add(ShareEntry(path, ShareFiles.mime(mime), size = size))
            total += size
        }
        val source = sources.singleOrNull()
        if (source == null || !source.folder) {
            val names = mutableSetOf<String>()
            for (file in sources) {
                require(!file.folder)
                val base = component(file.name)
                var path = base
                var i = 1
                while (!names.add(normal(path))) path = "${++i}-$base"
                append(path, file.mime, file.uri)
            }
        } else {
            val tree = source.uri
            val root = DocumentsContract.getTreeDocumentId(tree)
            walk(root, source.name, children = { id ->
                val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
                require(ShareFiles.allowed(context, uri))
                val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
                requireNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
                    require(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false))
                    val children = mutableListOf<Entry>()
                    while (cursor.moveToNext()) {
                        require(children.size < MAX_ENTRIES)
                        val type = cursor.getString(2).orEmpty()
                        children.add(Entry(cursor.getString(0), cursor.getString(1), type == Document.MIME_TYPE_DIR, type))
                    }
                    children
                }
            }) { path, entry ->
                append(path, entry.mime, if (entry.folder) null else DocumentsContract.buildDocumentUriUsingTree(tree, entry.id))
            }
        }
        return entries
    }

    private fun normal(path: String) = Normalizer.normalize(path, Normalizer.Form.NFC).uppercase()

    suspend fun walk(
        root: String, name: String, children: (String) -> List<Entry>, emit: suspend (String, Entry) -> Unit
    ) {
        val visited = hashSetOf(root)
        val paths = hashSetOf(normal(component(name)))
        val pending = ArrayDeque<Pair<String, String>>()
        pending.add(root to name)
        emit(name, Entry(root, name, true))
        while (pending.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (id, prefix) = pending.removeFirst()
            for (entry in children(id)) {
                currentCoroutineContext().ensureActive()
                require(entry.id.isNotBlank() && visited.add(entry.id))
                val path = "$prefix/${component(entry.name)}"
                require(paths.size < MAX_ENTRIES && path.toByteArray().size <= 1024 && path.count { it == '/' } < 32)
                require(paths.add(normal(path)))
                emit(path, entry)
                if (entry.folder) pending.add(entry.id to path)
            }
        }
    }

    // Visit only actual descendants. A symlink must never redirect an export or deletion.
    fun contents(root: File): List<File> {
        val base = root.canonicalFile
        require(base.isDirectory)
        val list = mutableListOf<File>()
        fun visit(dir: File, level: Int) {
            for (child in requireNotNull(dir.listFiles())) {
                require(level <= 32 && list.size < MAX_ENTRIES && child.canonicalFile == child)
                require(child.isFile || child.isDirectory)
                list.add(child)
                if (child.isDirectory) visit(child, level + 1)
            }
        }
        visit(base, 1)
        return list
    }

    suspend fun export(context: Context, event: ShareEvent, tree: Uri) {
        require(ShareFiles.allowed(context, tree) && DocumentsContract.isTreeUri(tree))
        val base = ShareFiles.received(event)
        val entries = contents(base)
        require(entries.sumOf { if (it.isFile) it.length() else 0L } == event.size)
        val resolver = context.contentResolver
        val treeID = DocumentsContract.getTreeDocumentId(tree)
        val created = hashSetOf(treeID)
        fun create(parent: Uri, mime: String, name: String): Uri {
            val uri = requireNotNull(DocumentsContract.createDocument(resolver, parent, mime, component(name)))
            require(uri.authority == tree.authority && ShareFiles.allowed(context, uri))
            // A provider can normalize two distinct display names to one document.
            // Never reopen an earlier file with truncation or leave the selected tree.
            require(DocumentsContract.isTreeUri(uri) && DocumentsContract.getTreeDocumentId(uri) == treeID)
            require(created.add(DocumentsContract.getDocumentId(uri)))
            return uri
        }
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, treeID)
        val dirs = mutableMapOf(base to create(root, Document.MIME_TYPE_DIR, "TailShare-${base.nameWithoutExtension.take(8)}"))
        for (file in entries) {
            currentCoroutineContext().ensureActive()
            val parent = dirs.getValue(requireNotNull(file.parentFile))
            if (file.isDirectory) dirs[file] = create(parent, Document.MIME_TYPE_DIR, file.name)
            else {
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
                val out = create(parent, ShareFiles.mime(mime), file.name)
                val size = file.length()
                file.inputStream().use { input ->
                    requireNotNull(resolver.openOutputStream(out, "wt")).use { stream ->
                        require(ShareFiles.copy(input, stream, size) {} == size)
                    }
                }
            }
        }
    }
}
