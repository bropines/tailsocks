package io.github.bropines.tailscaled.core

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import appctr.Appctr
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/** Display metadata is never used as a path. All resumable copies are private to the profile. */
internal object ShareFiles {
    // Bind only app-provided roots. An event or a peer cannot select a cache path.
    private val roots = java.util.concurrent.ConcurrentHashMap<File, File>()
    fun payload(profile: File): File = roots[profile] ?: profile

    fun bind(profile: File, cache: File) {
        roots[profile] = cache
    }

    // Only on startup, before the SDK opens a writer. Rename entire directories
    // on the same volume, leaving credentials, pins and settings in no_backup.
    @Synchronized
    fun migrate(profile: File) {
        val target = payload(profile)
        if (target == profile) return
        fun move(old: File, dest: File) {
            if (!old.isDirectory || old.canonicalFile != File(old.parentFile!!.canonicalFile, old.name)) return
            if (dest.exists()) return
            dest.parentFile!!.mkdirs()
            old.renameTo(dest)
        }
        move(File(profile, "outbox"), File(target, "outbox"))
        for (node in File(profile, "nodes").listFiles().orEmpty()) {
            if (!node.isDirectory || node.canonicalFile != File(node.parentFile!!.canonicalFile, node.name)) continue
            for (name in listOf("incoming", "inbox", "queue")) {
                move(File(node, name), File(target, "nodes/${node.name}/$name"))
            }
        }
    }

    const val MAX_SIZE = 1L shl 40
    const val MAX_BATCH = 32
    // Register before createNewFile, release only after queue metadata has been
    // atomically published (or the failed copy removed). A slow copy holds no lock.
    private val staging = mutableSetOf<File>()
    suspend fun stageSnapshot(file: File, batch: Boolean = false, write: suspend () -> Unit) {
        synchronized(staging) { check(staging.add(file)) }
        try {
            check(if (batch) file.mkdir() else file.createNewFile())
            try {
                write()
            } catch (e: Exception) {
                discardSnapshot(file)
                throw e
            }
        } finally {
            synchronized(staging) { staging.remove(file) }
        }
    }

    fun publishing(file: File): Boolean = synchronized(staging) { file in staging }

    fun discardSnapshot(file: File) {
        if (file.isDirectory && file.canonicalFile == File(file.parentFile!!.canonicalFile, file.name)) {
            // Batch directories hold only numbered regular files. Never descend into subdirectories.
            file.listFiles()?.forEach { if (it.name.toIntOrNull() != null && !it.isDirectory) it.delete() }
        }
        file.delete()
    }

    /** The outbox is shared by all nodes of one profile. Never infer that a
     * snapshot is orphaned from absence in just the current node's queue. */
    fun reconcile(profile: File) = synchronized(staging) {
        val outbox = File(profile, "outbox")
        if (!outbox.isDirectory || outbox.canonicalFile != File(profile.canonicalFile, "outbox")) return@synchronized
        val nodes = File(profile, "nodes")
        val kept = mutableSetOf<String>()
        if (nodes.exists()) {
            for (node in nodes.listFiles() ?: return@synchronized) {
                val queue = File(node, "queue")
                if (!queue.exists()) continue
                for (file in queue.listFiles() ?: return@synchronized) {
                    if (file.extension == "json") kept += file.nameWithoutExtension
                }
            }
        }
        for (file in outbox.listFiles().orEmpty()) {
            if (file in staging || file.name in kept) continue
            if (runCatching { UUID.fromString(file.name).toString() == file.name }.getOrDefault(false)) discardSnapshot(file)
        }
    }

    private val unsafe = Regex("""[\p{Cc}\p{Cf}/\\:*?"<>|]""")
    private val storedName = Regex("[a-f0-9]{32}\\.bin")
    private val mediaType = Regex("[a-z0-9.+_-]+/[a-z0-9.+_-]+")
    fun name(value: String): String {
        var safe = value.replace(unsafe, "_").trim { it.isWhitespace() || it == '.' }.take(180)
        while (safe.toByteArray().size > 180) safe = safe.dropLast(1)
        return safe.trimEnd { it.isHighSurrogate() || it == '.' || it.isWhitespace() }.ifBlank { "file" }
    }
    fun mime(value: String?) = value?.lowercase()?.takeIf { it.length <= 96 && it.matches(mediaType) }
        ?: "application/octet-stream"

