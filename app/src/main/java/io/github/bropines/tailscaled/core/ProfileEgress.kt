package io.github.bropines.tailscaled.core

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import android.util.Log
import appctr.Appctr
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** One user-initiated test. A fresh tunnel avoids reusing a connection from another exit. */
internal object ProfileEgress {
    enum class Result { UNAVAILABLE, ADOPTED, CHANGED, SOCKS_FAILED, TLS_FAILED, REACHED }

    private fun selected(context: Context, accountId: String): String? {
        if (AccountManager.activeId(context) != accountId || !Appctr.isRunning()) return null
        val id = AccountManager.profilePrefs(context, accountId).getString("exit_node_id", null)
        if (id.isNullOrBlank()) return null
        val status = DaemonStatus.readOrNull() ?: return null
        return id.takeIf { status.peers?.values?.any { peer -> peer.id == id && peer.exitNode == true } == true }
    }

    // Capture only the options actually passed to this daemon. Edited preferences
    // may already point to an unrelated port while a restart is pending.
    private class Listener(val account: String, val bind: String, val user: String, val password: String)
    private val adopted = Listener("", "", "", "")
    @Volatile private var listener: Listener? = null

    fun bind(account: String, bind: String, user: String, password: String, adoptedRoot: Boolean) {
        // The boot script may have launched a different listener. Never send
        // credentials to the port in the new settings when merely attaching.
        listener = if (adoptedRoot) adopted else Listener(account, bind, user, password)
    }

    fun clear() { listener = null }

    internal fun boundFor(account: String): Boolean = listener?.account == account

    fun check(context: Context, accountId: String): Result = try {
        probe(context, accountId)
    } catch (_: Exception) {
        Result.UNAVAILABLE
    }

    private fun probe(context: Context, accountId: String): Result {
        if (listener === adopted) return Result.ADOPTED
        val active = listener?.takeIf { it.account == accountId } ?: return Result.UNAVAILABLE
        val address = loopback(active.bind) ?: return Result.UNAVAILABLE
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return Result.UNAVAILABLE
        val network = cm.activeNetwork ?: return Result.UNAVAILABLE
        val run = Appctr.getDaemonStartTime()
        fun current() = listener === active && AccountManager.activeId(context) == accountId &&
            Appctr.isRunning() && Appctr.getDaemonStartTime() == run && cm.activeNetwork == network &&
            active.bind == GlobalSettings.getSocks5BindAddr(context) &&
            active.user == GlobalSettings.getString(context, "socks5_user", "") &&
            active.password == GlobalSettings.getString(context, "socks5_pass", "")
        val id = selected(context, accountId) ?: return Result.UNAVAILABLE
        if (!current()) return Result.CHANGED
        val start = SystemClock.elapsedRealtime()
        var stage = "local"
        val result = try {
            Socket(Proxy.NO_PROXY).use { socket ->
                socket.connect(address, 2_000)
                if (!current()) return Result.CHANGED
                socket.soTimeout = 5_000
                stage = "auth"
                tunnel(DataInputStream(socket.getInputStream()), socket.getOutputStream(), active.user, active.password) { timeout ->
                    socket.soTimeout = timeout
                    stage = "connect"
                }
                val connected = SystemClock.elapsedRealtime()
                if (!current() || selected(context, accountId) != id) return Result.CHANGED
                stage = "tls"
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                (factory.createSocket(socket, "1.1.1.1", 443, true) as SSLSocket).use { tls ->
                    tls.soTimeout = 5_000
                    tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    tls.startHandshake()
                    Log.i("ProfileEgress", "SOCKS5=${connected - start}ms TLS=${SystemClock.elapsedRealtime() - connected}ms")
                }
            }
            Result.REACHED
        } catch (e: Exception) {
            Log.w("ProfileEgress", "$stage failed after ${SystemClock.elapsedRealtime() - start}ms (${e.javaClass.simpleName})")
            if (stage == "tls") Result.TLS_FAILED else Result.SOCKS_FAILED
        }
        return if (selected(context, accountId) != id || !current()) Result.CHANGED else result
    }

    /** Never send local proxy credentials to a hostname, LAN address or a system proxy. */
    internal fun loopback(bind: String): InetSocketAddress? {
        val port = NetAddr.port(bind)?.takeIf { it in 1..65535 } ?: return null
        val host = NetAddr.dialableHost(bind)
        if (host == "::1") return InetSocketAddress(InetAddress.getByAddress(ByteArray(16).apply { this[15] = 1 }), port)
        val parts = host.split('.')
        if (parts.size != 4 || parts.first() != "127") return null
        val bytes = parts.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 }?.toByte() ?: return null }
        return InetSocketAddress(InetAddress.getByAddress(bytes.toByteArray()), port)
    }

    internal fun tunnel(
        input: DataInputStream, out: OutputStream, user: String, password: String,
        setConnectTimeout: (Int) -> Unit,
    ) {
        val auth = user.isNotEmpty() && password.isNotEmpty()
        val method = if (auth) 2 else 0
        out.write(byteArrayOf(5, 1, method.toByte()))
        check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == method)
        if (auth) {
            val u = user.toByteArray()
            val p = password.toByteArray()
            require(u.size in 1..255 && p.size in 1..255)
            out.write(byteArrayOf(1, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p)
            check(input.readUnsignedShort() == 0x0100)
        }
        // The daemon allows 15s to dial. A cold WireGuard peer can need
        // more than 5s just to retry its first handshake.
        setConnectTimeout(16_000)
        // SOCKS5 CONNECT to 1.1.1.1:443, without a DNS lookup.
        out.write(byteArrayOf(5, 1, 0, 1, 1, 1, 1, 1, 1, 0xbb.toByte()))
        check(input.readUnsignedShort() == 0x0500 && input.readUnsignedByte() == 0)
        val size = when (input.readUnsignedByte()) {
            1 -> 4
            4 -> 16
            3 -> input.readUnsignedByte()
            else -> error("Invalid SOCKS address")
        }
        input.readFully(ByteArray(size + 2))
    }
}
