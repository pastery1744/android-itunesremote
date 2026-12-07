package app.musicremote.data

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** One row of the library ("Songs"), keyed by its row id in Music's base playlist. */
@Entity(
    tableName = "tracks",
    indices = [Index("position"), Index("cueIndex"), Index("dateAdded"), Index("itemId"), Index("albumId"), Index("albumArtist"), Index("genre"), Index("composer")],
)
data class TrackEntity(
    @PrimaryKey val containerItemId: Int,
    val itemId: Int,
    val name: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    /** Row in the library's default order: Music's Songs order, which is also what plays after this song. */
    val position: Int,
    /** Row in Music's name order: the index `cue?command=play` takes to start this song. -1 if absent. */
    val cueIndex: Int,
    /** Date added, Unix seconds; 0 if unknown. */
    val dateAdded: Long,
    /** Album artist, else artist: who Music files the album under. */
    val albumArtist: String?,
    /** Music's album id (unsigned 64-bit bit pattern); groups the Albums view. */
    val albumId: Long,
    val genre: String?,
    val composer: String?,
    val compilation: Boolean,
    val trackNumber: Int,
    val discNumber: Int,
    /** 1 = music, 32 = music video. */
    val mediaKind: Int,
    val year: Int,
    /** Lowercased name without a leading article (unused for ordering; Music's order is [position]). */
    val sortKey: String,
    /** Lowercased "name artist album" for search. */
    val searchText: String,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val id: Int,
    val persistentId: Long,
    val name: String,
    val itemCount: Int,
    val isSmart: Boolean,
    /** Containing folder's id, or 0 at the top level. */
    val parentId: Int,
    val position: Int,
    /** A playlist folder: other playlists name it as their parent. Its songs are all of theirs. */
    val isFolder: Boolean,
    /** When this playlist's items were last cached; 0 = never. */
    val itemsRefreshedAt: Long = 0,
)

@Entity(tableName = "playlist_items", primaryKeys = ["playlistId", "position"])
data class PlaylistItemEntity(
    val playlistId: Int,
    val position: Int,
    val containerItemId: Int,
    val itemId: Int,
    val name: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
)

/** One album in the Albums, Artist, Genre, Composer and Compilations views. */
data class AlbumSummary(
    val albumId: Long,
    val name: String,
    val artist: String?,
    val compilation: Boolean,
    val year: Int,
    val songs: Int,
    /** A song on the album, for artwork. */
    val artItemId: Int,
)

/** A row of the Artists, Genres or Composers lists. */
data class GroupSummary(val name: String, val albums: Int, val songs: Int, val artItemId: Int)

/** Small key/value table for library identity and refresh times. */
@Entity(tableName = "meta")
data class MetaEntity(@PrimaryKey val key: String, val value: String)

@Dao
interface LibraryDao {
    /** Music's Songs order (artist, then album); what plays after a tapped song. */
    @Query("SELECT * FROM tracks ORDER BY position")
    fun tracksByArtist(): PagingSource<Int, TrackEntity>

    /** Music's name order (ignores "The"). Rows Music doesn't index go last. */
    @Query("SELECT * FROM tracks ORDER BY cueIndex < 0, cueIndex, position")
    fun tracksByTitle(): PagingSource<Int, TrackEntity>

    @Query("SELECT * FROM tracks ORDER BY dateAdded DESC, position")
    fun tracksByDateAdded(): PagingSource<Int, TrackEntity>

    // ---- grouped views. Album name/artist come from one row per album (SQLite picks the MIN row's values).
    @Query(
        "SELECT albumId, album AS name, CASE WHEN MAX(compilation) THEN NULL ELSE albumArtist END AS artist, " +
            "MAX(compilation) AS compilation, MAX(year) AS year, COUNT(*) AS songs, MIN(itemId) AS artItemId " +
            "FROM tracks WHERE albumId != 0 AND mediaKind != 32 GROUP BY albumId",
    )
    fun albums(): Flow<List<AlbumSummary>>

    @Query(
        "SELECT albumId, album AS name, albumArtist AS artist, MAX(compilation) AS compilation, MAX(year) AS year, " +
            "COUNT(*) AS songs, MIN(itemId) AS artItemId FROM tracks " +
            "WHERE albumId != 0 AND albumArtist = :artist AND compilation = 0 GROUP BY albumId",
    )
    fun albumsByArtist(artist: String): Flow<List<AlbumSummary>>

    @Query(
        "SELECT albumId, album AS name, CASE WHEN MAX(compilation) THEN NULL ELSE albumArtist END AS artist, " +
            "MAX(compilation) AS compilation, MAX(year) AS year, COUNT(*) AS songs, MIN(itemId) AS artItemId " +
            "FROM tracks WHERE albumId != 0 AND genre = :genre GROUP BY albumId",
    )
    fun albumsByGenre(genre: String): Flow<List<AlbumSummary>>

    @Query(
        "SELECT albumId, album AS name, CASE WHEN MAX(compilation) THEN NULL ELSE albumArtist END AS artist, " +
            "MAX(compilation) AS compilation, MAX(year) AS year, COUNT(*) AS songs, MIN(itemId) AS artItemId " +
            "FROM tracks WHERE albumId != 0 AND composer = :composer GROUP BY albumId",
    )
    fun albumsByComposer(composer: String): Flow<List<AlbumSummary>>

