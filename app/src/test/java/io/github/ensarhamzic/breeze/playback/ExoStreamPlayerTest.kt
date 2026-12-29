package io.github.ensarhamzic.breeze.playback

import io.github.ensarhamzic.breeze.data.db.ItemType
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private fun track(id: String, kind: TrackKind, language: String?) = Track(id, kind, language, null, false, true)

    @Test fun a_chosen_track_is_found_again() {
        val chosen = track("1:0", TrackKind.AUDIO, "sr")
        val same = track("1:0", TrackKind.AUDIO, "sr")
        val moved = track("2:0", TrackKind.AUDIO, "sr")
        val english = track("1:0", TrackKind.AUDIO, "en")
        val text = track("3:0", TrackKind.TEXT, "sr")
        assertEquals(same, findAgain(chosen, listOf(moved, same)))
        assertEquals(moved, findAgain(chosen, listOf(text, english, moved)))
        assertEquals(null, findAgain(chosen, listOf(english, text)))
    }

    @Test fun parts_wait_when_they_would_not_fit() {
        val limit = 128L * MB
        assertTrue(mayLoadPart(allocated = 0, part = 0, bufferedMs = 0, limit))
        assertTrue(mayLoadPart(allocated = 60L * MB, part = 31L * MB, bufferedMs = 20_000, limit))
        assertFalse(mayLoadPart(allocated = 75L * MB, part = 75L * MB, bufferedMs = 10_000, limit))
        // Otherwise it would run dry.
        assertTrue(mayLoadPart(allocated = 75L * MB, part = 75L * MB, bufferedMs = 4_000, limit))
    }

    @Test fun the_part_limit_follows_the_memory_of_the_app() {
        assertEquals(96L * MB, partLimit(192L * MB))
        assertEquals(128L * MB, partLimit(512L * MB))
    }

    @Test fun the_buffer_stays_bounded() {
        assertEquals(24 * MB, bufferBytes(64L * MB))
        assertEquals(48 * MB, bufferBytes(192L * MB))
        assertEquals(64 * MB, bufferBytes(512L * MB))
    }
}
