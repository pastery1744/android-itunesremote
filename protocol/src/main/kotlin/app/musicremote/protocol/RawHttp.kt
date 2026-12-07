package app.musicremote.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Minimal HTTP/1.1 GET client.
 *
 * Why not OkHttp: Music requires literal single quotes in DACP query strings
 * (e.g. `playspec?database-spec='dmap.persistentid:0x...'`) and answers HTTP 500 when they are
 * percent-encoded. OkHttp's HttpUrl always encodes `'` in queries, so it cannot send these requests.
 * This client writes the request line exactly as given. Verified against Music 1.6.6 (Phase 0).
 */
class RawHttp(
    private val connectTimeoutMs: Int = 4000,
) {
    data class Response(val code: Int, val headers: Map<String, String>, val body: ByteArray)

    suspend fun get(
        host: String,
        port: Int,
        pathAndQuery: String,
        headers: Map<String, String>,
        readTimeoutMs: Int,
    ): Response = withContext(Dispatchers.IO) {
        val socket = Socket()
        // Close the socket if the coroutine is cancelled so a blocked read returns at once.
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { runCatching { socket.close() } }
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs
            val req = buildString {
                append("GET ").append(pathAndQuery).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append(':').append(port).append("\r\n")
                headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                append("Connection: close\r\n\r\n")
            }
            socket.getOutputStream().apply { write(req.toByteArray(Charsets.UTF_8)); flush() }
            readResponse(BufferedInputStream(socket.getInputStream()))
        } finally {
            handle?.dispose()
            runCatching { socket.close() }
        }
    }

    private fun readResponse(input: InputStream): Response {
        val status = readLine(input) ?: throw IOException("empty response")
        val parts = status.split(' ')
        val code = parts.getOrNull(1)?.toIntOrNull() ?: throw IOException("bad status line")
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val c = line.indexOf(':')
            if (c > 0) headers[line.substring(0, c).trim().lowercase()] = line.substring(c + 1).trim()
        }
        val body = when {
            headers["transfer-encoding"]?.contains("chunked", true) == true -> readChunked(input)
            headers["content-length"] != null -> readExactly(input, headers["content-length"]!!.toInt())
            code == 204 || code == 304 -> ByteArray(0)
            else -> input.readBytes()
        }
        return Response(code, headers, body)
    }

    private fun readLine(input: InputStream): String? {
        val sb = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.size() == 0) null else sb.toString(Charsets.ISO_8859_1.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.write(b)
        }
        return sb.toString(Charsets.ISO_8859_1.name())
    }

    private fun readExactly(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) throw IOException("truncated body ($off/$n)")
            off += r
        }
        return buf
    }

    private fun readChunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(input) ?: throw IOException("truncated chunk")
            val size = sizeLine.substringBefore(';').trim().toInt(16)
            if (size == 0) {
                while (readLine(input)?.isNotEmpty() == true) { /* trailers */ }
                break
            }
            out.write(readExactly(input, size))
            readLine(input)
        }
        return out.toByteArray()
    }
}
