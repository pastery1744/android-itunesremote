package app.musicremote.ui

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musicremote.RemoteApp
import app.musicremote.net.ConnState
import app.musicremote.protocol.PlayState
import app.musicremote.protocol.QueueEntry
import app.musicremote.protocol.RepeatMode
import kotlinx.coroutines.delay

@Composable
fun NowPlayingScreen() {
    val graph = RemoteApp.graph
    val conn = graph.connection
    val st by conn.status.collectAsState()
    val state by conn.state.collectAsState()
    val volume by conn.volume.collectAsState()
    val art by graph.artwork.nowPlaying.collectAsState()

    // Tick the position once a second while playing.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(st?.state) {
        while (st?.state == PlayState.PLAYING) { now = SystemClock.elapsedRealtime(); delay(500) }
    }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var volDrag by remember { mutableStateOf<Float?>(null) }

    val s = st
    if (state !is ConnState.Connected || s == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                if (state is ConnState.Connected) "Loading…" else "Not connected.\nYour cached library is still available.",
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    val total = s.totalMs ?: 0
    val remaining = conn.currentRemaining(s).let { if (s.state == PlayState.PLAYING) (s.remainingMs ?: 0) - (now - s.receivedAtMs) else it ?: 0 }
    val position = (total - remaining).coerceIn(0, total.coerceAtLeast(0))

    // Artwork shrinks to leave the title, seek bar, buttons and volume on screen (landscape tablets).
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val artSize = minOf(360.dp, maxWidth - 48.dp, maxHeight - 330.dp).coerceAtLeast(120.dp)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(artSize).clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = art?.takeIf { it.itemId == s.itemId }?.bitmap
            if (bmp != null) {
                Image(bmp.asImageBitmap(), contentDescription = "Artwork", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Filled.MusicNote, null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(s.title ?: "Nothing playing", style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Text(
            listOfNotNull(s.artist, s.album).joinToString(" — "),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))

        Slider(
            value = dragging ?: if (total > 0) position.toFloat() / total else 0f,
            onValueChange = { dragging = it },
            onValueChangeFinished = { dragging?.let { conn.seek((it * total).toLong()) }; dragging = null },
            enabled = total > 0,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmt(dragging?.let { (it * total).toLong() } ?: position), style = MaterialTheme.typography.labelMedium)
            Text("-" + fmt(total - (dragging?.let { (it * total).toLong() } ?: position)), style = MaterialTheme.typography.labelMedium)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { conn.setShuffle(!s.shuffle) }) {
                Icon(Icons.Filled.Shuffle, "Shuffle", tint = if (s.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = conn::previous, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipPrevious, "Previous", Modifier.size(36.dp)) }
            FilledIconButton(onClick = conn::playPause, Modifier.size(72.dp), colors = IconButtonDefaults.filledIconButtonColors()) {
                Icon(if (s.state == PlayState.PLAYING) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play or pause", Modifier.size(40.dp))
            }
            IconButton(onClick = conn::next, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipNext, "Next", Modifier.size(36.dp)) }
            IconButton(onClick = {
                conn.setRepeat(when (s.repeat) { RepeatMode.OFF -> RepeatMode.ALL; RepeatMode.ALL -> RepeatMode.ONE; RepeatMode.ONE -> RepeatMode.OFF })
            }) {
                Icon(
                    if (s.repeat == RepeatMode.ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat, "Repeat",
                    tint = if (s.repeat != RepeatMode.OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.VolumeDown, null)
            Slider(
                value = volDrag ?: (volume / 100f),
                onValueChange = { volDrag = it },
                onValueChangeFinished = { volDrag?.let { conn.setVolume(Math.round(it * 100)) }; volDrag = null },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Icon(Icons.AutoMirrored.Filled.VolumeUp, null)
        }

        Spacer(Modifier.height(12.dp))
        UpNext(s.revision)
    }
    }
}

/** Music's Up Next, read-only (Music 1.6.6 doesn't accept queue edits over DACP). */
@Composable
private fun UpNext(revision: Int) {
    val graph = RemoteApp.graph
    var entries by remember { mutableStateOf<List<QueueEntry>>(emptyList()) }
    LaunchedEffect(revision) { entries = graph.library.upNext().filter { it.section != "hist" }.take(15) }
    if (entries.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider()
        Text("Up Next", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
        entries.forEach { e ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(e.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                e.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

fun fmt(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    return "%d:%02d".format(s / 60, s % 60)
}