    fun store(dir: String, self: String): File {
        require(self.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
        return File(payload(File(dir)), "nodes/$self")
    }

    private fun inbox(dir: String, self: String): File {
        // Android may alias the profile directory itself (/data/data vs /data/user/0).
        // No component underneath that selected root may redirect to a different node.
        val expected = File(File(payload(File(dir)).canonicalFile, "nodes"), "$self/incoming")
        require(self.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
        require(expected.canonicalFile == expected)
        return expected
    }

    /** Do not follow a path supplied in an event to a key, pin list or another profile. */
    fun received(event: ShareEvent): File {
        require(event.kind == "received" && event.type in setOf("file", "image", "batch"))
        val root = inbox(event.dir, event.self)
        val candidate = File(event.path)
        require(storedName.matches(candidate.name) && candidate.parentFile?.canonicalFile == root)
        val file = File(root, candidate.name)
        require(file.canonicalFile == file)
        if (event.type == "batch") require(file.isDirectory)
        else require(file.isFile && file.length() == event.size)
        return file
    }

    fun allowed(context: Context, uri: Uri): Boolean =
        uri.scheme == "content" && !uri.authority.isNullOrEmpty() &&
            ShareGuard.allows(uri, ShareGuard.ownPlaces(context))

    fun describe(context: Context, uri: Uri): ShareSource {
        require(allowed(context, uri))
        val resolver = context.contentResolver
        val display = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        return ShareSource(uri, name(display.orEmpty()), mime(runCatching { resolver.getType(uri) }.getOrNull()))
    }

    suspend fun copy(input: InputStream, output: OutputStream, limit: Long, progress: (Long) -> Unit): Long {
        val buffer = ByteArray(128 * 1024)
        var size = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) return size
            require(n > 0 && n <= limit - size)
            output.write(buffer, 0, n)
            size += n
            progress(size)
        }
    }

    // Two TailShare activities can be open at once. Deletion in a second
    // window must not race an export that is halfway through a directory.
    private val changing = mutableSetOf<File>()
    internal inline fun withIncoming(event: ShareEvent, action: (File) -> Unit) {
        val file = received(event)
        synchronized(changing) { check(changing.add(file)) }
        try {
            action(file)
        } finally {
            synchronized(changing) { changing.remove(file) }
        }
    }

    suspend fun export(context: Context, event: ShareEvent, target: Uri) {
        require(allowed(context, target))
        withIncoming(event) { file ->
            if (event.type == "batch") return ShareFolder.export(context, event, target)
            file.inputStream().use { input ->
                requireNotNull(context.contentResolver.openOutputStream(target, "wt")).use { out ->
                    require(copy(input, out, event.size) {} == event.size)
                }
            }
        }
    }

    fun rememberIncoming(event: ShareEvent) {
        val file = received(event)
        val index = File(store(event.dir, event.self), "inbox")
        index.mkdirs()
        val key = UUID.nameUUIDFromBytes(file.path.toByteArray()).toString()
        write(File(index, "$key.json"), AppJson.encodeToString(event))
    }

    fun saved(dir: String, self: String): List<ShareEvent> {
        val root = store(dir, self)
        // The SDK renames verified files before emitting its event. A process kill in between
        // must not strand those bytes or make a partial download available as a completed file.
        val incoming = runCatching { inbox(dir, self) }.getOrNull() ?: return emptyList()
        return incoming.listFiles().orEmpty().filter {
            storedName.matches(it.name) && runCatching { it.canonicalFile == it }.getOrDefault(false)
        }
            .sortedByDescending { it.lastModified() }.mapNotNull { file ->
                val key = UUID.nameUUIDFromBytes(file.path.toByteArray()).toString()
                val legacy = File(File(dir).canonicalFile, "nodes/$self/incoming/${file.name}")
                val oldKey = UUID.nameUUIDFromBytes(legacy.path.toByteArray())
                val metadata = File(root, "inbox/$key.json").takeIf { it.isFile } ?: File(root, "inbox/$oldKey.json")
                val event = runCatching {
                    val original = AppJson.decodeFromString<ShareEvent>(metadata.readText())
                    val item = if (original.path == legacy.path) original.copy(path = file.path) else original
                    require(item.dir == dir && item.self == self && received(item) == file.canonicalFile)
                    item
                }.getOrNull()
                event ?: runCatching {
                    val entries = if (file.isDirectory) ShareFolder.contents(file) else null
                    ShareEvent("received", dir, id = key, self = self, type = if (entries == null) "file" else "batch",
                        name = file.name, path = file.path, count = entries?.size ?: 1,
                        size = entries?.sumOf { if (it.isFile) it.length() else 0L } ?: file.length()).also { received(it) }
                }.getOrNull()
            }
    }

    fun removeIncoming(event: ShareEvent) = withIncoming(event) { file -> deleteReceived(event, file) }

