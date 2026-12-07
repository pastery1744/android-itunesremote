package app.musicremote.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import app.musicremote.net.ConnState
import app.musicremote.net.ConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Artwork by library item id: memory LRU, then a disk cache, then Music. Music 1.6.6 has no working
 * now-playing artwork endpoint, so the current track's art comes from its item id.
 */
class ArtworkRepository(
    context: Context,
    private val connection: ConnectionManager,
    scope: CoroutineScope,
) {
    data class NowPlayingArt(val itemId: Int, val bytes: ByteArray, val bitmap: Bitmap)

    private val dir = File(context.cacheDir, "artwork").apply { mkdirs() }
    private val memory = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val fetchPermits = Semaphore(3)

    private val _nowPlaying = MutableStateFlow<NowPlayingArt?>(null)
    val nowPlaying: StateFlow<NowPlayingArt?> = _nowPlaying

    init {
        scope.launch {
            // Key on connection too: the first status can arrive just before the state flips to Connected.
            kotlinx.coroutines.flow.combine(
                connection.status.map { it?.itemId ?: 0 },
                connection.state.map { it is ConnState.Connected },
            ) { id, connected -> if (connected) id else 0 }.distinctUntilChanged().collect { itemId ->
                if (itemId == 0) { _nowPlaying.value = null; return@collect }
                val bytes = bytes(itemId, NOW_PLAYING_PX)
                val bmp = bytes?.let { decode(it, NOW_PLAYING_PX) }
                // Ignore if the track changed while loading.
                if (connection.status.value?.itemId == itemId) {
                    _nowPlaying.value = if (bytes != null && bmp != null) NowPlayingArt(itemId, bytes, bmp) else null
                }
            }
        }
        scope.launch(Dispatchers.IO) { trimDisk() }
    }

    /** Thumbnail for list rows. Null if none or offline and not cached. */
    suspend fun thumbnail(itemId: Int, px: Int = THUMB_PX): Bitmap? {
        val key = "$itemId@$px"
        memory.get(key)?.let { return it }
        val bytes = bytes(itemId, px) ?: return null
        return decode(bytes, px)?.also { memory.put(key, it) }
    }

    private suspend fun bytes(itemId: Int, px: Int): ByteArray? = withContext(Dispatchers.IO) {
        val f = File(dir, "${itemId}_$px")
        if (f.exists()) return@withContext f.readBytes().takeIf { it.isNotEmpty() }
        if (f.parentFile != null && File(dir, "${itemId}_${px}.none").exists()) return@withContext null
        val lib = (connection.state.value as? ConnState.Connected)?.library ?: return@withContext null
        val c = connection.client ?: return@withContext null
        val data = fetchPermits.withPermit { runCatching { c.artwork(lib.db.id, itemId, px) }.getOrElse { return@withContext null } }
        if (data == null) File(dir, "${itemId}_${px}.none").createNewFile() else f.writeBytes(data)
        data
    }

    private fun decode(bytes: ByteArray, px: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        while (opts.outWidth / (sample * 2) >= px && opts.outHeight / (sample * 2) >= px) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** Keep the disk cache under ~150 MB, oldest first. */
    private fun trimDisk() {
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total < 150L * 1024 * 1024) break
            total -= f.length(); f.delete()
        }
    }

    companion object {
        const val NOW_PLAYING_PX = 600
        const val THUMB_PX = 120
    }
}
