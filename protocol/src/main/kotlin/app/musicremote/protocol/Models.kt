package app.musicremote.protocol

enum class PlayState { STOPPED, PAUSED, PLAYING, UNKNOWN }

enum class RepeatMode(val wire: Int) { OFF(0), ONE(1), ALL(2) }

data class PlayStatus(
    val revision: Int,
    val state: PlayState,
    val shuffle: Boolean,
    val repeat: RepeatMode,
    val title: String?,
    val artist: String?,
    val album: String?,
    val genre: String?,
    val databaseId: Int,
    /** Unreliable on Music 1.6.6: often 0 even when playing from a playlist. */
    val containerId: Int,
    val containerItemId: Int,
    /** Library item id of the current track, or 0 when Music does not expose one. */
    val itemId: Int,
    val remainingMs: Long?,
    val totalMs: Long?,
    /** When this status was received, in ms on the caller's clock (the app passes SystemClock.elapsedRealtime, which counts deep sleep). */
    val receivedAtMs: Long,
) {
    val positionMs: Long?
        get() = if (totalMs != null && remainingMs != null) (totalMs - remainingMs).coerceAtLeast(0) else null

    val hasTrack: Boolean get() = title != null || itemId != 0

    companion object {
        fun parse(root: DmapNode, nowMs: Long): PlayStatus {
            val canp = root["canp"]?.raw
            fun canpInt(i: Int): Int = if (canp != null && canp.size == 16)
                ((canp[i * 4].toInt() and 0xff) shl 24) or ((canp[i * 4 + 1].toInt() and 0xff) shl 16) or
                    ((canp[i * 4 + 2].toInt() and 0xff) shl 8) or (canp[i * 4 + 3].toInt() and 0xff)
            else 0
            return PlayStatus(
                revision = root.num("cmsr")?.toInt() ?: 1,
                state = when (root.num("caps")?.toInt()) {
                    2 -> PlayState.STOPPED
                    3 -> PlayState.PAUSED
                    4 -> PlayState.PLAYING
                    else -> PlayState.UNKNOWN
                },
                shuffle = (root.num("cash") ?: 0L) != 0L,
                repeat = when (root.num("carp")?.toInt()) {
                    1 -> RepeatMode.ONE
                    2 -> RepeatMode.ALL
                    else -> RepeatMode.OFF
                },
                title = root.str("cann"),
                artist = root.str("cana"),
                album = root.str("canl"),
                genre = root.str("cang"),
                databaseId = canpInt(0),
                containerId = canpInt(1),
                containerItemId = canpInt(2),
                itemId = canpInt(3),
                remainingMs = root.num("cant"),
                totalMs = root.num("cast"),
                receivedAtMs = nowMs,
            )
        }
    }
}

data class ServerInfo(
    val name: String?,
    /** Seconds; Music 1.6.6 reports 1800. */
    val sessionTimeoutSec: Int?,
    /** 48-bit values that look like the computer's interface MAC addresses (usable for Wake-on-LAN). */
    val macAddresses: List<Long>,
) {
    companion object {
        fun parse(root: DmapNode) = ServerInfo(
            name = root.str("minm"),
            sessionTimeoutSec = root.num("mstm")?.toInt(),
            macAddresses = root["msml"]?.all("msma")?.map { it.long() }.orEmpty(),
        )
    }
}

data class Database(val id: Int, val persistentId: Long, val name: String, val itemCount: Int, val containerCount: Int)

data class Container(
    val id: Int,
    val persistentId: Long,
    val name: String,
    val itemCount: Int,
    val isBase: Boolean,
    val isSmart: Boolean,
    val specialKind: Int,
    val parentId: Int,
)

data class Item(
    val itemId: Int,
    val persistentId: Long,
    val containerItemId: Int,
    val name: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    /** Date added to the library, Unix seconds (`asda`). */
    val dateAdded: Long? = null,
    val albumArtist: String? = null,
    /** Music's album id (`asai`); unsigned 64-bit, stored as its bit pattern. 0 if unknown. */
    val albumId: Long = 0,
    val genre: String? = null,
    val composer: String? = null,
    val compilation: Boolean = false,
    val trackNumber: Int = 0,
    val discNumber: Int = 0,
    /** `aeMK`: 1 = music, 32 = music video. */
    val mediaKind: Int = 1,
    val year: Int = 0,
)

data class ItemPage(val total: Int, val items: List<Item>)

/** An entry in Music's Up Next view (`playqueue-contents`). */
data class QueueEntry(val index: Int, val title: String, val subtitle: String?, val section: String)

class DacpHttpException(val code: Int, path: String) : java.io.IOException("HTTP $code for $path")

/** Music no longer accepts this session (expired, or the remote was forgotten). */
class SessionInvalidException(code: Int) : java.io.IOException("session rejected (HTTP $code)")
