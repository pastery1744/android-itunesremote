package app.musicremote.protocol

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * The tiny HTTP server Music calls during pairing. Run it only while the pairing screen is open.
 * Accepts only LAN (private, link-local, loopback) clients and only a correct pairing hash.
 */
class PairingServer(
    private val pairId: String,
    private val code: String,
    private val guid: ByteArray,
    private val deviceName: String,
    private val onPaired: (servicename: String, client: InetAddress) -> Unit,
    private val onEvent: (String) -> Unit = {},
) {
    private var server: ServerSocket? = null
    @Volatile private var paired = false

    val port: Int get() = server?.localPort ?: 0

    fun start(): Int {
        val s = ServerSocket(0)
        server = s
        thread(name = "pairing-server", isDaemon = true) {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: SocketException) { break }
                thread(isDaemon = true) { handle(c) }
            }
        }
        return s.localPort
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun handle(c: Socket): Unit = c.use { sock ->
        sock.soTimeout = 5000
        val addr = sock.inetAddress
        if (!isLan(addr)) {
            onEvent("rejected non-LAN client")
            respond(sock, 403, null)
            return
        }
        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
        val requestLine = reader.readLine() ?: return
        while (reader.readLine()?.isNotEmpty() == true) { /* skip headers */ }
        val target = requestLine.split(' ').getOrNull(1) ?: return respond(sock, 400, null)
        val path = target.substringBefore('?')
        val query = parseQuery(target.substringAfter('?', ""))
        if (path != "/pair" || paired) return respond(sock, 404, null)
        val pc = query["pairingcode"].orEmpty()
        if (!Pairing.verify(pairId, code, pc)) {
            onEvent("wrong code entered in Music")
            return respond(sock, 404, null)
        }
        paired = true
        respond(sock, 200, Pairing.response(guid, deviceName))
        onPaired(query["servicename"].orEmpty(), addr)
    }

    private fun respond(sock: Socket, code: Int, body: ByteArray?) {
        val reason = when (code) { 200 -> "OK"; 403 -> "Forbidden"; 404 -> "Not Found"; else -> "Bad Request" }
        val b = body ?: ByteArray(0)
        val head = "HTTP/1.1 $code $reason\r\nContent-Type: application/x-dmap-tagged\r\n" +
            "Content-Length: ${b.size}\r\nConnection: close\r\n\r\n"
        sock.getOutputStream().apply { write(head.toByteArray(Charsets.ISO_8859_1)); write(b); flush() }
    }

    companion object {
        fun isLan(a: InetAddress): Boolean = when (a) {
            is Inet4Address -> a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress
            is Inet6Address -> a.isLinkLocalAddress || a.isLoopbackAddress || a.isSiteLocalAddress ||
                (a.address[0].toInt() and 0xfe) == 0xfc // unique local fc00::/7
            else -> false
        }

        fun parseQuery(q: String): Map<String, String> = q.split('&').filter { '=' in it }.associate {
            val (k, v) = it.split('=', limit = 2)
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }
    }
}