    @Query(
        "SELECT albumArtist AS name, COUNT(DISTINCT albumId) AS albums, COUNT(*) AS songs, MIN(itemId) AS artItemId " +
            "FROM tracks WHERE albumArtist IS NOT NULL AND compilation = 0 AND mediaKind != 32 GROUP BY albumArtist",
    )
    fun artists(): Flow<List<GroupSummary>>

    @Query(
        "SELECT genre AS name, COUNT(DISTINCT albumId) AS albums, COUNT(*) AS songs, MIN(itemId) AS artItemId " +
            "FROM tracks WHERE genre IS NOT NULL GROUP BY genre",
    )
    fun genres(): Flow<List<GroupSummary>>

    @Query(
        "SELECT composer AS name, COUNT(DISTINCT albumId) AS albums, COUNT(*) AS songs, MIN(itemId) AS artItemId " +
            "FROM tracks WHERE composer IS NOT NULL GROUP BY composer",
    )
    fun composers(): Flow<List<GroupSummary>>

    /** An album's songs in the order `cue … sort=album` indexes them. */
    @Query("SELECT * FROM tracks WHERE albumId = :albumId ORDER BY discNumber, trackNumber, name")
    fun albumTracks(albumId: Long): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE mediaKind = 32 ORDER BY cueIndex < 0, cueIndex, position")
    fun musicVideos(): Flow<List<TrackEntity>>

    @Query("SELECT COUNT(*) FROM tracks")
    fun trackCount(): Flow<Int>

    /** Rows whose name/artist/album text contains [q]. */
    @Query("SELECT * FROM tracks WHERE searchText LIKE '%' || :q || '%' ORDER BY position LIMIT 3000")
    fun search(q: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM playlists ORDER BY position")
    fun playlists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun playlist(id: Int): PlaylistEntity?

    @Query("SELECT * FROM playlists WHERE id = :id")
    fun playlistFlow(id: Int): Flow<PlaylistEntity?>

    // Just the column each Songs sort is grouped by, in that sort's order, for the scrollbar's letters.
    @Query("SELECT name FROM tracks ORDER BY cueIndex < 0, cueIndex, position")
    fun namesByTitle(): Flow<List<String>>

    @Query("SELECT artist FROM tracks ORDER BY position")
    fun artistsByPosition(): Flow<List<String?>>

    @Query("SELECT dateAdded FROM tracks ORDER BY dateAdded DESC, position")
    fun datesAdded(): Flow<List<Long>>

    @Query("SELECT name FROM playlist_items WHERE playlistId = :id ORDER BY position")
    fun playlistItemNames(id: Int): Flow<List<String>>

    @Query("SELECT * FROM playlist_items WHERE playlistId = :id ORDER BY position")
    fun playlistItemsPaged(id: Int): PagingSource<Int, PlaylistItemEntity>

    @Query("SELECT value FROM meta WHERE `key` = :key")
    suspend fun meta(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMeta(m: MetaEntity)

    @Query("DELETE FROM tracks") suspend fun clearTracks()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertTracks(t: List<TrackEntity>)

    @Transaction
    suspend fun replaceTracks(t: List<TrackEntity>) {
        clearTracks()
        t.chunked(1000).forEach { insertTracks(it) }
    }

    @Query("SELECT id, itemsRefreshedAt FROM playlists") suspend fun playlistRefreshTimes(): List<PlaylistRefresh>
    @Query("DELETE FROM playlists") suspend fun clearPlaylists()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertPlaylists(p: List<PlaylistEntity>)

    @Transaction
    suspend fun replacePlaylists(p: List<PlaylistEntity>) {
        clearPlaylists()
        insertPlaylists(p)
        deleteOrphanItems()
    }

    @Query("DELETE FROM playlist_items WHERE playlistId NOT IN (SELECT id FROM playlists)") suspend fun deleteOrphanItems()
    @Query("DELETE FROM playlist_items WHERE playlistId = :id") suspend fun clearPlaylistItems(id: Int)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertPlaylistItems(i: List<PlaylistItemEntity>)
    @Query("UPDATE playlists SET itemsRefreshedAt = :t WHERE id = :id") suspend fun markPlaylistRefreshed(id: Int, t: Long)

    @Transaction
    suspend fun replacePlaylistItems(id: Int, items: List<PlaylistItemEntity>, now: Long) {
        clearPlaylistItems(id)
        items.chunked(1000).forEach { insertPlaylistItems(it) }
        markPlaylistRefreshed(id, now)
    }

    @Transaction
    suspend fun clearAll() {
        clearTracks(); clearPlaylists(); deleteOrphanItems(); clearMeta()
    }

    @Query("DELETE FROM meta") suspend fun clearMeta()
}

data class PlaylistRefresh(val id: Int, val itemsRefreshedAt: Long)

@Database(
    entities = [TrackEntity::class, PlaylistEntity::class, PlaylistItemEntity::class, MetaEntity::class],
    version = 5,
    exportSchema = false,
)
abstract class LibraryDb : RoomDatabase() {
    abstract fun dao(): LibraryDao

    companion object {
        fun create(context: Context): LibraryDb =
            Room.databaseBuilder(context, LibraryDb::class.java, "library.db")
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
