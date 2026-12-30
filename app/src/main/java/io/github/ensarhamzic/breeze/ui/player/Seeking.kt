package io.github.ensarhamzic.breeze.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.playback.PlayerController
import io.github.ensarhamzic.breeze.ui.clockText

/** How far one tap on a button, or a double tap on one half, goes. */
internal const val JUMP_MS = 10_000L

/** A swipe over the whole width goes through this part of a movie, */
private const val SWIPE_PART = 4

/** but never through less than this. */
private const val SHORTEST_SWIPE_MS = 120_000L

/** Where a finger that has moved by [dx] over a picture of [width] leads from [fromMs]. */
internal fun placeAfter(fromMs: Long, dx: Float, width: Float, durationMs: Long): Long {
    val whole = maxOf(durationMs / SWIPE_PART, SHORTEST_SWIPE_MS)
    return (fromMs + (dx / width * whole).toLong()).coerceIn(0, durationMs)
}

/** Looking for another place in a movie. The player goes there when the finger is lifted. */
@Stable
internal class Seeking(private val controller: PlayerController) {
    /** Where the finger is now. Null while nobody looks. */
    var target by mutableStateOf<Long?>(null)
        private set

    /** The place to show for a moment, with the length. A new one for every change. */
    var shown by mutableStateOf<Shown?>(null)

    class Shown(val positionMs: Long, val durationMs: Long)

    private var from = 0L

    /** Null for a stream that has no other place to go to. */
    private val durationMs: Long? get() = controller.progress.value.let { if (it.canSeek) it.durationMs else null }

    fun start() {
        from = controller.progress.value.positionMs
    }

    fun drag(dx: Float, width: Float) {
        val duration = durationMs ?: return
        show(placeAfter(from, dx, width, duration), duration)
    }

    /** For the bar, on which every point is a place. [part] is from 0 to 1. */
    fun moveTo(part: Float) {
        val duration = durationMs ?: return
        show((duration * part.coerceIn(0f, 1f)).toLong(), duration)
    }

    private fun show(place: Long, duration: Long) {
        target = place
        shown = Shown(place, duration)
    }

    /** With [cancelled] it stays where it was. */
    fun end(cancelled: Boolean = false) {
        val place = target ?: return
        target = null
        if (!cancelled) controller.seekTo(place)
    }

    fun jump(byMs: Long) {
        val duration = durationMs ?: return
        // Not to the very end, which would be the end of watching.
        val place = (controller.progress.value.positionMs + byMs).coerceIn(0, (duration - 1_000).coerceAtLeast(0))
        controller.seekTo(place)
        shown = Shown(place, duration)
    }
}

/** Where the movie is and how long it takes, with a bar to go somewhere else. Empty if it can't do that. */
@Composable
internal fun SeekBar(controller: PlayerController, seeking: Seeking, modifier: Modifier = Modifier) {
    val progress by controller.progress.collectAsStateWithLifecycle()
    val duration = progress.durationMs?.takeIf { progress.canSeek && it > 0 } ?: return
    val position = (seeking.target ?: progress.positionMs).coerceIn(0, duration)
    val now by rememberUpdatedState(progress)
    val name = stringResource(R.string.position)
    val places = stringResource(R.string.position_of, clockText(position), clockText(duration))
    val color = MaterialTheme.colorScheme.primary
    val time = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
    Row(modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(clockText(position), Modifier.clearAndSetSemantics {}, color = Color.White, maxLines = 1, style = time)
        Canvas(
            Modifier
                .weight(1f)
                .height(48.dp)
                .clearAndSetSemantics {
                    contentDescription = name
                    stateDescription = places
                    progressBarRangeInfo = ProgressBarRangeInfo(position.toFloat(), 0f..duration.toFloat())
                    setProgress {
                        val length = now.durationMs ?: return@setProgress false
                        controller.seekTo(it.toLong().coerceIn(0, length))
                        true
                    }
                }
                .pointerInput(seeking) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        seeking.moveTo(down.position.x / size.width)
                        var isOver = false
                        try {
                            while (!isOver) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                isOver = !change.pressed
                                if (!isOver) seeking.moveTo(change.position.x / size.width)
                                change.consume()
                            }
                        } finally {
                            seeking.end(cancelled = !isOver)
                        }
                    }
                },
        ) {
            val thick = 4.dp.toPx()
            val top = (size.height - thick) / 2
            val radius = CornerRadius(thick / 2)
            val done = size.width * position / duration
            drawRoundRect(Color.White.copy(alpha = 0.3f), Offset(0f, top), Size(size.width, thick), radius)
            drawRoundRect(color, Offset(0f, top), Size(done, thick), radius)
            drawCircle(color, if (seeking.target != null) 10.dp.toPx() else 7.dp.toPx(), Offset(done, size.height / 2))
        }
        Text(clockText(duration), Modifier.clearAndSetSemantics {}, color = Color.White, maxLines = 1, style = time)
    }
}

@Composable
internal fun rememberSeeking(controller: PlayerController): Seeking = remember(controller) { Seeking(controller) }
