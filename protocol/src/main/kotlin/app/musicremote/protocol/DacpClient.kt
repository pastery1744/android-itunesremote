package app.musicremote.protocol

/**
 * DACP client for one Music library. All calls are suspending and safe to cancel.
 * Endpoint formats were verified against Music 1.6.6 on macOS 26.7.3 (see phase0/RESULTS.md).
 */
class DacpClient(
    val host: String,
    val port: Int,
    private val http: RawHttp = RawHttp(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val requestTimeoutMs: Int = 10_000,
    /** Long-poll read timeout. Music answers a blocked playstatusupdate when anything changes. */
    private val longPollTimeoutMs: Int = 5 * 60_000,
) {
    @Volatile var sessionId: Int? = null
        private set

    private val headers = mapOf(
        "Viewer-Only-Client" to "1",
        "Client-DAAP-Version" to "3.13",
        "Client-DACP-Version" to "2.0",
        "Accept" to "*/*",
    )

    private suspend fun raw(path: String, timeoutMs: Int = requestTimeoutMs, session: Boolean = true): RawHttp.Response {
        val sid = sessionId
        val full = if (session && sid != null) path + (if ('?' in path) "&" else "?") + "session-id=$sid" else path
        val r = http.get(host, port, full, headers, timeoutMs)
        if (r.code == 403 || r.code == 401) throw SessionInvalidException(r.code)
        if (r.code !in 200..299) throw DacpHttpException(r.code, path.substringBefore('?'))
        return r
    }

    private suspend fun dmap(path: String, timeoutMs: Int = requestTimeoutMs): DmapNode =
        Dmap.decodeRoot(raw(path, timeoutMs).body)

    // ---------------------------------------------------------------- session

    suspend fun serverInfo(): ServerInfo = ServerInfo.parse(Dmap.decodeRoot(raw("/server-info", session = false).body))

    suspend fun login(guidHex: String): Int {
        val root = Dmap.decodeRoot(raw("/login?pairing-guid=0x$guidHex", session = false).body)
        val id = root.num("mlid")?.toInt() ?: throw DmapException("login reply without mlid")
        sessionId = id
        return id
    }

    suspend fun logout() {
        runCatching { raw("/logout", timeoutMs = 2000) }
        sessionId = null
    }

    // ---------------------------------------------------------------- status

    /** Immediate status when [revision] is 1; otherwise blocks until Music's revision moves past it. */
    suspend fun playStatus(revision: Int = 1): PlayStatus {
        val timeout = if (revision <= 1) requestTimeoutMs else longPollTimeoutMs
        val root = dmap("/ctrl-int/1/playstatusupdate?revision-number=$revision", timeout)
        return PlayStatus.parse(root, clock())
    }

    suspend fun volume(): Int = dmap("/ctrl-int/1/getproperty?properties=dmcp.volume").find("cmvo")?.int() ?: 0

    // ---------------------------------------------------------------- transport

    suspend fun playPause() { raw("/ctrl-int/1/playpause") }
    suspend fun pause() { raw("/ctrl-int/1/pause") }
    suspend fun next() { raw("/ctrl-int/1/nextitem") }
    suspend fun previous() { raw("/ctrl-int/1/previtem") }

    suspend fun setVolume(percent: Int) { raw("/ctrl-int/1/setproperty?dmcp.volume=${percent.coerceIn(0, 100)}") }
    suspend fun seek(positionMs: Long) { raw("/ctrl-int/1/setproperty?dacp.playingtime=${positionMs.coerceAtLeast(0)}") }

    /** Music applies shuffle/repeat when playing from a library playlist; it ignores them for some
     *  Apple Music contexts (observed with an Apple-curated playlist). Read status back to confirm. */
    suspend fun setShuffle(on: Boolean) { raw("/ctrl-int/1/setproperty?dacp.shufflestate=${if (on) 1 else 0}") }
    suspend fun setRepeat(mode: RepeatMode) { raw("/ctrl-int/1/setproperty?dacp.repeatstate=${mode.wire}") }

    // ---------------------------------------------------------------- library

    suspend fun databases(): List<Database> = dmap("/databases").findAll("mlit").map {
        Database(
            id = it.num("miid")!!.toInt(),
            persistentId = it.num("mper") ?: 0,
            name = it.str("minm").orEmpty(),
            itemCount = it.num("mimc")?.toInt() ?: 0,
            containerCount = it.num("mctc")?.toInt() ?: 0,
        )
    }

    suspend fun containers(dbId: Int): List<Container> = dmap(
        "/databases/$dbId/containers?meta=dmap.itemname,dmap.itemcount,dmap.itemid,dmap.persistentid," +
            "daap.baseplaylist,com.apple.itunes.special-playlist,com.apple.itunes.smart-playlist," +
            "dmap.parentcontainerid",
        timeoutMs = 30_000,
    ).findAll("mlit").map {
        Container(
            id = it.num("miid")!!.toInt(),
            persistentId = it.num("mper") ?: 0,
            name = it.str("minm").orEmpty(),
            itemCount = it.num("mimc")?.toInt() ?: 0,
            isBase = (it.num("abpl") ?: 0L) != 0L,
            isSmart = (it.num("aeSP") ?: 0L) != 0L,
            specialKind = it.num("aePS")?.toInt() ?: 0,
            parentId = it.num("mpco")?.toInt() ?: 0,
        )
    }

    /**
     * Items of a container. [range] is an inclusive row range (DAAP `index=a-b`); null fetches all.
     * [songsByName] returns the songs in exactly the order [playLibrarySong] indexes (Music's own
     * name order); use it for the base container.
     */
    suspend fun containerItems(dbId: Int, containerId: Int, range: IntRange? = null, songsByName: Boolean = false): ItemPage {
        val index = range?.let { "&index=${it.first}-${it.last}" }.orEmpty()
        val order = if (songsByName) "&sort=name&query=$SONGS_QUERY" else ""
        val root = dmap(
            "/databases/$dbId/containers/$containerId/items?meta=dmap.itemname,dmap.itemid,dmap.persistentid," +
                "daap.songartist,daap.songalbum,daap.songtime,dmap.containeritemid,daap.songdateadded," +
                "daap.songalbumartist,daap.songalbumid,daap.songgenre,daap.songcomposer,daap.songcompilation," +
                "daap.songtracknumber,daap.songdiscnumber,com.apple.itunes.mediakind,daap.songyear&type=music$order$index",
            timeoutMs = 60_000,
        )
        val items = root.findAll("mlit").map {
            Item(
                itemId = it.num("miid")!!.toInt(),
                persistentId = it.num("mper") ?: 0,
                containerItemId = it.num("mcti")?.toInt() ?: 0,
                name = it.str("minm").orEmpty(),
                artist = it.str("asar"),
                album = it.str("asal"),
                durationMs = it.num("astm"),
                dateAdded = it.num("asda"),
                albumArtist = it.str("asaa")?.takeIf { s -> s.isNotBlank() },
                albumId = it.num("asai") ?: 0,
                genre = it.str("asgn")?.takeIf { s -> s.isNotBlank() },
                composer = it.str("ascp")?.takeIf { s -> s.isNotBlank() },
                compilation = (it.num("asco") ?: 0L) != 0L,
                trackNumber = it.num("astn")?.toInt() ?: 0,
                discNumber = it.num("asdn")?.toInt() ?: 0,
                mediaKind = it.num("aeMK")?.toInt() ?: 1,
                year = it.num("asyr")?.toInt() ?: 0,
            )
        }
        return ItemPage(total = root.num("mtco")?.toInt() ?: items.size, items = items)
    }

    /** Track artwork as PNG/JPEG bytes, or null if Music has none. (`nowplayingartwork` returns 404 on
     *  Music 1.6.6, so artwork is fetched per item.) */
    suspend fun artwork(dbId: Int, itemId: Int, sizePx: Int): ByteArray? = try {
        raw("/databases/$dbId/items/$itemId/extra_data/artwork?mw=$sizePx&mh=$sizePx").body.takeIf { it.isNotEmpty() }
    } catch (e: DacpHttpException) {
        if (e.code == 404 || e.code == 400) null else throw e
    }

    // ---------------------------------------------------------------- playback

    /**
     * Start library song [index] (its row in `containerItems(base, songsByName = true)`). Music then
     * continues in the library's default order (`containerItems(base)`), not name order. Clears Up Next.
     */
    suspend fun playLibrarySong(index: Int) {
        raw("/ctrl-int/1/cue?command=clear")
        raw("/ctrl-int/1/cue?command=play&query=$SONGS_QUERY&index=$index&sort=name")
    }

    /**
     * Start row [index] of one album, rows ordered as `sort=album` orders them (disc, then track).
     * The rest of the album follows in order; Music 1.6.6 then carries on into the next albums.
     */
    suspend fun playAlbum(albumId: Long, index: Int) {
        raw("/ctrl-int/1/cue?command=clear")
        raw("/ctrl-int/1/cue?command=play&query='daap.songalbumid:${albumId.toULong()}'&index=$index&sort=album")
    }

    /** Play a container from its first row with the whole container queued. */
    suspend fun playContainer(dbPersistentId: Long, containerPersistentId: Long) {
        raw(
            "/ctrl-int/1/playspec?database-spec='dmap.persistentid:0x${dbPersistentId.toULong().toString(16)}'" +
                "&container-spec='dmap.persistentid:0x${containerPersistentId.toULong().toString(16)}'",
        )
    }

    /**
     * Jump [offset] rows ahead in the current queue, keeping the rest queued. Music 1.6.6 only honours
     * offsets inside its loaded window (under ~100) and ignores larger ones.
     */
    suspend fun jumpAhead(offset: Int) {
        raw("/ctrl-int/1/playqueue-edit?command=playnow&index=$offset")
    }

    /**
     * Play one row of a container. On Music 1.6.6 this queues only that song (nothing plays after it),
     * so it is just the fallback when index-based play lands on the wrong song.
     */
    suspend fun playSpec(dbPersistentId: Long, containerPersistentId: Long, containerItemId: Int) {
        raw(
            "/ctrl-int/1/playspec?database-spec='dmap.persistentid:0x${dbPersistentId.toULong().toString(16)}'" +
                "&container-spec='dmap.persistentid:0x${containerPersistentId.toULong().toString(16)}'" +
                "&container-item-spec='dmap.containeritemid:0x${containerItemId.toString(16)}'",
        )
    }

    /** Music's Up Next view. Read-only: adding to the queue is not accepted by Music 1.6.6. */
    suspend fun queue(span: Int = 50): List<QueueEntry> {
        val root = dmap("/ctrl-int/1/playqueue-contents?span=$span")
        val mlcl = root["mlcl"] ?: return emptyList()
        val sections = mlcl["ceQS"]?.all("mlit").orEmpty().map { s ->
            val k = s.num("ceQk")?.toInt() ?: 0
            val name = String(byteArrayOf((k ushr 24).toByte(), (k ushr 16).toByte(), (k ushr 8).toByte(), k.toByte()), Charsets.ISO_8859_1)
            Triple(name, s.num("ceQi")?.toInt() ?: 0, s.num("ceQm")?.toInt() ?: 0)
        }
        fun sectionFor(i: Int) = sections.firstOrNull { (n, start, count) -> n != "hist" && i >= start && i < start + count }?.first ?: "next"
        return mlcl.all("mlit").mapNotNull { e ->
            val texts = e.all("ceQP").map { it.string() }
            val idx = e.num("ceQI")?.toInt() ?: return@mapNotNull null
            QueueEntry(idx, texts.getOrNull(0).orEmpty(), texts.getOrNull(1), sectionFor(idx))
        }
    }

    companion object {
        /** Music and music-video songs, the set `cue?command=play` indexes into. */
        const val SONGS_QUERY = "('com.apple.itunes.mediakind:1','com.apple.itunes.mediakind:32')"
        /** Largest jump Music honours in one step (its loaded queue window is ~100). */
        const val MAX_JUMP = 99
    }
}
