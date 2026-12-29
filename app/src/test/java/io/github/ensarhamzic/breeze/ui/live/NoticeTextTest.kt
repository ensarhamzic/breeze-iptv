package io.github.ensarhamzic.breeze.ui.live

import android.app.Application
import android.provider.Settings
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.ItemType.MOVIE
import io.github.ensarhamzic.breeze.data.db.ItemType.SERIES
import io.github.ensarhamzic.breeze.data.refresh.Shrunk
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class NoticeTextTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    private fun text(vararg types: Shrunk) = smallerText(app.resources, types.toList())

    @Test fun one_type_is_named() {
        assertEquals("The new list has 1,200 channels instead of 28,000.", text(Shrunk(LIVE, 28_000, 1_200)))
        assertEquals("The new list has 1 movie instead of 10.", text(Shrunk(MOVIE, 10, 1)))
        assertEquals("The new list has 0 series instead of 10.", text(Shrunk(SERIES, 10, 0)))
    }

    @Test fun several_types_are_one_sentence() {
        val channels = Shrunk(LIVE, 100, 10)
        val movies = Shrunk(MOVIE, 50, 1)
        val series = Shrunk(SERIES, 20, 2)
        assertEquals(
            "The new list has 10 channels instead of 100 and 1 movie instead of 50.",
            text(channels, movies),
        )
        assertEquals(
            "The new list has 10 channels instead of 100, 1 movie instead of 50 and 2 series instead of 20.",
            text(channels, movies, series),
        )
    }

    private fun time(year: Int, month: Int, day: Int, hour: Int, minute: Int) =
        LocalDateTime.of(year, month, day, hour, minute).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun shown(time: Long) = shortTime(app, time, now = time(2026, 12, 29, 21, 14), zone = ZoneOffset.UTC)

    @Test fun a_time_has_as_much_of_the_date_as_it_needs() {
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        assertEquals("08:20", shown(time(2026, 12, 29, 8, 20)))
        assertEquals("28 Dec, 23:59", shown(time(2026, 12, 28, 23, 59)))
        assertEquals("31 Dec 2025, 08:20", shown(time(2025, 12, 31, 8, 20)))

        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "12")
        assertEquals("8:20 PM", shown(time(2026, 12, 29, 20, 20)))
    }
}
