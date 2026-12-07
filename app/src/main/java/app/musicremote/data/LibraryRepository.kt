package app.musicremote.data

import android.util.Log
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import app.musicremote.net.ConnState
import app.musicremote.net.ConnectionManager
import app.musicremote.net.LibraryInfo
import app.musicremote.protocol.Item
import app.musicremote.protocol.QueueEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Library cache. Lists always read from Room, so scrolling never waits on the network; a refresh
 * runs in the background after connecting when the cache is stale or belongs to another library.
 */
/** How the Songs list is ordered, like Music's Songs view. */
enum class SongSort(val label: String) { Title("Title"), Artist("Artist"), RecentlyAdded("Recently Added") }

class LibraryRepository(
    context: android.content.Context,
    db: LibraryDb,
    private val connection: ConnectionManager,
    private val scope: CoroutineScope,
) {
    private val dao = db.dao()
    private val refreshLock = Mutex()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing

    private val pagingConfig = PagingConfig(pageSize = 120, prefetchDistance = 240, enablePlaceholders = true, initialLoadSize = 240, jumpThreshold = 600)

    private val uiPrefs = context.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
    private val _songSort = MutableStateFlow(
        runCatching { SongSort.valueOf(uiPrefs.getString(KEY_SORT, null) ?: "") }.getOrDefault(SongSort.Title),
    )
    val songSort: StateFlow<SongSort> = _songSort

    fun setSongSort(s: SongSort) {
        _songSort.value = s
        uiPrefs.edit().putString(KEY_SORT, s.name).apply()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val tracks: Flow<PagingData<TrackEntity>> = _songSort.flatMapLatest { sort ->
        Pager(pagingConfig) {
            when (sort) {
                SongSort.Title -> dao.tracksByTitle()
                SongSort.Artist -> dao.tracksByArtist()
                SongSort.RecentlyAdded -> dao.tracksByDateAdded()
            }
        }.flow
    }
    val trackCount: Flow<Int> = dao.trackCount()
    val playlists: Flow<List<PlaylistEntity>> = dao.playlists()

    fun playlist(id: Int): Flow<PlaylistEntity?> = dao.playlistFlow(id)

    // ---- grouped views, sorted like Music (case-insensitive, ignoring a leading "The"/"A"/"An")
    private fun List<AlbumSummary>.albumsByName() = sortedWith(compareBy({ sortKey(it.name) }, { it.artist.orEmpty().lowercase() }))
    private fun List<GroupSummary>.groupsByName() = sortedBy { sortKey(it.name) }

    val albums: Flow<List<AlbumSummary>> = dao.albums().map { it.albumsByName() }
    val compilations: Flow<List<AlbumSummary>> = dao.albums().map { l -> l.filter { it.compilation }.albumsByName() }
    val artists: Flow<List<GroupSummary>> = dao.artists().map { it.groupsByName() }
    val genres: Flow<List<GroupSummary>> = dao.genres().map { it.groupsByName() }
    val composers: Flow<List<GroupSummary>> = dao.composers().map { it.groupsByName() }
    val musicVideos: Flow<List<TrackEntity>> = dao.musicVideos()

    /** An artist's albums, newest first (as Music's artist page lists them). */
    fun albumsByArtist(name: String): Flow<List<AlbumSummary>> =
        dao.albumsByArtist(name).map { l -> l.sortedWith(compareByDescending<AlbumSummary> { it.year }.thenBy { sortKey(it.name) }) }
    fun albumsByGenre(name: String): Flow<List<AlbumSummary>> = dao.albumsByGenre(name).map { it.albumsByName() }
    fun albumsByComposer(name: String): Flow<List<AlbumSummary>> = dao.albumsByComposer(name).map { it.albumsByName() }
    fun albumTracks(albumId: Long): Flow<List<TrackEntity>> = dao.albumTracks(albumId)
    fun playlistItems(id: Int): Flow<PagingData<PlaylistItemEntity>> = Pager(pagingConfig) { dao.playlistItemsPaged(id) }.flow

    /** Scrollbar label for each row of the Songs list in the current sort: a letter, or a month for Recently Added. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val songLabels: Flow<List<String?>> = _songSort.flatMapLatest { sort ->
        when (sort) {
            SongSort.Title -> dao.namesByTitle().map { l -> l.map { app.musicremote.ui.indexLetter(it) } }
            SongSort.Artist -> dao.artistsByPosition().map { l -> l.map { app.musicremote.ui.indexLetter(it) } }
            SongSort.RecentlyAdded -> dao.datesAdded().map { l -> l.map { app.musicremote.ui.monthLabel(it) } }
        }
    }

    /** Scrollbar letters for a playlist's songs, or null when the playlist isn't in name order. */
    fun playlistLabels(id: Int): Flow<List<String>?> = dao.playlistItemNames(id).map { names ->
        if (app.musicremote.ui.looksAlphabetical(names)) names.map { app.musicremote.ui.indexLetter(it) } else null
    }

    /** Every word must appear somewhere in name, artist or album. Runs entirely on the local cache. */
    fun search(query: String): Flow<List<TrackEntity>> {
        val words = normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return kotlinx.coroutines.flow.flowOf(emptyList())
        val longest = words.maxBy { it.length }
        return dao.search(longest).map { rows -> rows.filter { r -> words.all { it in r.searchText } }.take(300) }
    }

    init {
        scope.launch {
            connection.sessions.collect { lib -> refreshIfStale(lib) }
        }
    }

    private suspend fun refreshIfStale(lib: LibraryInfo) {
        val key = libraryKey(lib)
        val sameLibrary = dao.meta(META_LIBRARY) == key
        val last = dao.meta(META_REFRESHED)?.toLongOrNull() ?: 0
        if (!sameLibrary || System.currentTimeMillis() - last > STALE_MS) refresh(lib, force = !sameLibrary)
    }

    /** Re-download songs and playlists from Music. */
    fun refreshNow() {
        val lib = (connection.state.value as? ConnState.Connected)?.library ?: return
        scope.launch { refresh(lib, force = true) }
    }

    private suspend fun refresh(lib: LibraryInfo, force: Boolean) = refreshLock.withLock {
        val c = connection.client ?: return@withLock
        _refreshing.value = true
        try {
            val key = libraryKey(lib)
            if (dao.meta(META_LIBRARY) != key) dao.clearAll()
            val t0 = System.currentTimeMillis()
            // Display in the default order (what Music plays next); start songs by their name-order row.
            val items = c.containerItems(lib.db.id, lib.base.id).items
            val cueIndex = c.containerItems(lib.db.id, lib.base.id, songsByName = true).items
                .withIndex().associate { (i, it) -> it.containerItemId to i }
            dao.replaceTracks(items.mapIndexed { i, it -> it.toTrack(i, cueIndex[it.containerItemId] ?: -1) })
            val old = dao.playlistRefreshTimes().associate { it.id to it.itemsRefreshedAt }
            val all = c.containers(lib.db.id).filterNot { it.isBase || it.specialKind != 0 }
            val parents = all.mapTo(HashSet()) { it.parentId }
            val containers = all.mapIndexed { i, ct ->
                PlaylistEntity(ct.id, ct.persistentId, ct.name, ct.itemCount, ct.isSmart, ct.parentId, i, ct.id in parents, if (force) 0 else old[ct.id] ?: 0)
            }
            dao.replacePlaylists(containers)
            dao.putMeta(MetaEntity(META_LIBRARY, key))
            dao.putMeta(MetaEntity(META_REFRESHED, System.currentTimeMillis().toString()))
            Log.i(TAG, "library refreshed: ${items.size} songs, ${containers.size} playlists in ${System.currentTimeMillis() - t0} ms")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "library refresh failed: ${e.javaClass.simpleName}")
        } finally {
            _refreshing.value = false
        }
    }

    /** Cache a playlist's rows the first time it's opened, and when stale. */
    fun ensurePlaylistItems(id: Int, force: Boolean = false) {
        scope.launch {
            val p = dao.playlist(id) ?: return@launch
            val stale = System.currentTimeMillis() - p.itemsRefreshedAt > STALE_MS
            if (!force && !stale) return@launch
            val lib = (connection.state.value as? ConnState.Connected)?.library ?: return@launch
            val c = connection.client ?: return@launch
            runCatching {
                val items = c.containerItems(lib.db.id, id).items
                dao.replacePlaylistItems(id, items.mapIndexed { i, it -> it.toPlaylistItem(id, i) }, System.currentTimeMillis())
            }.onFailure { Log.w(TAG, "playlist load failed: ${it.javaClass.simpleName}") }
        }
    }

    // ------------------------------------------------------------- playback

    /** Plays the song with the rest of the library after it. A stale cache shows up as the wrong song,
     *  so then it plays just that song and refreshes. */
    fun playTrack(t: TrackEntity) {
        val lib = (connection.state.value as? ConnState.Connected)?.library ?: return connection.retryNow()
        connection.playLibrarySong(t.cueIndex, t.itemId, lib.db.persistentId, lib.base.persistentId, t.containerItemId) { refreshNow() }
    }

    /** Plays row [index] of an album with the rest of the album after it. */
    fun playAlbumTrack(t: TrackEntity, index: Int, shuffle: Boolean? = null) {
        val lib = (connection.state.value as? ConnState.Connected)?.library ?: return connection.retryNow()
        connection.playAlbum(t.albumId, index, t.itemId, lib.db.persistentId, lib.base.persistentId, t.containerItemId, shuffle)
    }

    /** Plays the song with the rest of the playlist after it. */
    fun playPlaylistItem(p: PlaylistEntity, item: PlaylistItemEntity) {
        val lib = (connection.state.value as? ConnState.Connected)?.library ?: return connection.retryNow()
        connection.playInContainer(lib.db.persistentId, p.persistentId, item.position, item.itemId, item.containerItemId) {
            ensurePlaylistItems(p.id, force = true)
        }
    }

    /** Plays a whole playlist or folder from the top, or shuffled. */
    fun playPlaylist(p: PlaylistEntity, shuffle: Boolean) {
        val lib = (connection.state.value as? ConnState.Connected)?.library ?: return connection.retryNow()
        connection.playWholeContainer(lib.db.persistentId, p.persistentId, p.itemCount, shuffle)
    }

    suspend fun upNext(): List<QueueEntry> = runCatching { connection.client?.queue(30) }.getOrNull().orEmpty()

    private fun libraryKey(lib: LibraryInfo) = lib.db.persistentId.toString(16)

    private fun Item.toTrack(position: Int, cueIndex: Int) = TrackEntity(
        containerItemId = containerItemId,
        itemId = itemId,
        name = name,
        artist = artist,
        album = album,
        durationMs = durationMs,
        position = position,
        cueIndex = cueIndex,
        dateAdded = dateAdded ?: 0,
        albumArtist = albumArtist ?: artist,
        albumId = albumId,
        genre = genre,
        composer = composer,
        compilation = compilation,
        trackNumber = trackNumber,
        discNumber = discNumber,
        mediaKind = mediaKind,
        year = year,
        sortKey = sortKey(name),
        searchText = normalize(listOfNotNull(name, artist, album).joinToString(" ")),
    )

    private fun Item.toPlaylistItem(playlistId: Int, position: Int) =
        PlaylistItemEntity(playlistId, position, containerItemId, itemId, name, artist, album, durationMs)

    companion object {
        private const val TAG = "Library"
        private const val KEY_SORT = "song_sort"
        private const val META_LIBRARY = "library"
        private const val META_REFRESHED = "refreshed_at"
        private const val STALE_MS = 6 * 60 * 60 * 1000L

        fun sortKey(name: String): String {
            val n = name.trim().lowercase()
            for (a in listOf("the ", "a ", "an ")) if (n.startsWith(a) && n.length > a.length) return n.substring(a.length)
            return n
        }

        /** Lowercase and strip accents so "beyonce" finds "Beyoncé". */
        fun normalize(s: String): String =
            java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "")
                .trim()
    }
}
