package io.github.ensarhamzic.breeze.ui.shell

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/** Where the picture is. */
enum class PicturePlace {
    /** Nothing plays. */
    NONE,

    /** Above the list. */
    TOP,

    /** To the right of the list. */
    SIDE,

    /** Over everything. The rest keeps its size and place, and cannot be seen or reached. */
    WHOLE,
}

/** How wide the list is next to a picture, if that leaves the picture at least as much. */
private val listWidth = 400.dp

/**
 * The menu, the screen of a tab, and the picture with what is said about it. The picture is measured
 * in the same step as everything else and never leaves its place in the code, so the view it is drawn
 * on lives on while it moves.
 */
@Composable
internal fun ShellLayout(
    place: PicturePlace,
    rail: @Composable () -> Unit,
    bar: @Composable () -> Unit,
    screen: @Composable () -> Unit,
    details: @Composable () -> Unit,
    picture: @Composable () -> Unit,
) {
    val insets = WindowInsets.safeDrawing
    // What the list looked like before the picture covered it.
    val shown = remember { Shown() }
    Layout(listOf(rail, bar, screen, details, picture)) { (rails, bars, screens, detailed, pictures), constraints ->
        val window = IntSize(constraints.maxWidth, constraints.maxHeight)
        if (place != PicturePlace.WHOLE) {
            shown.size = window
            shown.place = place
        }
        val size = shown.size ?: window
        val behind = Constraints(maxWidth = size.width, maxHeight = size.height)
        val railPart = rails.one()?.measure(behind)
        val barPart = bars.one()?.measure(behind.copy(minWidth = size.width))
        val left = railPart?.width ?: 0
        val top = insets.getTop(this)
        val height = size.height - (barPart?.height ?: 0)

        if (shown.place == PicturePlace.SIDE) {
            val right = insets.getRight(this, layoutDirection)
            val listPart = minOf(listWidth.roundToPx(), (size.width - left) / 2)
            val rest = size.width - left - listPart
            val pictureSize = wide(rest - right, height * 3 / 5)
            val list = screens.one()?.measure(Constraints.fixed(listPart, height))
            val under = Constraints.fixed(rest, (height - top - pictureSize.height).coerceAtLeast(0))
            val text = detailed.one()?.measure(under)
            val whole = place == PicturePlace.WHOLE
            val pane = pictures.one()?.measure(fixed(if (whole) window else pictureSize))
            layout(window.width, window.height) {
                if (whole) return@layout pane?.place(0, 0) ?: Unit
                railPart?.placeRelative(0, 0)
                barPart?.placeRelative(0, height)
                list?.placeRelative(left, 0)
                text?.placeRelative(left + listPart, top + pictureSize.height)
                pane?.placeRelative(left + listPart, top)
            }
        } else {
            val hasPicture = shown.place == PicturePlace.TOP
            val start = if (hasPicture) insets.getLeft(this, layoutDirection) else 0
            val end = if (hasPicture) insets.getRight(this, layoutDirection) else 0
            val pictureSize = if (hasPicture) wide(size.width - start - end, size.height / 2) else IntSize.Zero
            val above = if (hasPicture) top + pictureSize.height else 0
            val text = detailed.one()?.measure(Constraints(maxWidth = size.width, minWidth = size.width, maxHeight = (height - above) / 2))
            val listTop = above + (text?.height ?: 0)
            val list = screens.one()?.measure(Constraints.fixed(size.width - left, (height - listTop).coerceAtLeast(0)))
            val whole = place == PicturePlace.WHOLE
            val pane = pictures.one()?.measure(fixed(if (whole) window else pictureSize))
            layout(window.width, window.height) {
                if (whole) return@layout pane?.place(0, 0) ?: Unit
                railPart?.placeRelative(0, 0)
                barPart?.placeRelative(0, height)
                text?.placeRelative(0, above)
                list?.placeRelative(left, listTop)
                pane?.place(start, top)
            }
        }
    }
}

private class Shown {
    var size: IntSize? = null
    var place = PicturePlace.NONE
}

private fun List<Measurable>.one(): Measurable? = singleOrNull()

private fun fixed(size: IntSize) = Constraints.fixed(size.width, size.height)

/** 16:9 over all of [width], or with bars at the sides where that would be too high. */
private fun wide(width: Int, maxHeight: Int): IntSize =
    IntSize(width.coerceAtLeast(0), (width * 9 / 16).coerceIn(0, maxHeight.coerceAtLeast(0)))
