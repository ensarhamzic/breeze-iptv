package io.github.ensarhamzic.breeze.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class BrightnessTest {
    private fun assertLevel(expected: Float, stored: Int?, most: Int?) = assertEquals(expected, brightnessOf(stored, most), 0.005f)

    @Test fun the_usual_range_is_1_to_255() {
        assertLevel(0f, 1, 255)
        assertLevel(0.4f, 102, 255)
        assertLevel(1f, 255, 255)
        assertLevel(0.4f, 102, null)
    }

    @Test fun a_phone_can_have_a_range_of_its_own() {
        assertLevel(0.025f, 102, 4095)
        assertLevel(0.5f, 2048, 4095)
        assertLevel(1f, 4095, 4095)
    }

    @Test fun a_value_outside_of_the_range_means_that_it_is_not_known() {
        // Never full at once: the smallest usual range that has room for it.
        assertLevel(0.29f, 300, 255)
        assertLevel(0.5f, 1024, 255)
        assertLevel(0.73f, 3000, null)
    }

    @Test fun without_a_value_it_starts_in_the_middle() {
        assertLevel(0.5f, null, 255)
        assertLevel(0.5f, 0, 255)
        assertLevel(0.5f, -1, null)
    }
}