    fun deleteReceived(event: ShareEvent, file: File) {
        val key = UUID.nameUUIDFromBytes(file.path.toByteArray()).toString()
        if (event.type == "batch") ShareFolder.contents(file).asReversed().forEach { check(it.delete()) }
        check(file.delete())
        File(store(event.dir, event.self), "inbox/$key.json").delete()
    }

    fun write(file: File, json: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            tmp.outputStream().use { it.write(json.toByteArray()); it.fd.sync() }
            check(tmp.renameTo(file))
        } finally {
            tmp.delete()
        }
    }
}

internal data class ShareSource(val uri: Uri, val name: String, val mime: String, val folder: Boolean = false)

// Only the first dispatch owns this value. Never serialize it with the queue.
internal class ShareCaption private constructor(val kind: String, val value: String, val bytes: Long) {
    companion object {
        fun selected(enabled: Boolean, text: String, link: Boolean): ShareCaption? {
            if (!enabled) return null
            val value = if (link) text.trim() else text
            val size = value.toByteArray().size
            if (value.isBlank() || '\u0000' in value || size > 65536 || (link && ShareLink.scheme(value) == null)) return null
            return ShareCaption(if (link) "link" else "text", value, size.toLong())
        }
    }
}

@Serializable
internal data class ShareJob(
    val dir: String, val self: String, val peer: String, val pin: String, val uuid: String,
    val name: String, val mime: String, val size: Long,
    val entries: List<ShareEntry> = emptyList(),
    val hadCaption: Boolean = false,
    val prehash: Boolean = false,
) {
    val data: File get() = File(ShareFiles.payload(File(dir)), "outbox/$uuid")
    val metadata: File get() = File(ShareFiles.store(dir, self), "queue/$uuid.json")

    fun matches(state: ShareReply) = state.dir == dir && state.self == self && state.listening &&
        ShareRoutes.allowed(state.route, peer) &&
        pin.isNotBlank() && state.pins[peer] == pin && runCatching { UUID.fromString(uuid).toString() == uuid }.getOrDefault(false)
}

internal enum class SharePhase { HASHING, OFFERING, TRANSFERRING, RETRYING, VERIFYING }

internal data class ShareWork(
    val job: ShareJob, val status: String, val done: Long = 0, val rate: Long = 0, val eta: Long = 0,
    val phase: SharePhase = if (job.entries.isEmpty() && !job.prehash) SharePhase.OFFERING else SharePhase.HASHING,
    val direct: Boolean = false,
    val total: Long = job.size,
) {
    fun advance(event: ShareEvent): ShareWork {
        if (status != "sending" || !event.outbound || event.uuid != job.uuid || event.dir != job.dir ||
            event.self != job.self || event.peerId != job.peer) return this
        return when (event.kind) {
            "hashing" -> if (phase == SharePhase.OFFERING && done == 0L) copy(phase = SharePhase.HASHING) else this
            "offering" -> if (phase == SharePhase.HASHING) copy(phase = SharePhase.OFFERING) else this
            "retrying" -> copy(phase = SharePhase.RETRYING, rate = 0, eta = 0)
            "progress" -> if (event.done !in done..total || event.size != total) this else copy(
                done = event.done, rate = event.rate, eta = event.eta,
                phase = if (event.done == total && total > 0) SharePhase.VERIFYING else SharePhase.TRANSFERRING
            )
            else -> this
        }
    }
}

/** Only snapshots enter the persistent queue. Direct jobs borrow the already
 * open file until send returns. Neither URIs nor descriptor numbers go to disk.
 * The SDK retries network interruptions. After process death or session revocation,
 * require a manual retry. The bridge checks both pins again at dispatch.
 */
internal object ShareQueue {
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Even when two large transfers are active, two small ones and a link can start.
    private val regular = Semaphore(2)
    private val openFiles = Semaphore(8)
    private val directJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val fast = Semaphore(2)
    private val started = mutableSetOf<File>()

    fun startup(profile: File) {
        if (synchronized(started) { started.add(profile) }) {
            worker.launch { runCatching { ShareFiles.reconcile(ShareFiles.payload(profile)) } }
        }
    }

    private val work = MutableStateFlow<Map<String, ShareWork>>(emptyMap())
    val items = work.asStateFlow()

