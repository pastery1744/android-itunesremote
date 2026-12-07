package app.musicremote.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class PairingTest {
    @Test fun hashMatchesKnownVector() {
        assertEquals("690E6FF61E0D7C747654A42AED17047D", Pairing.hash("0000000000000001", "1234"))
    }

    @Test fun verifyIsCaseInsensitive() {
        assertTrue(Pairing.verify("0000000000000001", "1234", "690e6ff61e0d7c747654a42aed17047d"))
        assertFalse(Pairing.verify("0000000000000001", "1235", "690E6FF61E0D7C747654A42AED17047D"))
    }

    @Test fun responseShape() {
        val guid = "0011223344556677".hexToBytes()
        val root = Dmap.decodeRoot(Pairing.response(guid, "Pixel"))
        assertEquals("cmpa", root.tag)
        assertEquals(0x0011223344556677L, root.num("cmpg"))
        assertEquals("Pixel", root.str("cmnm"))
        assertEquals("iPod", root.str("cmty"))
    }

    @Test fun guidIsNotPairId() {
        assertEquals(16, Pairing.newPairId().length)
        assertEquals(8, Pairing.newGuid().size)
    }

    @Test fun serverAcceptsCorrectHashOnly() {
        val pair = "00000000000000AB"
        val latch = CountDownLatch(1)
        var service = ""
        val srv = PairingServer(pair, "4321", ByteArray(8) { it.toByte() }, "Test", { s, _ -> service = s; latch.countDown() })
        val port = srv.start()
        try {
            val bad = get(port, "/pair?pairingcode=${Pairing.hash(pair, "0000")}&servicename=ABC")
            assertTrue(bad.startsWith("HTTP/1.1 404"))
            val good = get(port, "/pair?pairingcode=${Pairing.hash(pair, "4321")}&servicename=0123456789ABCDEF")
            assertTrue(good, good.startsWith("HTTP/1.1 200"))
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals("0123456789ABCDEF", service)
            // A second pairing attempt after success is refused.
            assertTrue(get(port, "/pair?pairingcode=${Pairing.hash(pair, "4321")}&servicename=X").startsWith("HTTP/1.1 404"))
        } finally {
            srv.stop()
        }
    }

    @Test fun lanCheck() {
        assertTrue(PairingServer.isLan(InetAddress.getByName("192.168.1.20")))
        assertTrue(PairingServer.isLan(InetAddress.getByName("10.1.2.3")))
        assertTrue(PairingServer.isLan(InetAddress.getByName("fe80::1")))
        assertFalse(PairingServer.isLan(InetAddress.getByName("8.8.8.8")))
    }

    private fun get(port: Int, path: String): String = Socket("127.0.0.1", port).use { s ->
        s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
        s.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
    }
}

class DmapTest {
    /** Same structure Music 1.6.6 returned for playstatusupdate (values synthetic). */
    private fun playStatusBytes() = Dmap.write {
        container("cmst") {
            int("mstt", 200, 4)
            int("cmsr", 14, 4)
            int("caps", 4, 1)
            int("cash", 0, 1)
            int("carp", 2, 1)
            int("cavc", 1, 1)
            bytes("canp", byteArrayOf(0, 0, 0, 0x3d, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0x06, 0xa6.toByte()))
            string("cann", "Song")
            string("cana", "Artist")
            string("canl", "Album")
            string("cang", "Genre")
            int("aeGs", 1, 1)
            int("cant", 88296, 4)
            int("cast", 200571, 4)
        }
    }

    @Test fun parsesPlayStatus() {
        val s = PlayStatus.parse(Dmap.decodeRoot(playStatusBytes()), 1000)
        assertEquals(14, s.revision)
        assertEquals(PlayState.PLAYING, s.state)
        assertEquals(RepeatMode.ALL, s.repeat)
        assertEquals("Song", s.title)
        assertEquals(61, s.databaseId)
        assertEquals(0x106a6, s.itemId)
        assertEquals(200571L - 88296L, s.positionMs)
    }

    @Test fun eightCharStringStaysString() {
        // "Heavenly" is 8 bytes; a naive decoder would read it as an integer.
        val root = Dmap.decodeRoot(Dmap.write { container("mlit") { string("ceQP", "Heavenly") } })
        assertEquals("Heavenly", root.str("ceQP"))
        assertFalse(root["ceQP"]!!.isContainer)
    }

    @Test fun unknownContainerDetectedStructurally() {
        val root = Dmap.decodeRoot(Dmap.write { container("zzzz") { int("abcd", 7, 4) } })
        assertTrue(root.isContainer)
        assertEquals(7L, root.num("abcd"))
    }

