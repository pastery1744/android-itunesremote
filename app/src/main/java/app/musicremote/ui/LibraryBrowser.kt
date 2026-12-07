package app.musicremote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MusicVideo
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musicremote.RemoteApp
import app.musicremote.data.AlbumSummary
import app.musicremote.data.GroupSummary
import app.musicremote.data.TrackEntity

/**
 * A place in the Library tab. Encoded as "kind" or "kind:arg" so the back stack survives
 * configuration changes (rotation) via rememberSaveable.
 */
sealed class LibRoute(val key: String) {
    data object Home : LibRoute("home")
    data object Playlists : LibRoute("playlists")
    data class Playlist(val id: Int) : LibRoute("playlist:$id")
    data object Artists : LibRoute("artists")
    data class Artist(val name: String) : LibRoute("artist:$name")
    data object Albums : LibRoute("albums")
    data class Album(val id: Long) : LibRoute("album:$id")
    data object Songs : LibRoute("songs")
    data object Videos : LibRoute("videos")
    data object Genres : LibRoute("genres")
    data class Genre(val name: String) : LibRoute("genre:$name")
    data object Compilations : LibRoute("compilations")
    data object Composers : LibRoute("composers")
    data class Composer(val name: String) : LibRoute("composer:$name")

    companion object {
        fun decode(s: String): LibRoute {
            val kind = s.substringBefore(':')
            val arg = s.substringAfter(':', "")
            return when (kind) {
                "playlists" -> Playlists
                "playlist" -> arg.toIntOrNull()?.let { Playlist(it) } ?: Playlists
                "artists" -> Artists
                "artist" -> Artist(arg)
                "albums" -> Albums
                "album" -> arg.toLongOrNull()?.let { Album(it) } ?: Albums
                "songs" -> Songs
                "videos" -> Videos
                "genres" -> Genres
                "genre" -> Genre(arg)
                "compilations" -> Compilations
                "composers" -> Composers
                "composer" -> Composer(arg)
                else -> Home
            }
        }
    }
}

private data class Category(val label: String, val icon: ImageVector, val route: LibRoute)

private val categories = listOf(
    Category("Playlists", Icons.AutoMirrored.Filled.QueueMusic, LibRoute.Playlists),
    Category("Artists", Icons.Filled.Mic, LibRoute.Artists),
    Category("Albums", Icons.Filled.Album, LibRoute.Albums),
    Category("Songs", Icons.Filled.MusicNote, LibRoute.Songs),
    Category("Music Videos", Icons.Filled.MusicVideo, LibRoute.Videos),
    Category("Genres", Icons.Filled.Category, LibRoute.Genres),
    Category("Compilations", Icons.Filled.Groups, LibRoute.Compilations),
    Category("Composers", Icons.Filled.Piano, LibRoute.Composers),
)

/** The Library tab: Music's category list and everything under it. */
@Composable
fun LibraryBrowser(route: LibRoute, open: (LibRoute) -> Unit, back: () -> Unit) {
    when (route) {
        LibRoute.Home -> LibraryHome(open)
        LibRoute.Playlists -> Titled("Playlists", back) { PlaylistsScreen(onOpen = { open(LibRoute.Playlist(it)) }) }
        is LibRoute.Playlist -> PlaylistDetailScreen(route.id, onBack = back, onOpen = { open(LibRoute.Playlist(it)) })
        LibRoute.Songs -> Titled("Songs", back) { SongsScreen() }
        LibRoute.Artists -> GroupListScreen("Artists", RemoteApp.graph.library.artists, back) { open(LibRoute.Artist(it)) }
        LibRoute.Genres -> GroupListScreen("Genres", RemoteApp.graph.library.genres, back) { open(LibRoute.Genre(it)) }
        LibRoute.Composers -> GroupListScreen("Composers", RemoteApp.graph.library.composers, back) { open(LibRoute.Composer(it)) }
        is LibRoute.Artist -> AlbumGridScreen(route.name, remember(route) { RemoteApp.graph.library.albumsByArtist(route.name) }, back, showArtist = false) { open(LibRoute.Album(it)) }
        is LibRoute.Genre -> AlbumGridScreen(route.name, remember(route) { RemoteApp.graph.library.albumsByGenre(route.name) }, back) { open(LibRoute.Album(it)) }
        is LibRoute.Composer -> AlbumGridScreen(route.name, remember(route) { RemoteApp.graph.library.albumsByComposer(route.name) }, back) { open(LibRoute.Album(it)) }
        LibRoute.Albums -> AlbumGridScreen("Albums", RemoteApp.graph.library.albums, back) { open(LibRoute.Album(it)) }
        LibRoute.Compilations -> AlbumGridScreen("Compilations", RemoteApp.graph.library.compilations, back) { open(LibRoute.Album(it)) }
        is LibRoute.Album -> AlbumScreen(route.id, back) { open(LibRoute.Artist(it)) }
        LibRoute.Videos -> VideosScreen(back)
    }
}

@Composable
private fun LibraryHome(open: (LibRoute) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item { Text("Library", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 8.dp)) }
        items(categories, key = { it.label }) { c ->
            ListItem(
                headlineContent = { Text(c.label, style = MaterialTheme.typography.titleMedium) },
                leadingContent = { Icon(c.icon, null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                modifier = Modifier.clickable { open(c.route) },
            )
            HorizontalDivider(Modifier.padding(start = 56.dp))
        }
    }
}

@Composable
private fun Header(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Titled(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Header(title, onBack)
        content()
    }
}

