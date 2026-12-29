package io.github.ensarhamzic.breeze.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.ui.shell.rowShape

/** How near to an end of the list a dragged row makes it scroll, and by how much in a second. */
private val edge = 72.dp
private val scrollSpeed = 560.dp

/** The row that is being dragged. [onMove] gets the place it was in and the one it is over now. */
private class Dragging(private val list: LazyListState, private val onMove: (Int, Int) -> Unit) {
    var key by mutableStateOf<Any?>(null)
        private set

    /** Where the top of the row is drawn, whatever place the list has it in. */
    private var top by mutableFloatStateOf(0f)

    private fun row(): LazyListItemInfo? = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    fun start(key: Any) {
        this.key = key
        top = row()?.offset?.toFloat() ?: return stop()
    }

    fun stop() {
        key = null
    }

    fun drag(by: Float) {
        top += by
        moveToWhereItIs()
    }

    /** How far the row is drawn from its place. */
    fun shift(): Float = row()?.let { top - it.offset } ?: 0f

    private fun moveToWhereItIs() {
        val row = row() ?: return
        val middle = top + row.size / 2f
        val over = list.layoutInfo.visibleItemsInfo
            .firstOrNull { middle >= it.offset && middle < it.offset + it.size } ?: return
        if (over.key == key) return
        // The list holds on to its first row. If that is one of the two, it would scroll along.
        if (row.index == list.firstVisibleItemIndex || over.index == list.firstVisibleItemIndex) {
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }
        onMove(row.index, over.index)
    }

    /** Scrolls for as long as the row is held at an end. */
    suspend fun scrollAtEdges(edge: Float, speed: Float) {
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val seconds = (now - last) / 1e9f
            last = now
            val size = row()?.size ?: continue
            val info = list.layoutInfo
            val above = info.viewportStartOffset + edge - top
            val below = top + size - (info.viewportEndOffset - edge)
            // Faster the further it is beyond the edge.
            val part = when {
                above > 0 -> -(above / edge).coerceAtMost(1f)
                below > 0 -> (below / edge).coerceAtMost(1f)
                else -> continue
            }
            if (list.scrollBy(part * speed * seconds) != 0f) moveToWhereItIs()
        }
    }
}

/** The favorites with handles to drag them by. [onMoved] is called when a row is let go. */
@Composable
internal fun ReorderList(
    channels: List<Item>,
    list: LazyListState,
    onMove: (from: Int, to: Int) -> Unit,
    onMoved: () -> Unit,
    row: @Composable (Item, handle: @Composable () -> Unit) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val move by rememberUpdatedState(onMove)
    val moved by rememberUpdatedState(onMoved)
    val dragging = remember(list) {
        Dragging(list) { from, to ->
            haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
            move(from, to)
        }
    }
    val (edgePixels, speedPixels) = with(LocalDensity.current) { edge.toPx() to scrollSpeed.toPx() }
    val held = dragging.key
    LaunchedEffect(held) {
        if (held != null) dragging.scrollAtEdges(edgePixels, speedPixels)
    }
    val up = stringResource(R.string.move_up)
    val down = stringResource(R.string.move_down)

    LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(start = 10.dp, end = 10.dp, bottom = 8.dp)) {
        itemsIndexed(channels, key = { _, item -> item.key }) { index, item ->
            val isHeld = held == item.key
            Box(
                Modifier
                    .then(if (isHeld) Modifier.zIndex(1f) else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null))
                    .graphicsLayer { translationY = if (isHeld) dragging.shift() else 0f }
                    .then(if (isHeld) Modifier.background(MaterialTheme.colorScheme.surface, rowShape) else Modifier)
                    .semantics(mergeDescendants = true) {
                        customActions = listOfNotNull(
                            CustomAccessibilityAction(up) { move(index, index - 1); moved(); true }.takeIf { index > 0 },
                            CustomAccessibilityAction(down) { move(index, index + 1); moved(); true }
                                .takeIf { index < channels.lastIndex },
                        )
                    },
            ) {
                row(item) {
                    Box(
                        Modifier
                            .size(48.dp)
                            .pointerInput(item.key) {
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                        dragging.start(item.key)
                                    },
                                    onDragEnd = { dragging.stop(); moved() },
                                    onDragCancel = { dragging.stop(); moved() },
                                ) { change, by ->
                                    change.consume()
                                    dragging.drag(by)
                                }
                            },
                        Alignment.Center,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_drag),
                            // A screen reader has actions on the row instead.
                            contentDescription = null,
                            Modifier.size(23.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
