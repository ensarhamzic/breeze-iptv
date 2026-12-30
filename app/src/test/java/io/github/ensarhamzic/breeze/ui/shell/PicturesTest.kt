package io.github.ensarhamzic.breeze.ui.shell

import coil3.ImageLoader
import io.github.ensarhamzic.breeze.ui.FinishFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PicturesTest {
    /** A changed state is told to Compose on the main thread, and that must not be lost at the end of a test. */
    @get:Rule val frames = FinishFrames()

    private var now = 0L
    private val pictures = Pictures(ImageLoader(RuntimeEnvironment.getApplication())) { now }

    @Test fun a_dead_picture_is_dead_for_a_while() {
        pictures.died("a")
        assertTrue(pictures.isDead("a"))
        assertFalse(pictures.isDead("b"))

        now += 10 * 60_000L

        assertFalse(pictures.isDead("a"))
    }

    @Test fun all_get_another_chance() {
        pictures.died("a")
        val before = pictures.chance

        pictures.forgetDead()

        assertFalse(pictures.isDead("a"))
        assertEquals(before + 1, pictures.chance)
    }

    @Test fun only_so_many_are_remembered() {
        for (i in 0..2_000) pictures.died("$i")

        assertFalse(pictures.isDead("0"))
        assertTrue(pictures.isDead("2000"))
        assertEquals(2_000, (0..2_000).count { pictures.isDead("$it") })
    }
}