    fun restore(state: ShareReply) {
        val dir = File(ShareFiles.store(state.dir, state.self), "queue")
        for (file in dir.listFiles().orEmpty()) {
            if (file.extension != "json" || file.nameWithoutExtension in work.value) continue
            val item = runCatching {
                val job = AppJson.decodeFromString<ShareJob>(file.readText())
                require(job.dir == state.dir && job.self == state.self && UUID.fromString(job.uuid).toString() == job.uuid)
                require(job.metadata == file && job.size in 0..ShareFiles.MAX_SIZE && !ShareFiles.publishing(job.data))
                if (job.entries.isEmpty()) require(job.data.isFile && job.data.length() == job.size)
                else require(job.data.isDirectory && job.entries.size <= ShareFolder.MAX_ENTRIES)
                ShareWork(job, "paused")
            }.getOrNull() ?: continue
            work.update { current ->
                // Forget may have won the race while a large manifest was being decoded.
                if (item.job.uuid in current || !file.isFile) current else current + (item.job.uuid to item)
            }
        }
    }

    private val sessions = mutableMapOf<String, Long>()

    suspend fun stage(context: Context, state: ShareReply, peer: String, sources: List<ShareSource>, caption: ShareCaption?, snapshot: Boolean, prehash: Boolean, progress: (Long) -> Unit) {
        require(sources.size in 1..ShareFiles.MAX_BATCH && sources.all { ShareFiles.allowed(context, it.uri) })
        val epoch = synchronized(sessions) { sessions[state.dir] }
        require(TailShare.enabled(File(state.dir)))
        val pin = requireNotNull(state.pins[peer])
        val dir = File(ShareFiles.payload(File(state.dir)), "outbox")
        dir.mkdirs()
        val key = UUID.randomUUID().toString()
        val file = File(dir, key)
        val first = sources.first()
        val batch = sources.size > 1 || first.folder || caption != null
        val source = if (batch) null else requireNotNull(TransferInput.open(context.contentResolver, first.uri))
        source.use { input ->
            val length = input?.directSize
            if (input != null && length != null && !snapshot) {
                require(length in 0..ShareFiles.MAX_SIZE)
                val job = ShareJob(state.dir, state.self, peer, pin, key, first.name, first.mime, length, prehash = prehash)
                val item = ShareWork(job, "queued", direct = true)
                openFiles.acquire()
                try {
                    currentCoroutineContext().ensureActive()
                    synchronized(sessions) {
                        check(sessions[state.dir] == epoch && TailShare.enabled(File(state.dir)))
                        val fd = input.borrow()
                        work.update { it + (key to item) }
                        dispatch(item, null, fd)
                    }
                } catch (e: Throwable) {
                    openFiles.release()
                    throw e
                }
                return
            }
            progress(0)
            ShareFiles.stageSnapshot(file, batch) {
                val limit = minOf(ShareFiles.MAX_SIZE - (caption?.bytes ?: 0L), dir.usableSpace - 16L * 1024 * 1024)
                require(limit >= 0)
                // Concurrent snapshots share storage. Recheck space while writing,
                // since a second selection can start after this one's initial check.
                var checked = 0L
                val report: (Long) -> Unit = { copied ->
                    if (copied - checked >= (4L shl 20)) {
                        require(dir.usableSpace >= (16L shl 20))
                        checked = copied
                    }
                    progress(copied)
                }
                val entries = if (batch) ShareFolder.stage(context, sources, file, limit, report) else emptyList()
                val size = if (batch) entries.sumOf { it.size } else file.outputStream().use { output ->
                    ShareFiles.copy(requireNotNull(input), output, limit, report)
                }
                currentCoroutineContext().ensureActive()
                val name = if (sources.size > 1) first.name + " + " + (sources.size - 1) else first.name
                if (caption != null) {
                    require(entries.size < ShareFolder.MAX_ENTRIES)
                    require(entries.none { it.name.substringBefore('/').equals("001-${caption.kind}.txt", ignoreCase = true) })
                }
                val job = ShareJob(state.dir, state.self, peer, pin, key, name, first.mime, size, entries, caption != null, prehash && !batch)
                job.metadata.parentFile?.mkdirs()
                ShareFiles.write(job.metadata, AppJson.encodeToString(job))
                val initial = synchronized(sessions) {
                    val status = if (sessions[state.dir] == epoch) "queued" else "paused"
                    val item = ShareWork(job, status, total = size + (caption?.bytes ?: 0L))
                    work.update { it + (key to item) }
                    item
                }
                if (initial.status == "queued") dispatch(initial, caption)
            }
        }
    }

    fun retry(item: ShareWork, state: ShareReply) {
        val retry = ShareWork(item.job, "queued")
        if (!item.direct && item.job.matches(state) && item.status !in listOf("queued", "sending", "delivered", "removing", "remove_failed") &&
            replace(item, retry)) dispatch(retry, null)
    }

