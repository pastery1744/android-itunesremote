package app.musicremote.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * A scrollbar for long lists that appears while the list scrolls, fades out shortly after, and can be
 * dragged to jump. A bubble next to the thumb shows [label] for the row at the thumb (a letter, say).
 * Place it over the list inside a Box. Lists shorter than a few screens get no scrollbar.
 */
@Composable
fun FastScroller(state: LazyListState, label: (Int) -> String?, modifier: Modifier = Modifier) {
    val info = state.layoutInfo
    FastScroller(
        total = info.totalItemsCount,
        first = state.firstVisibleItemIndex,
        visible = info.visibleItemsInfo.size,
        scrolling = state.isScrollInProgress,
        scrollTo = { state.scrollToItem(it) },
        label = label,
        modifier = modifier,
    )
}

@Composable
fun FastScroller(state: LazyGridState, label: (Int) -> String?, modifier: Modifier = Modifier) {
    val info = state.layoutInfo
    FastScroller(
        total = info.totalItemsCount,
        first = state.firstVisibleItemIndex,
        visible = info.visibleItemsInfo.size,
        scrolling = state.isScrollInProgress,
        scrollTo = { state.scrollToItem(it) },
        label = label,
        modifier = modifier,
    )
}

@Composable
private fun FastScroller(
    total: Int,
    first: Int,
    visible: Int,
    scrolling: Boolean,
    scrollTo: suspend (Int) -> Unit,
    label: (Int) -> String?,
    modifier: Modifier,
) {
    if (visible == 0 || total < visible * 3) return
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var target by remember { mutableIntStateOf(-1) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) shown = true else { delay(HIDE_DELAY_MS); shown = false }
    }
    // While dragging, finish each jump and then go to the newest target, skipping the ones in between
    // (cancelling a jump for every finger move would leave the list trailing behind the thumb).
    LaunchedEffect(dragging) {
        if (dragging) snapshotFlow { target }.filter { it >= 0 }.conflate().collect { scrollTo(it) }
    }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(if (shown) 150 else 400), label = "scrollbar")
    val fraction = if (dragging) dragFraction else (first.toFloat() / (total - visible).coerceAtLeast(1)).coerceIn(0f, 1f)
    val index = if (dragging) target.coerceAtLeast(0) else first

    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val pad = 8.dp
        val thumbH = 48.dp
        val travel = (maxHeight - pad * 2 - thumbH).coerceAtLeast(0.dp)
        val thumbTop = pad + travel * fraction
        if (alpha > 0f) {
            Box(
                Modifier.align(Alignment.TopEnd)
                    .offset(y = thumbTop)
                    .padding(end = 4.dp)
                    .size(width = if (dragging) 8.dp else 6.dp, height = thumbH)
                    .graphicsLayer { this.alpha = alpha }
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)),
            )
            val text = label(index)
            if (text != null) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shadowElevation = 2.dp,
                    modifier = Modifier.align(Alignment.TopEnd)
                        .offset(y = thumbTop + thumbH / 2 - 28.dp)
                        .padding(end = 24.dp)
                        .sizeIn(minWidth = 56.dp, minHeight = 56.dp)
                        .graphicsLayer { this.alpha = alpha },
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.sizeIn(minWidth = 56.dp, minHeight = 56.dp)) {
                        Text(
                            text,
                            style = MaterialTheme.typography.headlineSmall,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                    }
                }
            }
        }
        // The drag strip exists only while the scrollbar shows, so it never steals taps from the rows.
        if (shown) {
            val padPx = with(density) { pad.toPx() }
            val thumbPx = with(density) { thumbH.toPx() }
            val travelPx = with(density) { travel.toPx() }.coerceAtLeast(1f)
            fun seek(y: Float) {
                dragFraction = ((y - padPx - thumbPx / 2) / travelPx).coerceIn(0f, 1f)
                target = (dragFraction * (total - 1)).roundToInt()
            }
            Box(
                Modifier.align(Alignment.TopEnd)
                    .fillMaxHeight()
                    .width(36.dp)
                    .pointerInput(total, travelPx) {
                        detectVerticalDragGestures(
                            onDragStart = { dragging = true; seek(it.y) },
                            onDragEnd = { dragging = false },
                            onDragCancel = { dragging = false },
                        ) { change, _ -> change.consume(); seek(change.position.y) }
                    },
            )
        }
    }
}

private const val HIDE_DELAY_MS = 1200L

/** The index letter for a title or name, as Music groups them: articles skipped, accents dropped, "#" for the rest. */
internal fun indexLetter(name: String?): String {
    if (name.isNullOrBlank()) return "#"
    val key = app.musicremote.data.LibraryRepository.sortKey(name)
    val c = Normalizer.normalize(key.take(2), Normalizer.Form.NFD).firstOrNull() ?: return "#"
    return if (c in 'a'..'z') c.uppercaseChar().toString() else "#"
}

private val monthFormat = SimpleDateFormat("MMM yyyy", Locale.getDefault())

/** "Dec 2026" for a Unix-seconds date (Music's date added). */
internal fun monthLabel(epochSeconds: Long?): String? =
    epochSeconds?.takeIf { it > 0 }?.let { monthFormat.format(Date(it * 1000)) }

/** True when [names] are (almost) in name order, so a letter index means something. */
internal fun looksAlphabetical(names: List<String>): Boolean {
    if (names.size < 2) return false
    val keys = names.map { indexLetter(it) }
    val inOrder = keys.zipWithNext().count { (a, b) -> a <= b || a == "#" }
    return inOrder >= (keys.size - 1) * 0.95
}