    @Test fun itemsAndContainers() {
        val bytes = Dmap.write {
            container("apso") {
                int("mstt", 200, 4); int("mtco", 2, 4); int("mrco", 2, 4)
                container("mlcl") {
                    container("mlit") { int("miid", 21783, 4); string("minm", "2 Soon 2 Tell"); int("mcti", 45182, 4); int("mper", -0x3e3dL, 8) }
                    container("mlit") { int("miid", 21789, 4); string("minm", "Sungrave"); int("mcti", 45183, 4) }
                }
            }
        }
        val root = Dmap.decodeRoot(bytes)
        val items = root.findAll("mlit")
        assertEquals(2, items.size)
        assertEquals("Sungrave", items[1].str("minm"))
        assertEquals(45182L, items[0].num("mcti"))
    }

    /** Decodes the real captures from Phase 0 if they exist locally (they are not committed). */
    @Test fun phase0FixturesIfPresent() {
        val dir = listOf(File("../phase0/fixtures"), File("phase0/fixtures")).firstOrNull { it.isDirectory } ?: return
        dir.listFiles { f -> f.name.endsWith(".dmap") }!!.forEach { f ->
            val root = Dmap.decodeRoot(f.readBytes())
            assertNotNull(f.name, root.tag)
        }
        File(dir, "playstatus.dmap").takeIf { it.exists() }?.let {
            val s = PlayStatus.parse(Dmap.decodeRoot(it.readBytes()), 0)
            assertTrue(s.state != PlayState.UNKNOWN)
        }
        File(dir, "container-62-items.dmap").takeIf { it.exists() }?.let {
            assertEquals(9133, Dmap.decodeRoot(it.readBytes()).findAll("mlit").size)
        }
    }
}

class ClientTest {
    /** A one-shot fake Music: records the exact request line and replies with [body]. */
    private fun fake(code: Int, body: ByteArray, seen: MutableList<String>): Int {
        val ss = ServerSocket(0)
        thread(isDaemon = true) {
            repeat(4) {
                val s = runCatching { ss.accept() }.getOrNull() ?: return@thread
                s.use {
                    val r = it.getInputStream().bufferedReader()
                    seen += r.readLine()
                    while (r.readLine()?.isNotEmpty() == true) {}
                    it.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body)
                }
            }
        }
        return ss.localPort
    }

    @Test fun playspecKeepsLiteralQuotes() = runBlocking {
        val seen = mutableListOf<String>()
        val port = fake(204, ByteArray(0), seen)
        val c = DacpClient("127.0.0.1", port)
        c.playSpec(0x1122334455667788L, 0x5, 0x10642)
        assertEquals(
            "GET /ctrl-int/1/playspec?database-spec='dmap.persistentid:0x1122334455667788'" +
                "&container-spec='dmap.persistentid:0x5'&container-item-spec='dmap.containeritemid:0x10642' HTTP/1.1",
            seen.single(),
        )
    }

    /** Forms verified against Music 1.6.6 to queue the rest of the library/playlist (phase0/RESULTS.md). */
    @Test fun playInContextRequestLines() = runBlocking {
        val seen = mutableListOf<String>()
        val port = fake(204, ByteArray(0), seen)
        val c = DacpClient("127.0.0.1", port)
        c.playLibrarySong(5000)
        c.playContainer(0x1122334455667788L, 0x5)
        c.jumpAhead(99)
        assertEquals(
            listOf(
                "GET /ctrl-int/1/cue?command=clear HTTP/1.1",
                "GET /ctrl-int/1/cue?command=play&query=('com.apple.itunes.mediakind:1','com.apple.itunes.mediakind:32')&index=5000&sort=name HTTP/1.1",
                "GET /ctrl-int/1/playspec?database-spec='dmap.persistentid:0x1122334455667788'&container-spec='dmap.persistentid:0x5' HTTP/1.1",
                "GET /ctrl-int/1/playqueue-edit?command=playnow&index=99 HTTP/1.1",
            ),
            seen,
        )
    }

    @Test fun songsByNameUsesTheCueQueryAndSort() = runBlocking {
        val seen = mutableListOf<String>()
        val port = fake(200, Dmap.write { container("apso") { int("mtco", 0, 4) } }, seen)
        DacpClient("127.0.0.1", port).containerItems(61, 62, songsByName = true)
        assertTrue(seen.single(), seen.single().contains("&type=music&sort=name&query=('com.apple.itunes.mediakind:1','com.apple.itunes.mediakind:32') HTTP/1.1"))
    }

    @Test fun loginStoresSessionAndAppendsIt() = runBlocking {
        val seen = mutableListOf<String>()
        val port = fake(200, Dmap.write { container("mlog") { int("mstt", 200, 4); int("mlid", 1234, 4) } }, seen)
        val c = DacpClient("127.0.0.1", port)
        assertEquals(1234, c.login("ABCDEF0123456789"))
        runCatching { c.next() }
        assertEquals("GET /login?pairing-guid=0xABCDEF0123456789 HTTP/1.1", seen[0])
        assertTrue(seen[1], seen[1].startsWith("GET /ctrl-int/1/nextitem?session-id=1234 "))
    }

    @Test(expected = SessionInvalidException::class)
    fun forbiddenMeansSessionInvalid() {
        runBlocking {
            val port = fake(403, ByteArray(0), mutableListOf())
            DacpClient("127.0.0.1", port).playPause()
        }
    }
}
