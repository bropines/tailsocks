package io.github.bropines.tailscaled.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TailShareFilesTest {
    @Test fun directReadNeverExposesTheRestOfAnAsset() {
        assertTrue(wholeTransferFile(0, -1, 42))
        assertTrue(wholeTransferFile(0, 42, 42))
        assertTrue(wholeTransferFile(0, 0, 0))
        assertFalse(wholeTransferFile(1, 41, 42))
        assertFalse(wholeTransferFile(0, 41, 42))
        assertFalse(wholeTransferFile(0, 43, 42))
        assertFalse(wholeTransferFile(0, -1, -1))
    }

    @Test fun fastOfferAndLegacyFallbackHaveDistinctPhases() {
        val job = ShareJob("/node", "self", "peer", "pin", UUID.randomUUID().toString(), "name", "text/plain", 10)
        val event = ShareEvent("hashing", job.dir, self = job.self, peerId = job.peer, uuid = job.uuid, outbound = true)
        val start = ShareWork(job, "sending", direct = true)
        assertEquals(SharePhase.OFFERING, start.phase)
        assertEquals(SharePhase.HASHING, start.advance(event).phase)
        assertEquals(SharePhase.HASHING, ShareWork(job.copy(prehash = true), "sending").phase)
        assertEquals(SharePhase.HASHING, ShareWork(job.copy(entries = listOf(ShareEntry("a"))), "sending").phase)
        val sending = start.advance(event.copy(kind = "progress", done = 1, size = 10))
        assertSame(sending, sending.advance(event))
    }

    @Test fun progressNeedsTheSameRecipientAndAConfirmedResult() {
        val job = ShareJob("/node", "self", "peer", "pin", UUID.randomUUID().toString(), "name", "text/plain", 10)
        val event = ShareEvent("progress", job.dir, self = job.self, peerId = job.peer, uuid = job.uuid,
            outbound = true, size = job.size, done = 4)
        val start = ShareWork(job, "sending")
        val offer = start.advance(event.copy(kind = "offering"))
        assertEquals(SharePhase.OFFERING, offer.phase)
        val transfer = offer.advance(event)
        assertEquals(SharePhase.TRANSFERRING, transfer.phase)
        for (invalid in listOf(event.copy(dir = "/other"), event.copy(self = "other"), event.copy(peerId = "other"),
            event.copy(uuid = ""), event.copy(outbound = false), event.copy(size = 11), event.copy(done = 3),
            event.copy(done = 11), event.copy(kind = "delivered"))) assertSame(transfer, transfer.advance(invalid))
        val retry = transfer.advance(event.copy(kind = "retrying"))
        assertEquals(SharePhase.RETRYING, retry.phase)
        val waiting = retry.advance(event.copy(done = 10))
        assertEquals(SharePhase.VERIFYING, waiting.phase)
        assertEquals("sending", waiting.status)
        val paused = waiting.copy(status = "paused")
        assertSame(paused, paused.advance(event))
    }

    @Test fun viewerGrantsAreShortLivedAndProfileScoped() {
        val root = Files.createTempDirectory("viewer").toFile()
        try {
            val file = File(ShareFiles.store(root.path, "n1"), "incoming/" + "a".repeat(32) + ".bin")
            file.parentFile!!.mkdirs()
            file.writeText("one")
            val event = ShareEvent("received", root.path, self = "n1", type = "file", path = file.path, size = 3)
            val grants = ShareViewerGrants()
            val token = grants.issue(event, 0)
            assertEquals(event, grants.resolve(token, root.path, 1))
            assertNull(grants.resolve(token, root.path, 900000))
            assertNull(grants.resolve(grants.issue(event, 0), "/other", 1))
            val fresh = grants.issue(event, 10)
            grants.revoke(root.path)
            assertNull(grants.resolve(fresh, root.path, 12))
            assertTrue(runCatching { grants.issue(event.copy(kind = "offer"), 0) }.isFailure)
            assertTrue(runCatching { grants.issue(event.copy(path = "/other"), 0) }.isFailure)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun safeMetadata() {
        assertEquals("file", ShareFiles.name(".."))
        val clean = ShareFiles.name("../bad/\u202ephoto\n.jpg")
        assertFalse(clean.contains('/') || clean.contains('\u202e') || clean.contains('\n'))
        assertTrue(ShareFiles.name("📷".repeat(200)).toByteArray().size <= 180)
        assertEquals("image/png", ShareFiles.mime("IMAGE/PNG"))
        assertEquals("application/octet-stream", ShareFiles.mime("image/png\r\nX: bad"))
        assertEquals("application/octet-stream", ShareFiles.mime("*/*"))
    }

    @Test fun stagingChecksActualByteCount() = runBlocking {
        val bytes = ByteArray(300000) { 42 }
        val copy = ByteArrayOutputStream()
        var last = 0L
        assertEquals(bytes.size.toLong(), ShareFiles.copy(bytes.inputStream(), copy, bytes.size.toLong()) { last = it })
        assertEquals(bytes.size.toLong(), last)
        assertArrayEquals(bytes, copy.toByteArray())
        copy.reset()
        assertTrue(runCatching { ShareFiles.copy(bytes.inputStream(), copy, 100000) {} }.isFailure)
        assertTrue(copy.size() <= 100000)
    }

    @Test fun resumedSendRequiresSameNodeAndPin() {
        val pin = "f".repeat(64)
        val state = ShareReply(dir = "one", self = "phone", listening = true, pins = mapOf("pc" to pin))
        val job = ShareJob("one", "phone", "pc", pin, UUID.randomUUID().toString(), "photo", "image/png", 12L)
        assertTrue(job.matches(state))
        assertFalse(job.matches(state.copy(dir = "two")))
        assertFalse(job.matches(state.copy(self = "other")))
        assertFalse(job.matches(state.copy(pins = mapOf("pc" to "b".repeat(64)))))
        assertFalse(job.matches(state.copy(listening = false)))
        assertFalse(job.copy(uuid = "../identity.pem").matches(state))
    }

    @Test fun receivedCopiesStayInsideNodeInbox() {
        // Android exposes the same directory through /data/user/0 and /data/data.
        val parent = Files.createTempDirectory("tailshare").toFile()
        val root = File(parent, ".")
        try {
            val store = ShareFiles.store(root.path, "n1")
            val file = File(store, "incoming/" + "a".repeat(32) + ".bin")
            file.parentFile!!.mkdirs()
            file.writeText("one")
            val event = ShareEvent("received", root.path, self = "n1", type = "file", path = file.path, size = 3)
            ShareFiles.rememberIncoming(event)
            assertEquals(listOf(event), ShareFiles.saved(root.path, "n1"))
            assertTrue(ShareFiles.saved(root.path, "n2").isEmpty())
            val secret = File(store, "identity.pem").apply { writeText("key") }
            assertTrue(runCatching { ShareFiles.received(event.copy(path = secret.path)) }.isFailure)
            assertTrue(runCatching { ShareFiles.received(event.copy(self = "../n1")) }.isFailure)
            assertTrue(runCatching { ShareFiles.received(event.copy(size = 2)) }.isFailure)
            ShareFiles.removeIncoming(event)
            assertFalse(file.exists())
            assertTrue(secret.exists())
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test fun startupOnlyDeletesOrphansAndSkipsActiveStaging() = runBlocking {
        val root = Files.createTempDirectory("tailshare").toFile()
        try {
            val outbox = File(root, "outbox").apply { mkdirs() }
            fun snapshot() = File(outbox, UUID.randomUUID().toString()).apply { writeText("copy") }
            val orphan = snapshot()
            val active = File(outbox, UUID.randomUUID().toString())
            val queued = listOf("nA", "nB").map { node ->
                val data = snapshot()
                val meta = File(root, "nodes/$node/queue/${data.name}.json")
                meta.parentFile!!.mkdirs()
                meta.writeText("{}")
                data
            }
            val unrelated = File(outbox, "manual.txt").apply { writeText("keep") }
            ShareFiles.stageSnapshot(active) {
                active.writeText("in progress")
                ShareFiles.reconcile(root)
                assertFalse(orphan.exists())
                assertTrue(active.exists())
                assertTrue(queued.all { it.exists() })
                assertTrue(unrelated.exists())
            }
            // Simulate process death after copying and before publishing metadata.
            ShareFiles.reconcile(root)
            assertFalse(active.exists())
            assertTrue(queued.all { it.exists() })
            assertTrue(unrelated.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun linkAndTextUseReviewedRecipientEvenAfterTrustChanges() {
        val pins = mutableMapOf("device" to "a".repeat(64))
        val displayed = ShareReply(dir = "profile", self = "phone", listening = true, pins = pins)
        val captured = displayed.recipient("device")
        pins["device"] = "b".repeat(64)
        assertEquals(ShareRecipient("profile", "device", "phone", "a".repeat(64)), captured)
        assertNotEquals(captured, displayed.recipient("device"))
        assertNull(displayed.recipient("unknown"))
        assertNull(displayed.copy(self = "").recipient("device"))
        assertNull(displayed.copy(listening = false).recipient("device"))
    }

    @Test fun batchIsSavedRecoveredAndDeletedWithoutFollowingSymlinks() {
        val root = Files.createTempDirectory("tailshare").toFile()
        try {
            val store = ShareFiles.store(root.path, "n1")
            val dir = File(store, "incoming/" + "f".repeat(32) + ".bin")
            val first = File(dir, "Top/Photos/photo.jpg")
            first.parentFile!!.mkdirs()
            first.writeText("one")
            val event = ShareEvent("received", root.path, self = "n1", type = "batch", path = dir.path, size = 3, count = 3)
            val recovered = ShareFiles.saved(root.path, "n1").single()
            assertEquals(3L, recovered.size)
            assertEquals(3, recovered.count)
            assertEquals("batch", recovered.type)
            ShareFiles.rememberIncoming(event)
            assertEquals(listOf(event), ShareFiles.saved(root.path, "n1"))
            val secret = File(store, "identity.pem").apply { writeText("key") }
            val alias = Files.createSymbolicLink(File(dir, "bad").toPath(), secret.toPath())
            assertTrue(runCatching { ShareFiles.removeIncoming(event) }.isFailure)
            assertTrue(first.exists())
            Files.delete(alias)
            ShareFiles.withIncoming(event) {
                assertTrue(runCatching { ShareFiles.removeIncoming(event) }.isFailure)
                assertTrue(first.exists())
            }
            ShareFiles.removeIncoming(event)
            assertFalse(dir.exists())
            assertTrue(secret.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun interruptedBatchCleansOnlyNumberedPayloads() = runBlocking {
        val root = Files.createTempDirectory("tailshare").toFile()
        try {
            val dir = File(root, "outbox").apply { mkdirs() }
            val batch = File(dir, UUID.randomUUID().toString())
            assertTrue(runCatching {
                ShareFiles.stageSnapshot(batch, batch = true) {
                    val payload = File(batch, "0").apply { writeText("file") }
                    ShareFiles.reconcile(root)
                    assertTrue(payload.exists())
                    error("source stopped")
                }
            }.isFailure)
            assertFalse(batch.exists())
            val big = 4L shl 30
            val persisted = ShareJob(root.path, "n1", "pc", "f".repeat(64), batch.name, "group", "", big,
                listOf(ShareEntry("folder", dir = true), ShareEntry("folder/large", size = big)))
            val json = AppJson.encodeToString(ShareJob.serializer(), persisted)
            assertEquals(persisted, AppJson.decodeFromString<ShareJob>(json))
            assertTrue(big < ShareFiles.MAX_SIZE)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun deliveredHistoryIsBoundedWithoutEvictingOtherProfilesOrPausedJobs() {
        val base = ShareJob("one", "self", "peer", "pin", "paused", "name", "mime", 42)
        var history = mapOf(
            "paused" to ShareWork(base, "paused"),
            "other" to ShareWork(base.copy(dir = "two", uuid = "other"), "delivered")
        )
        for (i in 1..25) history = ShareQueue.rememberResult(history, ShareWork(base.copy(uuid = i.toString()), "delivered"))
        assertEquals(18, history.size)
        assertTrue(history.keys.containsAll(listOf("other", "paused", "10", "25")))
        assertFalse("9" in history)
    }

    @Test fun receivedRootAndLeafCannotRedirectToAnotherItem() {
        val root = Files.createTempDirectory("tailshare").toFile()
        try {
            val first = ShareFiles.store(root.path, "n1")
            val other = ShareFiles.store(root.path, "n2")
            val payload = File(first, "incoming/" + "f".repeat(32) + ".bin")
            payload.parentFile!!.mkdirs()
            payload.writeText("one")
            val event = ShareEvent("received", root.path, self = "n1", type = "file", path = payload.path, size = 3)
            val alias = File(payload.parentFile, "a".repeat(32) + ".bin")
            Files.createSymbolicLink(alias.toPath(), payload.toPath())
            assertTrue(runCatching { ShareFiles.removeIncoming(event.copy(path = alias.path)) }.isFailure)
            other.mkdirs()
            val redirected = File(other, "incoming")
            Files.createSymbolicLink(redirected.toPath(), payload.parentFile!!.toPath())
            assertTrue(ShareFiles.saved(root.path, "n2").isEmpty())
            assertTrue(runCatching {
                ShareFiles.removeIncoming(event.copy(self = "n2", path = File(redirected, payload.name).path))
            }.isFailure)
            assertEquals("one", payload.readText())
            Files.delete(redirected.toPath())
            Files.delete(alias.toPath())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun refreshCannotResurrectAnUnpublishedOrRemovedSnapshot() = runBlocking {
        val root = Files.createTempDirectory("tailshare").toFile()
        try {
            val id = UUID.randomUUID().toString()
            val job = ShareJob(root.path, "node", "peer", "pin", id, "name", "mime", 1)
            val state = ShareReply(dir = root.path, self = "node")
            job.metadata.parentFile!!.mkdirs()
            job.data.parentFile!!.mkdirs()
            ShareFiles.stageSnapshot(job.data) {
                job.data.writeText("a")
                ShareFiles.write(job.metadata, AppJson.encodeToString(ShareJob.serializer(), job))
                ShareQueue.restore(state)
                assertFalse(id in ShareQueue.items.value)
            }
            ShareQueue.restore(state)
            val item = ShareQueue.items.value.getValue(id)
            assertEquals("paused", item.status)
            ShareQueue.forget(item)
            kotlinx.coroutines.withTimeout(5000) {
                while (id in ShareQueue.items.value) {
                    ShareQueue.restore(state)
                    kotlinx.coroutines.delay(1)
                }
            }
            ShareQueue.restore(state)
            assertFalse(id in ShareQueue.items.value)
            assertFalse(job.data.exists())
            assertFalse(job.metadata.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun migratePayloadOnlyAndExportWithoutOverwriting() {
        val root = Files.createTempDirectory("share-cache").toFile()
        try {
            val profile = File(root, "profile")
            val cache = File(root, "cache")
            val node = File(profile, "nodes/n1").apply { mkdirs() }
            val key = File(node, "identity.pem").apply { writeText("key") }
            val incoming = File(node, "incoming").apply { mkdirs() }
            val source = File(incoming, "a".repeat(32) + ".bin").apply { writeText("new") }
            val old = ShareEvent("received", profile.path, self = "n1", type = "file", name = "a.txt",
                path = source.path, size = 3)
            ShareFiles.rememberIncoming(old)
            ShareFiles.bind(profile, cache)
            repeat(2) { ShareFiles.migrate(profile) }
            val delivery = ShareFiles.saved(profile.path, "n1").single()
            assertEquals("a.txt", delivery.name)
            assertTrue(ShareFiles.received(delivery).startsWith(cache))
            val dest = File(root, "folder").apply { mkdirs() }
            val existing = File(dest, "a.txt").apply { writeText("old") }
            assertTrue(runCatching { TaildropSave.moveShare(DirSink(existing), delivery) }.isFailure)
            assertEquals("new", ShareFiles.received(delivery).readText())
            TaildropSave.moveShare(DirSink(dest), delivery)
            assertEquals("old", existing.readText())
            assertEquals("new", File(dest, "a (1).txt").readText())
            assertTrue(ShareFiles.saved(profile.path, "n1").isEmpty())
            cache.deleteRecursively()
            assertEquals("key", key.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun folderCopyKeepsHierarchyAndRemovesOnlyCompletedCache() {
        val root = Files.createTempDirectory("share-tree").toFile()
        try {
            val folder = File(root, "nodes/n1/incoming/" + "b".repeat(32) + ".bin")
            File(folder, "sub").mkdirs()
            File(folder, "sub/data").writeText("new")
            val delivery = ShareEvent("received", root.path, self = "n1", type = "batch", path = folder.path, size = 3)
            val dest = File(root, "folder")
            TaildropSave.moveShare(DirSink(dest), delivery)
            assertFalse(folder.exists())
            assertEquals("new", File(dest, "TailShare-bbbbbbbb/sub/data").readText())
        } finally { root.deleteRecursively() }
    }
}
