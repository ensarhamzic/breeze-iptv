package io.github.ensarhamzic.breeze.ui.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs

enum class DragAction { BRIGHTNESS, VOLUME, CHANNEL, SEEK, NONE }

/** Swipes that start this close to an edge are for Android: going back, home, and the bars. */
private val systemEdge = 24.dp

/** A swipe to the side has to be this long when the finger is lifted. Shorter ones were changed minds. */
private val channelSwipe = 56.dp

/** The part of the height that covers all of the volume or brightness, so that one swipe is enough. */
private const val FULL_SWIPE = 0.7f

/** What a drag that began at [startX] and has moved by [dx] and [dy] is for. */
fun dragAction(startX: Float, width: Float, dx: Float, dy: Float, live: Boolean, locked: Boolean): DragAction = when {
    locked -> DragAction.NONE
    abs(dx) > abs(dy) -> if (live) DragAction.CHANNEL else DragAction.SEEK
    startX < width / 2 -> DragAction.BRIGHTNESS
    else -> DragAction.VOLUME
}

internal fun isAtEdge(start: Offset, size: IntSize, edge: Float): Boolean =
    start.x < edge || start.y < edge || start.x > size.width - edge || start.y > size.height - edge

/** A [level] from 0 to 1 after the finger has moved [up] on a picture that is [height] high. */
internal fun levelAfter(level: Float, up: Float, height: Float): Float =
    (level + up / (height * FULL_SWIPE)).coerceIn(0f, 1f)

/**
 * For what is around the buttons and not beside them. Calls [onSlide] with BRIGHTNESS or VOLUME and how
 * far up the finger went since the last time.
 */
@Composable
internal fun Modifier.playerGestures(
    isFullScreen: Boolean,
    isLocked: Boolean,
    onTap: () -> Unit,
    onSlideStart: (DragAction) -> Unit,
    onSlide: (action: DragAction, up: Float, height: Float) -> Unit,
    onChannel: (step: Int) -> Unit,
): Modifier {
    val fullScreen by rememberUpdatedState(isFullScreen)
    val locked by rememberUpdatedState(isLocked)
    val tap by rememberUpdatedState(onTap)
    val slideStart by rememberUpdatedState(onSlideStart)
    val slide by rememberUpdatedState(onSlide)
    val changeChannel by rememberUpdatedState(onChannel)
    return pointerInput(Unit) {
        awaitEachGesture {
            // A tap on a button is for the button, but a swipe can begin on one.
            val down = awaitFirstDown(requireUnconsumed = false)
            val isOnButton = down.isConsumed
            val start = down.position
            // Decided once, when it is clear that it is a drag, and then it stays that.
            var action: DragAction? = null
            var last = start
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (change.isConsumed) break
                val moved = change.position - start
                if (!change.pressed) {
                    when {
                        action == null -> if (!isOnButton) tap()
                        // To the left is on to the next one, like turning a page.
                        action == DragAction.CHANNEL && abs(moved.x) >= channelSwipe.toPx() ->
                            changeChannel(if (moved.x < 0) 1 else -1)
                    }
                    break
                }
                // Taken from the button too, which then knows that it was not pressed.
                if (action == null && moved.getDistance() > viewConfiguration.touchSlop) {
                    action = if (fullScreen && !isAtEdge(start, size, systemEdge.toPx())) {
                        // Only live channels are played so far.
                        dragAction(start.x, size.width.toFloat(), moved.x, moved.y, live = true, locked = locked)
                    } else {
                        DragAction.NONE
                    }
                    slideStart(action)
                    last = change.position
                }
                if (action == DragAction.BRIGHTNESS || action == DragAction.VOLUME) {
                    slide(action, last.y - change.position.y, size.height.toFloat())
                    last = change.position
                }
                if (action != null) change.consume()
            }
        }
    }
}
