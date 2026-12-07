package app.musicremote.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Read-only check against a real Music library. Skipped unless DACP_LIVE=host:port and DACP_GUID are
 * set. Changes nothing on the computer.
 */
class LiveTest {
    @Test fun readOnlyTour() = runBlocking {
        val target = System.getenv("DACP_LIVE"); val guid = System.getenv("DACP_GUID")
        assumeTrue(target != null && guid != null)
        val (host, port) = target!!.split(':')
        val c = DacpClient(host, port.toInt())
        val info = c.serverInfo()
        println("server: ${info.name} timeout=${info.sessionTimeoutSec}s macs=${info.macAddresses.size}")
        c.login(guid!!)
        val st = c.playStatus()
        println("status: ${st.state} '${st.title}' item=${st.itemId} pos=${st.positionMs}/${st.totalMs}")
        println("volume: ${c.volume()}")
        val db = c.databases().first()
        println("db: ${db.name} items=${db.itemCount} containers=${db.containerCount}")
        val cs = c.containers(db.id)
        val base = cs.first { it.isBase }
        val t0 = System.nanoTime()
        val all = c.containerItems(db.id, base.id)
        println("library: ${all.items.size}/${all.total} rows in ${(System.nanoTime() - t0) / 1_000_000} ms")
        val page = c.containerItems(db.id, base.id, 0..99)
        println("paged 0..99: ${page.items.size} rows, total=${page.total}")
        val art = c.artwork(db.id, all.items[100].itemId, 300)
        println("artwork: ${art?.size} bytes")
        println("queue: ${c.queue(5).map { "${it.section}:${it.title}" }}")
        c.logout()
    }
}