/** Artists, Genres or Composers. */
@Composable
private fun GroupListScreen(title: String, source: kotlinx.coroutines.flow.Flow<List<GroupSummary>>, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val list by source.collectAsState(initial = null)
    Titled(title, onBack) {
        val l = list ?: return@Titled
        if (l.isEmpty()) { EmptyState("Nothing here yet."); return@Titled }
        val listState = rememberLazyListState()
        Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            items(l, key = { it.name }) { g ->
                Row(
                    Modifier.fillMaxWidth().height(64.dp).clickable { onOpen(g.name) }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Thumbnail(g.artItemId)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(g.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${albums(g.albums)} · ${songs(g.songs)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        FastScroller(listState, label = { i -> l.getOrNull(i)?.let { indexLetter(it.name) } })
        }
    }
}

/** A grid of album covers. */
@Composable
private fun AlbumGridScreen(
    title: String,
    source: kotlinx.coroutines.flow.Flow<List<AlbumSummary>>,
    onBack: () -> Unit,
    showArtist: Boolean = true,
    onOpen: (Long) -> Unit,
) {
    val list by source.collectAsState(initial = null)
    Titled(title, onBack) {
        val l = list ?: return@Titled
        if (l.isEmpty()) { EmptyState("Nothing here yet."); return@Titled }
        val gridState = rememberLazyGridState()
        Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            GridCells.Adaptive(150.dp),
            Modifier.fillMaxSize(),
            state = gridState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(albums(l.size), style = MaterialTheme.typography.labelLarge)
            }
            items(l, key = { it.albumId }) { a ->
                Column(Modifier.clickable { onOpen(a.albumId) }) {
                    Thumbnail(a.artItemId, Modifier.fillMaxWidth().aspectRatio(1f), px = 300, corner = 8)
                    Spacer(Modifier.height(6.dp))
                    Text(a.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = if (showArtist) (a.artist ?: "Various Artists") else a.year.takeIf { it > 0 }?.toString()
                    if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        // Item 0 is the count header. An artist's albums are by year, so no letters there.
        FastScroller(gridState, label = { i -> if (!showArtist) null else l.getOrNull((i - 1).coerceAtLeast(0))?.let { indexLetter(it.name) } })
        }
    }
}

/** One album: cover, Play / Shuffle, and its songs in disc and track order. */
@Composable
private fun AlbumScreen(albumId: Long, onBack: () -> Unit, onArtist: (String) -> Unit) {
    val graph = RemoteApp.graph
    val tracks by remember(albumId) { graph.library.albumTracks(albumId) }.collectAsState(initial = null)
    val t = tracks ?: return
    if (t.isEmpty()) { Titled("Album", onBack) { EmptyState("This album isn't in the cache.") }; return }
    val first = t.first()
    val compilation = t.any { it.compilation }
    val artist = if (compilation) null else first.albumArtist
    val multiDisc = t.map { it.discNumber }.distinct().size > 1
    LazyColumn(Modifier.fillMaxSize()) {
        item { Header(first.album ?: "Album", onBack) }
        item {
            Column(Modifier.fillMaxWidth().padding(16.dp, 4.dp, 16.dp, 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Thumbnail(first.itemId, Modifier.size(220.dp), px = 600, corner = 12)
                Spacer(Modifier.height(12.dp))
                Text(first.album.orEmpty(), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Text(
                    artist ?: "Various Artists",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = if (artist != null) Modifier.clickable { onArtist(artist) } else Modifier,
                )
                val info = listOfNotNull(first.genre, t.maxOf { it.year }.takeIf { it > 0 }?.toString(), songs(t.size))
                Text(info.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                PlayShuffleButtons(
                    onPlay = { graph.library.playAlbumTrack(first, 0, shuffle = false) },
                    onShuffle = { val i = t.indices.random(); graph.library.playAlbumTrack(t[i], i, shuffle = true) },
                )
            }
        }
        itemsIndexed(t, key = { _, s -> s.containerItemId }) { i, s ->
            if (multiDisc && (i == 0 || t[i - 1].discNumber != s.discNumber)) {
                Text("Disc ${s.discNumber}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp))
            }
            Row(
                Modifier.fillMaxWidth().height(56.dp).clickable { graph.library.playAlbumTrack(s, i) }.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (s.trackNumber > 0) s.trackNumber.toString() else "–",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(32.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(s.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // On compilations each song's own artist matters.
                    if (compilation || (s.artist != null && s.artist != artist)) {
                        Text(s.artist.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                s.durationMs?.let { Text(fmt(it), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun VideosScreen(onBack: () -> Unit) {
    val graph = RemoteApp.graph
    val list by graph.library.musicVideos.collectAsState(initial = null)
    Titled("Music Videos", onBack) {
        val l: List<TrackEntity> = list ?: return@Titled
        if (l.isEmpty()) { EmptyState("No music videos in your library."); return@Titled }
        LazyColumn(Modifier.fillMaxSize()) {
            items(l, key = { it.containerItemId }) { t ->
                TrackRow(t.itemId, t.name, listOfNotNull(t.artist, t.album).joinToString(" — "), t.durationMs) { graph.library.playTrack(t) }
            }
        }
    }
}


internal fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"
internal fun albums(n: Int) = if (n == 1) "1 album" else "$n albums"

/** Music-style Play and Shuffle buttons, used on album and playlist pages. */
@Composable
internal fun PlayShuffleButtons(onPlay: () -> Unit, onShuffle: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = onPlay, enabled = enabled) {
            Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Play")
        }
        FilledTonalButton(onClick = onShuffle, enabled = enabled) {
            Icon(Icons.Filled.Shuffle, null); Spacer(Modifier.width(6.dp)); Text("Shuffle")
        }
    }
}
