package io.github.ensarhamzic.breeze.ui.player

import android.util.Rational
import androidx.compose.ui.unit.IntSize
import io.github.ensarhamzic.breeze.data.Aspect
import io.github.ensarhamzic.breeze.playback.PictureSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PictureShapeTest {
    private val screen = IntSize(2000, 900)

    @Test fun fit_shows_all_of_it() {
        assertEquals(IntSize(1600, 900), pictureIn(screen, PictureSize(1280, 720, 1f), Aspect.FIT))
        assertEquals(IntSize(900, 506), pictureIn(IntSize(900, 2000), PictureSize(1280, 720, 1f), Aspect.FIT))
    }

    @Test fun zoom_leaves_nothing_of_the_screen_empty() {
        assertEquals(IntSize(2000, 1125), pictureIn(screen, PictureSize(1280, 720, 1f), Aspect.ZOOM))
        assertEquals(IntSize(1600, 900), pictureIn(IntSize(900, 900), PictureSize(1280, 720, 1f), Aspect.ZOOM))
    }

    @Test fun fill_stretches() = assertEquals(screen, pictureIn(screen, PictureSize(720, 576, 1f), Aspect.FILL))

    @Test fun pixels_need_not_be_square() {
        // 16:9 as it is broadcast in standard definition.
        assertEquals(IntSize(1600, 900), pictureIn(screen, PictureSize(720, 576, 64f / 45), Aspect.FIT))
    }

    @Test fun without_a_size_it_takes_all_the_room() {
        assertEquals(screen, pictureIn(screen, null, Aspect.FIT))
        assertEquals(screen, pictureIn(screen, PictureSize(0, 0, 1f), Aspect.ZOOM))
    }

    @Test fun the_small_window_has_the_shape_of_the_picture_within_the_limits_of_android() {
        assertEquals(16f / 9, windowRatio(PictureSize(1280, 720, 1f)).toFloat(), 0.01f)
        assertEquals(16f / 9, windowRatio(PictureSize(720, 576, 64f / 45)).toFloat(), 0.01f)
        assertEquals(16f / 9, windowRatio(null).toFloat(), 0.01f)
        assertTrue(windowRatio(PictureSize(4000, 1000, 1f)) <= Rational(239, 100))
        assertTrue(windowRatio(PictureSize(1000, 4000, 1f)) >= Rational(100, 239))
    }
}
