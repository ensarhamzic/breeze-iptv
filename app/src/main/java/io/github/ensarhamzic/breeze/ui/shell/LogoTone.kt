package io.github.ensarhamzic.breeze.ui.shell

import android.graphics.Bitmap
import coil3.BitmapImage
import coil3.Image
import coil3.size.Size
import coil3.transform.Transformation
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.pow

/** What a logo needs behind it: a [LIGHT] one something dark, and the other way around. */
enum class LogoTone { LIGHT, DARK, ANY }

/** Beyond these, a color has a contrast of less than 1.5 to the light or the dark tile. */
private const val LIGHT_FROM = 0.5f
private const val DARK_TO = 0.0775f

/** Less of a color than this does not matter. */
private const val MIN_SHARE = 0.25f

/** How much of the space it takes a logo has to fill to count as one with its own background. */
private const val FILLED = 0.9f

/** The brightness that people see for each value of red, green or blue. */
private val linear = FloatArray(256) {
    val value = it / 255f
    if (value <= 0.04045f) value / 12.92f else ((value + 0.055f) / 1.055f).pow(2.4f)
}

/** Looks at every pixel, so [logo] should be as small as it is shown. Not for a hardware bitmap. */
internal fun toneOf(logo: Bitmap): LogoTone {
    val width = logo.width
    val row = IntArray(width)
    var visible = 0
    var light = 0
    var dark = 0
    var left = width
    var right = -1
    var top = -1
    var bottom = -1
    for (y in 0 until logo.height) {
        logo.getPixels(row, 0, width, 0, y, width, 1)
        for (x in 0 until width) {
            val color = row[x]
            // Transparent, or a shadow.
            if (color ushr 24 < 128) continue
            visible++
            if (x < left) left = x
            if (x > right) right = x
            if (top < 0) top = y
            bottom = y
            val brightness = 0.2126f * linear[color shr 16 and 0xff] + 0.7152f * linear[color shr 8 and 0xff] +
                0.0722f * linear[color and 0xff]
            if (brightness > LIGHT_FROM) light++ else if (brightness < DARK_TO) dark++
        }
    }
    if (visible == 0 || visible >= FILLED * (right - left + 1) * (bottom - top + 1)) return LogoTone.ANY
    return when {
        light >= MIN_SHARE * visible && light > 2 * dark -> LogoTone.LIGHT
        dark >= MIN_SHARE * visible && dark > 2 * light -> LogoTone.DARK
        else -> LogoTone.ANY
    }
}

/**
 * Changes nothing. It is how a logo is looked at once, after it was decoded and before it is shown or
 * kept in memory, away from the main thread.
 */
internal class LogoTones : Transformation() {
    /** By the bitmap itself, so that it is forgotten with it and no address has to be kept. */
    private val tones: MutableMap<Bitmap, LogoTone> = Collections.synchronizedMap(WeakHashMap())

    override val cacheKey = "tone"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        tones[input] = toneOf(input)
        return input
    }

    fun of(logo: Image): LogoTone = (logo as? BitmapImage)?.let { tones[it.bitmap] } ?: LogoTone.ANY
}
