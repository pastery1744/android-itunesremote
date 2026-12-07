package app.musicremote.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.foundation.lazy.rememberLazyListState
import app.musicremote.data.SongSort
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import app.musicremote.RemoteApp
import app.musicremote.data.PlaylistEntity
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
fun SongsScreen() {
    val graph = RemoteApp.graph
    val items = remember { graph.library.tracks }.collectAsLazyPagingItems()
    val count by graph.library.trackCount.collectAsState(initial = -1)
    val sort by graph.library.songSort.collectAsState()
    if (count == 0) {
        EmptyState("No songs cached yet.\nThey download the first time the app connects to your computer.")
        return
    }
    val listState = rememberLazyListState()
    LaunchedEffect(sort) { listState.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(songs(count), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                SortMenu(sort) { graph.library.setSongSort(it) }
            }
        }
        items(count = items.itemCount, key = items.itemKey { it.containerItemId }) { i ->
            val t = items[i]
            if (t == null) PlaceholderRow()
            else TrackRow(t.itemId, t.name, listOfNotNull(t.artist, t.album).joinToString(" — "), t.durationMs) { graph.library.playTrack(t) }
        }
    }
}

/** Sort picker for the Songs list, like the sort menu in Music's Songs view. */
@Composable
private fun SortMenu(sort: SongSort, onPick: (SongSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Icon(Icons.AutoMirrored.Filled.Sort, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(sort.label)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SongSort.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text(s.label) },
                    trailingIcon = { if (s == sort) Icon(Icons.Filled.Check, null) },
                    onClick = { open = false; onPick(s) },
                )
            }
        }
    }
}

/** Top-level playlists and folders; a playlist whose folder isn't listed shows here too. */
@Composable
fun PlaylistsScreen(onOpen: (Int) -> Unit) {
    val graph = RemoteApp.graph
    val playlists by graph.library.playlists.collectAsState(initial = null)
    val list = playlists ?: return
    if (list.isEmpty()) { EmptyState("No playlists cached yet."); return }
    val ids = remember(list) { list.mapTo(HashSet()) { it.id } }
    val top = remember(list) { list.filter { it.parentId == 0 || it.parentId !in ids } }
    LazyColumn(Modifier.fillMaxSize()) {
        items(top, key = { it.id }) { p -> PlaylistRow(p, list) { onOpen(p.id) } }
    }
}

@Composable
private fun PlaylistRow(p: PlaylistEntity, all: List<PlaylistEntity>, onClick: () -> Unit) {
    val children = if (p.isFolder) all.count { it.parentId == p.id } else 0
    ListItem(
        headlineContent = { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(if (p.isFolder) "$children playlist${if (children == 1) "" else "s"} · ${songs(p.itemCount)}" else songs(p.itemCount)) },
        leadingContent = {
            Icon(
                when { p.isFolder -> Icons.Filled.Folder; p.isSmart -> Icons.Filled.AutoAwesome; else -> Icons.AutoMirrored.Filled.QueueMusic },
                null,
            )
        },
        trailingContent = { if (p.isFolder) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** A playlist's songs. A folder lists its playlists first, then all of their songs (as Music does). */
@Composable
fun PlaylistDetailScreen(id: Int, onBack: () -> Unit, onOpen: (Int) -> Unit) {
    val graph = RemoteApp.graph
    LaunchedEffect(id) { graph.library.ensurePlaylistItems(id) }
    val playlist by remember(id) { graph.library.playlist(id) }.collectAsState(initial = null)
    val all by graph.library.playlists.collectAsState(initial = emptyList())
    val children = remember(all, id) { all.filter { it.parentId == id } }
    val items = remember(id) { graph.library.playlistItems(id) }.collectAsLazyPagingItems()
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(playlist?.name.orEmpty(), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val p: PlaylistEntity? = playlist
        if (items.itemCount == 0 && children.isEmpty()) {
            EmptyState(if (p != null && p.itemsRefreshedAt == 0L) "Loading from your computer…" else "This playlist is empty.")
            return
        }
        LazyColumn(Modifier.fillMaxSize()) {
            // Always the first item: inserting it once songs load would leave it scrolled off the top.
            item(key = "play-shuffle") {
                PlayShuffleButtons(
                    onPlay = { p?.let { graph.library.playPlaylist(it, shuffle = false) } },
                    onShuffle = { p?.let { graph.library.playPlaylist(it, shuffle = true) } },
                    enabled = p != null && items.itemCount > 0,
                    modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp, 16.dp, 8.dp),
                )
            }
            items(children, key = { "c${it.id}" }) { c -> PlaylistRow(c, all) { onOpen(c.id) } }
            if (children.isNotEmpty() && items.itemCount > 0) {
                item(key = "songs-header") {
                    Text(songs(items.itemCount), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp))
                }
            }
            items(count = items.itemCount, key = items.itemKey { "${it.playlistId}-${it.position}" }) { i ->
                val t = items[i]
                if (t == null || p == null) PlaceholderRow()
                else TrackRow(t.itemId, t.name, listOfNotNull(t.artist, t.album).joinToString(" — "), t.durationMs) { graph.library.playPlaylistItem(p, t) }
            }
        }
    }
}

@OptIn(kotlinx.coroutines.FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Composable
fun SearchScreen() {
    val graph = RemoteApp.graph
    var query by rememberSaveable { mutableStateOf("") }
    val queryFlow = remember { MutableStateFlow("") }
    LaunchedEffect(query) { queryFlow.value = query }
    val results by remember { queryFlow.debounce(150).flatMapLatest { graph.library.search(it) } }.collectAsState(initial = emptyList())
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Songs, artists, albums") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear") } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        )
        if (query.isNotBlank() && results.isEmpty()) EmptyState("No matches in your library.")
        LazyColumn(Modifier.fillMaxSize()) {
            items(results, key = { it.containerItemId }) { t ->
                TrackRow(t.itemId, t.name, listOfNotNull(t.artist, t.album).joinToString(" — "), t.durationMs) { graph.library.playTrack(t) }
            }
        }
    }
}

@Composable
fun TrackRow(itemId: Int, title: String, subtitle: String, durationMs: Long?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumbnail(itemId)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        durationMs?.let { Text(fmt(it), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Artwork loads lazily per visible row from the disk cache or the computer; scrolling never waits for it. */
@Composable
internal fun Thumbnail(itemId: Int, modifier: Modifier = Modifier.size(44.dp), px: Int = 120, corner: Int = 6) {
    val graph = RemoteApp.graph
    val bmp by produceState<Bitmap?>(null, itemId, px) { value = graph.artwork.thumbnail(itemId, px) }
    Box(
        modifier.clip(RoundedCornerShape(corner.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Filled.MusicNote, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PlaceholderRow() = Spacer(Modifier.fillMaxWidth().height(64.dp))

@Composable
internal fun EmptyState(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