    private fun replace(old: ShareWork, new: ShareWork?): Boolean {
        while (true) {
            val map = work.value
            val id = old.job.uuid
            if (map[id] != old) return false
            if (work.compareAndSet(map, if (new == null) map - id else map + (id to new))) return true
        }
    }

    fun forget(item: ShareWork) {
        // Keep a marker until the durable queue entry has been removed. Otherwise
        // another activity opening the screen can restore the item mid-deletion.
        val removing = item.copy(status = "removing")
        if (item.status in setOf("sending", "removing") || !replace(item, removing)) return
        if (item.direct) {
            directJobs.remove(item.job.uuid)?.cancel()
            replace(removing, null)
            return
        }
        worker.launch {
            val deleted = runCatching {
                val job = item.job
                check(!job.metadata.exists() || job.metadata.delete())
                ShareFiles.discardSnapshot(job.data)
                check(!job.data.exists())
            }.isSuccess
            replace(removing, if (deleted) null else item.copy(status = "remove_failed"))
        }
    }

    fun progress(event: ShareEvent) {
        work.update { map ->
            val active = map[event.uuid] ?: return@update map
            val next = active.advance(event)
            if (next == active) map else map + (event.uuid to next)
        }
    }

    fun pausePending(dir: String) {
        synchronized(sessions) {
            sessions[dir] = (sessions[dir] ?: 0L) + 1
            work.update { map -> map.mapValues { (_, value) ->
                if (value.job.dir == dir && value.status == "queued") value.copy(status = "paused") else value
            } }
            work.value.values.filter { it.direct && it.job.dir == dir && it.status == "paused" }
                .forEach { directJobs.remove(it.job.uuid)?.cancel() }
        }
    }

    internal fun rememberResult(map: Map<String, ShareWork>, item: ShareWork): Map<String, ShareWork> {
        val key = item.job.uuid
        val updated = (map - key) + (key to item)
        if (item.status != "delivered") return updated
        val completed = updated.values.filter { it.status == "delivered" && it.job.dir == item.job.dir }
        return updated - completed.dropLast(16).map { it.job.uuid }.toSet()
    }

    private fun dispatch(initial: ShareWork, caption: ShareCaption?, source: ParcelFileDescriptor? = null) {
        val job = initial.job
        val task = worker.launch(start = CoroutineStart.LAZY) {
            val lane = if (initial.total <= (1L shl 20)) fast else regular
            lane.withPermit {
                val key = job.uuid
                // An older queued attempt cannot borrow a new retry after a session change.
                if (work.value[key] !== initial) return@withPermit
                if (initial.status != "queued" || !replace(initial, initial.copy(status = "sending"))) return@withPermit
                val result = runCatching {
                    val kind = if (job.mime.startsWith("image/")) "image" else "file"
                    val reply = if (caption != null) Appctr.shareSendBundle(
                        job.dir, job.peer, job.uuid, AppJson.encodeToString(job.entries), job.self, job.pin,
                        caption.kind, caption.value
                    ) else if (job.entries.isNotEmpty()) Appctr.shareSendBatch(
                        job.dir, job.peer, job.uuid, AppJson.encodeToString(job.entries), job.self, job.pin
                    ) else Appctr.shareSendSource(
                        job.dir, job.peer, job.uuid, job.name, job.mime, kind, job.self, job.pin,
                        source?.fd?.toLong() ?: -1L, job.size, job.prehash
                    )
                    AppJson.decodeFromString<ShareReply>(reply)
                }.getOrDefault(ShareReply(error = "failed"))
                if ((result.ok || result.error == "discarded") && !initial.direct) {
                    // Preserve delivery status even if local housekeeping fails.
                    // Startup reconciles any remaining orphaned snapshot.
                    runCatching {
                        job.metadata.delete()
                        ShareFiles.discardSnapshot(job.data)
                    }
                }
                val status = when {
                    result.ok -> "delivered"
                    result.error == "cancelled" -> "paused"
                    else -> result.error.ifBlank { "failed" }
                }
                // Drop the manifest and its potentially thousands of paths on success.
                val finished = if (result.ok) job.copy(entries = emptyList()) else job
                if (status == "discarded") {
                    work.update { it - job.uuid }
                    return@withPermit
                }
                val entry = ShareWork(finished, status, if (result.ok) job.size else 0, direct = initial.direct)
                work.update { rememberResult(it, entry) }
            }
        }
        if (source != null) {
            directJobs[job.uuid] = task
            task.invokeOnCompletion {
                directJobs.remove(job.uuid, task)
                runCatching { source.close() }
                openFiles.release()
            }
            if (work.value[job.uuid] !== initial) task.cancel()
        }
        task.start()
    }
}
