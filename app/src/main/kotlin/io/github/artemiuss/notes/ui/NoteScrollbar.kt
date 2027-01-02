package io.github.artemiuss.notes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.artemiuss.notes.R
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 0 shows the first line, 1 the last. Moving the view leaves the cursor and the selection alone. */
internal interface NoteScroll {
    val canScroll: Boolean
    val fraction: Float
    fun seek(fraction: Float)
}

/** Count pieces of the note. Only the visible ones have a known height, and one can be taller than the screen. */
internal class ReadingScroll(private val list: LazyListState, private val scope: CoroutineScope) : NoteScroll {
    override val canScroll get() = list.canScrollForward || list.canScrollBackward

    // The offsets of the items start after the top padding.
    private val LazyListLayoutInfo.height get() = (viewportEndOffset - afterContentPadding).coerceAtLeast(0)

    override val fraction: Float
        get() {
            if (!list.canScrollBackward) return 0f
            if (!list.canScrollForward) return 1f
            val page = list.layoutInfo
            val middle = page.height / 2
            val item = page.visibleItemsInfo.firstOrNull { it.offset + it.size > middle } ?: return 0f
            if (page.totalItemsCount == 1) return -item.offset.toFloat() / (item.size - page.height).coerceAtLeast(1)
            val part = (middle - item.offset).toFloat() / item.size.coerceAtLeast(1)
            return (item.index + part) / page.totalItemsCount
        }

    override fun seek(fraction: Float) {
        val count = list.layoutInfo.totalItemsCount
        if (count == 0) return
        val place = fraction * count
        val index = minOf(place.toInt(), count - 1)
        scope.launch {
            // Lay out only the destination. Always use the middle of the viewport as the anchor. Moving the
            // anchor too would make the text go backwards across a short row between two tall ones.
            if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
            val page = list.layoutInfo
            val item = page.visibleItemsInfo.firstOrNull { it.index == index } ?: return@launch
            val offset = if (count == 1) fraction * (item.size - page.height)
                else (place - index) * item.size - page.height / 2
            list.scrollToItem(index, offset.roundToInt())
        }
    }
}

/** Only the thumb takes touches. The rest of the margin stays available for selecting and scrolling text. */
@Composable
internal fun BoxScope.NoteScrollbar(scroll: NoteScroll, fullScreen: Boolean) {
    if (!scroll.canScroll) return
    // Leave room for the button that closes full screen.
    BoxWithConstraints(Modifier.matchParentSize().padding(top = if (fullScreen) 64.dp else 4.dp, bottom = 4.dp)) {
        val thumb = minOf(56.dp, maxHeight / 2)
        val travel = constraints.maxHeight - with(LocalDensity.current) { thumb.roundToPx() }
        if (travel <= 0) return@BoxWithConstraints
        // Keep the thumb under the finger while the reading view measures a new part of the note.
        var held by remember(scroll, travel) { mutableStateOf<Float?>(null) }
        val drag = rememberDraggableState { delta ->
            val next = ((held ?: scroll.fraction) + delta / travel).coerceIn(0f, 1f)
            held = next
            scroll.seek(next)
        }
        val colors = MaterialTheme.colorScheme
        val label = stringResource(R.string.scroll_position)
        Box(
            Modifier.align(Alignment.TopEnd)
                .offset { IntOffset(0, ((held ?: scroll.fraction) * travel).roundToInt()) }
                .width(16.dp).height(thumb)
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(scroll.fraction, 0f..1f)
                    setProgress {
                        scroll.seek(it.coerceIn(0f, 1f))
                        true
                    }
                }
                .draggable(
                    drag, Orientation.Vertical, startDragImmediately = true,
                    onDragStarted = { held = scroll.fraction },
                    onDragStopped = { held = null },
                )
                .padding(horizontal = if (held == null) 3.dp else 1.dp)
                .background(if (held == null) colors.outline else colors.primary, CircleShape),
        )
    }
}
