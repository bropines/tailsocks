package io.github.bropines.tailscaled.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests for Root Mode FBE / Before-First-Unlock (Direct Boot) helpers and
 * the `tailscaled.sh` / `tailscale_cli.sh` script templates.
 */
class RootDirectBootTest {

    private fun asset(name: String): String {
        val module = listOf(File("."), File("app")).first { File(it, "src/main/assets/scripts/$name").isFile }
        return File(module, "src/main/assets/scripts/$name").readText()
    }

    @Test
    fun `bfuSyncScript mirrors state with strict permissions when enabled`() {
        val script = RootDaemon.bfuSyncScript(
            stateDir = "/data/user/0/io.github.bropines.tailscaled/files/states/default",
            bfuDir = "/data/adb/tailsocks/bfu",
            bfuStateDir = "/data/adb/tailsocks/bfu/state",
            enabled = true,
        )
        assertTrue(script.contains("chmod 700 '/data/adb/tailsocks/bfu' '/data/adb/tailsocks/bfu/state'"))
        assertTrue(script.contains("cp -f '/data/user/0/io.github.bropines.tailscaled/files/states/default'/tailscaled.state"))
        assertTrue(script.contains("chmod 600 '/data/adb/tailsocks/bfu/state'/tailscaled.state"))
    }

    @Test
    fun `bfuSyncScript removes mirror directory when disabled`() {
        val script = RootDaemon.bfuSyncScript(
            stateDir = "/data/user/0/io.github.bropines.tailscaled/files/states/default",
            bfuDir = "/data/adb/tailsocks/bfu",
            bfuStateDir = "/data/adb/tailsocks/bfu/state",
            enabled = false,
        )
        assertTrue(script.contains("rm -rf '/data/adb/tailsocks/bfu'"))
        assertFalse(script.contains("cp -f"))
    }

    @Test
    fun `bfuHandoffScript stops BFU daemon by socket and copies back newer state`() {
        val script = RootDaemon.bfuHandoffScript(
            bfuSocket = "/data/adb/tailsocks/bfu/tailscaled.sock",
            bfuStateDir = "/data/adb/tailsocks/bfu/state",
            stateDir = "/data/user/0/io.github.bropines.tailscaled/files/states/default",
        )
        assertTrue(script.contains("--socket=/data/adb/tailsocks/bfu/tailscaled.sock"))
        assertTrue(script.contains("pkill -15 -f"))
        assertTrue(script.contains("rm -f '/data/adb/tailsocks/bfu/tailscaled.sock'"))
        assertTrue(script.contains("-nt '/data/user/0/io.github.bropines.tailscaled/files/states/default/tailscaled.state'"))
    }

    @Test
    fun `boot script handles FBE before-first-unlock and user-0 state paths`() {
        val script = asset("tailscaled.sh")
        assertTrue(script.contains("ce_unlocked()"))
        assertTrue(script.contains("sys.user.0.ce_available"))
        assertTrue(script.contains("TAILSOCKS_DIRECT_BOOT"))
        assertTrue(script.contains("start_bfu_daemon"))
        assertTrue(script.contains("start_ce_daemon"))
        assertTrue(script.contains("\"/data/user/0/\$PKG\"/files/states/*"))
    }

    @Test
    fun `CLI wrapper falls back to BFU socket before first unlock`() {
        val wrapper = asset("tailscale_cli.sh")
        assertTrue(wrapper.contains("BFU_SOCKET_PATH=\"%BFU_SOCKET%\""))
        assertTrue(wrapper.contains("if [ ! -S \"\$SOCKET_PATH\" ] && [ -S \"\$BFU_SOCKET_PATH\" ]; then"))
    }
}
