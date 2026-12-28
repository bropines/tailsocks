package io.github.bropines.tailscaled.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TailSharePairTest {
    private val fp = "af".repeat(32)

    @Test fun pairingIsStrictAndDistinguishesNetworks() {
        val node = SharePair("nAbc_123", fp)
        val local = SharePair("lan:192.168.10.5", fp)
        assertEquals(node, SharePair.parse(node.code()))
        assertEquals(local, SharePair.parse(local.code()))
        assertTrue(local.code().contains("id=lan%3A192.168.10.5"))
        for (invalid in listOf(
            node.code() + "&id=other", node.code() + "&ip=192.168.1.1",
            node.code().replace("v=1", "v=2"), node.code().replace("pair?", "pair/path?"),
            node.code().replace(fp, "bad"), node.code() + "#fragment",
            local.code().substringBefore("&ip="), local.code().replace("ip=192.168.10.5", "ip=10.0.0.5")
        )) assertNull(invalid, SharePair.parse(invalid))
        for (ip in listOf("127.0.0.1", "10.0.0.999", "8.8.8.8", "192.168.01.1", "172.32.0.1", "::1")) {
            assertNull(SharePair.parse(SharePair("lan:$ip", fp).code()))
        }
        assertTrue(SharePair.privateIP("172.31.0.1"))
    }

    @Test fun unsafeFolderComponentsAreRejected() {
        for (name in listOf("../x", ".", "..", "aux.txt", "com1", "d\\x", "z:", "a.", " hello", "x\u202e.jpg")) {
            assertTrue(name, runCatching { ShareFolder.component(name) }.isFailure)
        }
        assertEquals("тест.jpg", ShareFolder.component("тест.jpg"))
    }

    @Test fun folderPreservesHierarchyAndRejectsCyclesAndDuplicates() = runBlocking {
        suspend fun paths(root: List<ShareFolder.Entry>): List<String> {
            val names = mutableListOf<String>()
            ShareFolder.walk("root", "Top", children = { parent ->
                if (parent == "root") root else listOf(ShareFolder.Entry("file", "a.txt", false))
            }) { path, _ -> names.add(path) }
            return names
        }
        val dir = ShareFolder.Entry("dir", "Photos", true)
        assertEquals(listOf("Top", "Top/Photos", "Top/Photos/a.txt"), paths(listOf(dir)))
        assertTrue(runCatching { paths(listOf(dir, ShareFolder.Entry("2", "photos", false))) }.isFailure)
        assertTrue(runCatching { paths(listOf(dir.copy(id = "root"))) }.isFailure)
        assertTrue(runCatching {
            ShareFolder.walk("0", "root", children = {
                listOf(ShareFolder.Entry((it.toInt() + 1).toString(), "sub", true))
            }) { _, _ -> }
        }.isFailure)
    }

    @Test fun onlyBrowsableSchemesAndHostsAreHandled() {
        for (scheme in listOf("https", "http", "tg", "discord", "steam", "zoommtg", "spotify")) {
            assertEquals(scheme, ShareLink.scheme("$scheme://example.test/a?b=1"))
        }
        for (invalid in listOf(
            "intent://example.test", "content://secret", "javascript://a", "file:///etc", "https://x@y",
            "https:///empty", "tg://test/%0a", "tg://test/\u202e", "https://example.test/\\unsafe",
            "https://example.test/" + "a".repeat(16384)
        )) assertNull(invalid, ShareLink.scheme(invalid))
    }
}
