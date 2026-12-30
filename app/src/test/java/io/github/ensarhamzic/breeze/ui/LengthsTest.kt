package io.github.ensarhamzic.breeze.ui

import io.github.ensarhamzic.breeze.ui.player.placeAfter
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class LengthsTest {
    @Test fun a_day_is_named_in_english_whatever_the_phone_speaks() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("sr"))
            assertEquals("Monday, December 28", dayName(LocalDate.of(2026, 12, 28)))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun a_place_is_written_like_on_a_clock() {
        assertEquals(
            listOf("0:00", "0:09", "42:10", "1:02:10", "10:00:00"),
            listOf(-5L, 9_999L, 2_530_000L, 3_730_000L, 36_000_000L).map(::clockText),
        )
    }

    @Test fun a_swipe_goes_through_a_quarter_but_at_least_two_minutes() {
        val hour = 3_600_000L
        assertEquals(1_000_000 + hour / 4, placeAfter(1_000_000, 500f, 500f, hour))
        assertEquals(1_000_000 - hour / 8, placeAfter(1_000_000, -250f, 500f, hour))
        assertEquals(160_000, placeAfter(100_000, 250f, 500f, 200_000))
        assertEquals(0, placeAfter(100_000, -500f, 500f, 200_000))
        assertEquals(200_000, placeAfter(100_000, 500f, 500f, 200_000))
    }
}
