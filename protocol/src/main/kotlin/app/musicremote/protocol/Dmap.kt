package app.musicremote.protocol

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8

/**
 * DMAP: a tree of tagged values. Each element is a 4-byte ASCII tag, a 4-byte big-endian length,
 * then the payload. Containers hold further elements. Leaf types are not self-describing, so a node
 * keeps its raw bytes and the caller picks the interpretation (string, int, bytes).
 */
class DmapNode(val tag: String, val raw: ByteArray, val children: List<DmapNode>?) {
    val isContainer: Boolean get() = children != null

    fun string(): String = String(raw, UTF_8)

    /** Unsigned big-endian integer of up to 8 bytes. */
    fun long(): Long {
        var v = 0L
        for (b in raw) v = (v shl 8) or (b.toLong() and 0xff)
        return v
    }

    fun int(): Int = long().toInt()

    /** First direct child with [tag]. */
    operator fun get(tag: String): DmapNode? = children?.firstOrNull { it.tag == tag }

    /** All direct children with [tag]. */
    fun all(tag: String): List<DmapNode> = children?.filter { it.tag == tag }.orEmpty()

    /** Depth-first search for the first node with [tag], including this node. */
    fun find(tag: String): DmapNode? {
        if (this.tag == tag) return this
        children?.forEach { c -> c.find(tag)?.let { return it } }
        return null
    }

    fun findAll(tag: String): List<DmapNode> {
        val out = ArrayList<DmapNode>()
        fun walk(n: DmapNode) {
            if (n.tag == tag) out += n else n.children?.forEach(::walk)
        }
        walk(this)
        return out
    }

    fun str(tag: String): String? = this[tag]?.string()
    fun num(tag: String): Long? = this[tag]?.long()

    override fun toString(): String = buildString { dump(this, 0) }

    private fun dump(sb: StringBuilder, depth: Int) {
        sb.append("  ".repeat(depth)).append(tag)
        if (children != null) {
            sb.append('\n')
            children.forEach { it.dump(sb, depth + 1) }
        } else {
            sb.append(": ")
            if (tag in Dmap.STRING_TAGS) sb.append('"').append(string()).append('"')
            else if (raw.size in setOf(1, 2, 4, 8)) sb.append(long())
            else sb.append("<").append(raw.size).append(" bytes>")
            sb.append('\n')
        }
    }
}

object Dmap {
    /** Tags known to be containers in DAAP/DACP responses. */
    val CONTAINER_TAGS = setOf(
        "msrv", "mlog", "mupd", "avdb", "mlcl", "mlit", "aply", "apso", "adbs", "cmst", "mdcl",
        "cmpa", "casp", "cmgt", "agal", "agar", "abro", "abar", "abal", "abgn", "mshl", "mccr",
        "cacr", "msml", "aeSV", "ceQR", "ceQS", "cmcp",
    )

    /** Leaf tags that hold text (never treated as containers, even if the bytes happen to parse). */
    val STRING_TAGS = setOf(
        "minm", "cann", "cana", "canl", "cang", "asal", "asar", "asaa", "asgn", "ascm", "cmnm",
        "cmty", "mshc", "ascp", "asfm", "asdt", "assn", "assa", "assl", "ceQP", "ceQn", "ceQr",
        "ceQa", "ceQg", "mcnm", "mcna",
    )

    fun decode(bytes: ByteArray): List<DmapNode> = decode(bytes, 0, bytes.size)

    /** Decode a response that has exactly one top-level element. */
    fun decodeRoot(bytes: ByteArray): DmapNode =
        decode(bytes).firstOrNull() ?: throw DmapException("empty DMAP response")

    private fun decode(buf: ByteArray, start: Int, end: Int): List<DmapNode> {
        val out = ArrayList<DmapNode>()
        var i = start
        while (i + 8 <= end) {
            val tag = String(buf, i, 4, Charsets.ISO_8859_1)
            val len = readInt(buf, i + 4)
            val pStart = i + 8
            val pEnd = pStart + len
            if (len < 0 || pEnd > end) throw DmapException("bad length $len for $tag at $i")
            val raw = buf.copyOfRange(pStart, pEnd)
            val children = when {
                tag in CONTAINER_TAGS -> decode(buf, pStart, pEnd)
                tag in STRING_TAGS -> null
                looksLikeContainer(buf, pStart, pEnd) -> decode(buf, pStart, pEnd)
                else -> null
            }
            out += DmapNode(tag, raw, children)
            i = pEnd
        }
        return out
    }

    private fun looksLikeContainer(buf: ByteArray, start: Int, end: Int): Boolean {
        if (end - start < 8) return false
        var i = start
        while (i < end) {
            if (i + 8 > end) return false
            for (k in 0 until 4) {
                val c = buf[i + k].toInt() and 0xff
                if (c !in 48..122) return false
            }
            val len = readInt(buf, i + 4)
            if (len < 0) return false
            i += 8 + len
        }
        return i == end
    }

    private fun readInt(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xff) shl 24) or ((b[o + 1].toInt() and 0xff) shl 16) or
            ((b[o + 2].toInt() and 0xff) shl 8) or (b[o + 3].toInt() and 0xff)

    /** Builder for encoding DMAP. */
    class Writer {
        private val out = ByteArrayOutputStream()

        fun bytes(tag: String, value: ByteArray) = apply {
            require(tag.length == 4)
            out.write(tag.toByteArray(Charsets.ISO_8859_1))
            val n = value.size
            out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
            out.write(value)
        }

        fun string(tag: String, value: String) = bytes(tag, value.toByteArray(UTF_8))

        fun int(tag: String, value: Long, size: Int) = bytes(tag, ByteArray(size) { i ->
            (value ushr (8 * (size - 1 - i))).toByte()
        })

        fun container(tag: String, body: Writer.() -> Unit) = bytes(tag, Writer().apply(body).toByteArray())

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    fun write(body: Writer.() -> Unit): ByteArray = Writer().apply(body).toByteArray()
}

class DmapException(msg: String) : Exception(msg)
