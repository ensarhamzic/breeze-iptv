package io.github.ensarhamzic.breeze.ui.player

import android.util.Rational
import androidx.compose.ui.unit.IntSize
import io.github.ensarhamzic.breeze.data.Aspect
import io.github.ensarhamzic.breeze.playback.PictureSize
import kotlin.math.roundToInt

private const val USUAL_RATIO = 16f / 9

/** Android takes window shapes from 1:2.39 to 2.39:1 and refuses all others. */
private val windowRatios = 0.42f..2.38f

/** Width divided by height as it should look, or null if that is not known. */
private val PictureSize.ratio: Float?
    get() = if (width > 0 && height > 0 && pixelRatio > 0) width * pixelRatio / height else null

/** How large the picture is drawn, in the middle of [box]. With [Aspect.ZOOM] it can be larger than that. */
internal fun pictureIn(box: IntSize, picture: PictureSize?, aspect: Aspect): IntSize {
    val ratio = picture?.ratio
    if (ratio == null || aspect == Aspect.FILL || box.width == 0 || box.height == 0) return box
    val boxIsWider = box.width > box.height * ratio
    val byHeight = if (aspect == Aspect.FIT) boxIsWider else !boxIsWider
    return if (byHeight) {
        IntSize((box.height * ratio).roundToInt(), box.height)
    } else {
        IntSize(box.width, (box.width / ratio).roundToInt())
    }
}

/** The shape of the window for picture in picture. */
internal fun windowRatio(picture: PictureSize?): Rational =
    Rational(((picture?.ratio ?: USUAL_RATIO).coerceIn(windowRatios) * 1_000).roundToInt(), 1_000)
