package io.github.ensarhamzic.breeze.playback

import io.github.ensarhamzic.breeze.data.db.ItemType
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private const val MB = 1024 * 1024

@RunWith(RobolectricTestRunner::class)
class ExoStreamPlayerTest {
    private fun eventsOf(url: String): List<StreamEvent> {
        val events = mutableListOf<StreamEvent>()
        val player = ExoStreamPlayer(RuntimeEnvironment.getApplication(), OkHttpClient(), "Breeze/test")
        player.open(Playable(1, ItemType.LIVE, "1", title = "One", url = url), null, 0, true) { events += it }
        player.close()
        return events
    }

    @Test fun what_is_not_an_address_fails_at_once() {
        for (url in listOf("", "nonsense", "http://", "http://bad host/1.ts")) {
            assertEquals(url, listOf(StreamEvent.Failed(Problem(FailReason.UNREACHABLE, forGood = true))), eventsOf(url))
        }
    }

    @Test fun other_kinds_of_streams_fail_at_once() {
        for (url in listOf("rtmp://example.test/1", "udp://@239.0.0.1:1234", "http://example.test/1.mpd")) {
            assertEquals(url, listOf(StreamEvent.Failed(Problem(FailReason.UNSUPPORTED, forGood = true))), eventsOf(url))
        }
    }

    @Test fun languages_are_told_the_usual_way() {
        val given = listOf(null, "en", "en-us", "hbs-srp", "hbs-hrv", "zh-cmn", "x")
        assertEquals(listOf(null, "en", "en-us", "sr", "hr", "cmn", "x"), given.map(::usualLanguage))
    }

    @Test fun the_buffer_stays_bounded() {
        assertEquals(24 * MB, bufferBytes(64L * MB))
        assertEquals(48 * MB, bufferBytes(192L * MB))
        assertEquals(64 * MB, bufferBytes(512L * MB))
    }
}
