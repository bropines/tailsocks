package io.github.bropines.tailscaled.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LogDumpTest {
    @Test
    fun `a reply with its line breaks as text becomes lines`() {
        val raw = "portmapper: [v1] UPnP reply {Location:x}, \"HTTP/1.1 200 OK\\r\\nCACHE-CONTROL: max-age=120\\r\\nST: urn:x\\r\\n\\r\\n\""
        assertEquals(
            "portmapper: [v1] UPnP reply {Location:x}, \"HTTP/1.1 200 OK\nCACHE-CONTROL: max-age=120\nST: urn:x\n\"",
            unescapeLogDump(raw)
        )
    }

    @Test
    fun `a single backslash n is left alone`() {
        val raw = "open C:\\new\\folder failed"
        assertEquals(raw, unescapeLogDump(raw))
    }

    @Test
    fun `an ordinary line is left alone`() {
        val raw = "magicsock: disco: node [n1Kx2] now using 192.168.1.20:41641"
        assertEquals(raw, unescapeLogDump(raw))
    }
}
