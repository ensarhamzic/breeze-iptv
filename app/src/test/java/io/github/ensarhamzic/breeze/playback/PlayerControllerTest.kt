package io.github.ensarhamzic.breeze.playback

import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.playback.FailReason.LOST
import io.github.ensarhamzic.breeze.playback.FailReason.REFUSED
import io.github.ensarhamzic.breeze.playback.FailReason.UNREACHABLE
import io.github.ensarhamzic.breeze.playback.FailReason.UNSUPPORTED
import io.github.ensarhamzic.breeze.playback.PlayState.Ended
import io.github.ensarhamzic.breeze.playback.PlayState.Failed
import io.github.ensarhamzic.breeze.playback.PlayState.Idle
import io.github.ensarhamzic.breeze.playback.PlayState.Opening
import io.github.ensarhamzic.breeze.playback.PlayState.Paused
import io.github.ensarhamzic.breeze.playback.PlayState.Playing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerControllerTest {
    private class Env(val scope: TestScope) {
        val player = FakePlayer { scope.currentTime }
        val controller = PlayerController(player, scope.backgroundScope) { scope.currentTime }
        val seen = mutableListOf<PlayState>()
        val state get() = controller.state.value
        val opened get() = player.opens.map { it.item.key }
        val openedAt get() = player.opens.map { it.at }

        init {
            scope.backgroundScope.launch { controller.state.collect { seen += it } }
            pass(0)
        }

        fun pass(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }

        fun run(action: PlayerController.() -> Unit) {
            controller.action()
            pass(0)
        }
    }

    private fun test(block: Env.() -> Unit) = runTest { Env(this).block() }

    private fun channel(key: String = "1") =
        Playable(1, ItemType.LIVE, key, title = "One", url = "http://example.test:8080/live/demo/secret/$key.ts")

    private val movie =
        Playable(1, ItemType.MOVIE, "m", title = "Film", url = "http://example.test:8080/movie/demo/secret/m.mkv")

    // Opening and changing

    @Test fun retry_delays() {
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 15000L, null), (1..6).map(::retryDelayMs))
    }

    @Test fun the_first_channel_opens_without_waiting() = test {
        run { play(channel()) }
        assertEquals(listOf(0L), openedAt)
        assertEquals(Playing, state)
        assertEquals(channel(), controller.current.value)
    }

    @Test fun fast_zapping_opens_only_last() = test {
        run { play(channel("0")) }
        pass(5_000)
        repeat(10) {
            run { play(channel("${it + 1}")) }
            assertFalse(player.isOpen)
            pass(100)
        }
        assertEquals(listOf("0"), opened)
        pass(199)
        assertEquals(listOf("0"), opened)
        pass(1)
        assertEquals(listOf("0", "10"), opened)
        assertEquals(1, player.mostOpen)
    }

    @Test fun stops_old_before_opening_new() = test {
        run { play(channel("1")) }
        run { play(channel("2")) }
        pass(300)
        assertEquals(listOf("open 1", "stop", "open 2"), player.log)
    }

    @Test fun a_channel_opened_right_after_stop_lets_the_old_connection_close() = test {
        run { play(channel("1")) }
        pass(1_000)
        run { stop() }
        assertEquals(Idle, state)
        assertNull(controller.current.value)
        pass(100)
        run { play(channel("2")) }
        assertEquals(listOf("1"), opened)
        pass(200)
        assertEquals(listOf("1", "2"), opened)
    }

    @Test fun playing_the_same_again_changes_nothing() = test {
        run { play(channel()) }
        pass(1_000)
        run { play(channel().copy(title = "Renamed")) }
        pass(1_000)
        assertEquals(listOf("open 1"), player.log)
    }

    @Test fun playing_the_same_after_failing_tries_again() = test {
        player.onOpen = { player.fail(UNSUPPORTED, forGood = true) }
        run { play(channel()) }
        assertEquals(Failed(UNSUPPORTED), state)
        player.onOpen = { player.ready() }
        run { play(channel()) }
        pass(300)
        assertEquals(Playing, state)
    }

    @Test fun playing_the_same_while_paused_goes_on() = test {
        run { play(movie) }
        run { pause() }
        run { play(movie) }
        assertEquals(Playing, state)
        assertEquals(1, player.opens.size)
    }

    // Retries

    @Test fun busy_connection_retries() = test {
        player.onOpen = { if (player.opens.size <= 2) player.fail(REFUSED) else player.ready() }
        run { play(channel()) }
        assertEquals(Opening(1), state)
        pass(1_000)
        assertEquals(Opening(2), state)
        pass(2_000)
        assertEquals(Playing, state)
        assertEquals(listOf(0L, 1_000L, 3_000L), openedAt)
        assertTrue(seen.none { it is Failed })
    }

    @Test fun gives_up_after_five() = test {
        player.onOpen = { player.fail(REFUSED) }
        run { play(channel()) }
        pass(29_999)
        assertEquals(Opening(5), state)
        pass(1)
        assertEquals(Failed(REFUSED), state)
        pass(100_000)
        assertEquals(listOf(0L, 1_000L, 3_000L, 7_000L, 15_000L, 30_000L), openedAt)
    }

    @Test fun a_stream_that_never_came_is_unreachable_and_one_that_played_is_lost() = test {
        player.onOpen = { player.fail(UNREACHABLE) }
        run { play(channel()) }
        pass(60_000)
        assertEquals(Failed(UNREACHABLE), state)

        player.onOpen = { player.ready() }
        run { retry() }
        pass(1_000)
        player.onOpen = { player.fail(UNREACHABLE) }
        player.fail(UNREACHABLE)
        pass(60_000)
        assertEquals(Failed(LOST), state)
    }

    @Test fun what_a_retry_cannot_fix_fails_at_once() = test {
        player.onOpen = { player.fail(UNSUPPORTED, forGood = true) }
        run { play(channel()) }
        assertEquals(Failed(UNSUPPORTED), state)
        run { networkReturned() }
        pass(60_000)
        assertEquals(1, player.opens.size)
    }

    @Test fun ten_good_seconds_reset_attempts() = test {
        run { play(channel()) }
        repeat(8) {
            pass(11_000)
            player.fail(UNREACHABLE)
            assertEquals(Opening(1), state)
            pass(1_000)
            assertEquals(Playing, state)
        }
    }

    @Test fun nine_seconds_do_not_reset_attempts() = test {
        run { play(channel()) }
        for (attempt in 1..5) {
            pass(9_000)
            player.fail(UNREACHABLE)
            assertEquals(Opening(attempt), state)
            pass(retryDelayMs(attempt)!!)
        }
        pass(9_000)
        player.fail(UNREACHABLE)
        assertEquals(Failed(LOST), state)
    }

    @Test fun movie_retries_from_same_position() = test {
        run { play(movie, startMs = 60_000) }
        pass(30_000)
        player.fail(UNREACHABLE)
        pass(1_000)
        assertEquals(listOf(60_000L, 90_000L), player.opens.map { it.startMs })
    }

    @Test fun movie_that_never_opened_keeps_its_start() = test {
        player.onOpen = { if (player.opens.size > 2) player.ready() else player.fail(REFUSED) }
        run { play(movie, startMs = 60_000) }
        pass(3_000)
        assertEquals(listOf(60_000L, 60_000L, 60_000L), player.opens.map { it.startMs })
    }

    @Test fun live_retries_at_the_live_edge() = test {
        run { play(channel()) }
        pass(30_000)
        player.fail(UNREACHABLE)
        pass(1_000)
        assertEquals(0L, player.opens.last().startMs)
    }

    @Test fun a_pending_retry_is_cancelled() {
        val actions = listOf<PlayerController.() -> Unit>({ stop() }, { pause() }, { appLeft() }, { play(channel("2")) })
        for (action in actions) test {
            player.onOpen = { if (it.item.key == "1") player.fail(REFUSED) else player.ready() }
            run { play(channel("1")) }
            run(action)
            pass(60_000)
            assertEquals(1, opened.count { it == "1" })
        }
    }

    @Test fun resuming_after_a_cancelled_retry_opens_again() = test {
        player.onOpen = { if (player.opens.size == 1) player.fail(REFUSED) else player.ready() }
        run { play(channel()) }
        run { pause() }
        assertEquals(Paused, state)
        run { resume() }
        pass(300)
        assertEquals(Playing, state)
    }

    @Test fun retry_does_not_wait_for_the_delay() = test {
        player.onOpen = { if (player.opens.size < 5) player.fail(REFUSED) else player.ready() }
        run { play(channel()) }
        pass(7_000)
        assertEquals(Opening(4), state)
        run { retry() }
        pass(300)
        assertEquals(Playing, state)
    }

    @Test fun another_container_is_tried_once_and_is_not_an_attempt() = test {
        player.onOpen = { player.fail(UNSUPPORTED, tryAs = Container.HLS) }
        run { play(channel()) }
        assertEquals(Opening(0), state)
        pass(300)
        assertEquals(listOf(null, Container.HLS), player.opens.map { it.container })
        assertEquals(Opening(1), state)
        player.onOpen = { player.ready() }
        pass(1_000)
        assertEquals(Container.HLS, player.opens.last().container)
        assertEquals(Playing, state)
    }

    // Stalls

    @Test fun endless_buffering_reopens_live() = test {
        run { play(channel()) }
        pass(20_000)
        player.buffer()
        pass(7_000)
        assertEquals(1, player.opens.size)
        pass(1_000)
        assertEquals(Opening(1), state)
        assertFalse(player.isOpen)
        pass(1_000)
        assertEquals(Playing, state)
        assertEquals(listOf("open 1", "stop", "open 1"), player.log)
    }

    @Test fun a_position_that_stands_still_reopens_live() = test {
        run { play(channel()) }
        pass(5_000)
        player.positionMoves = false
        pass(8_000)
        assertEquals(Opening(1), state)
    }

    @Test fun frozen_picture_reopens_live() = test {
        run { play(channel()) }
        pass(20_000)
        player.framesMove = false
        pass(7_000)
        assertEquals(Playing, state)
        pass(1_000)
        assertEquals(Opening(1), state)
        player.framesMove = true
        pass(1_000)
        assertEquals(Playing, state)
    }

    @Test fun stalls_use_up_the_attempts() = test {
        run { play(channel()) }
        player.onOpen = { player.ready(); player.buffer() }
        player.buffer()
        pass(120_000)
        assertEquals(6, player.opens.size)
        assertEquals(Failed(LOST), state)
    }

    @Test fun paused_or_audio_only_is_not_a_stall() = test {
        run { play(channel()) }
        pass(2_000)
        run { pause() }
        pass(60_000)
        run { resume() }
        pass(5_000)
        player.hold(true)
        assertEquals(Paused, state)
        pass(60_000)
        player.hold(false)
        assertEquals(Playing, state)
        pass(5_000)
        assertEquals(1, player.opens.size)

        player.hasVideo = false
        run { play(channel("radio")) }
        pass(60_000)
        assertEquals(listOf("1", "radio"), opened)
    }

    @Test fun no_pictures_are_expected_without_a_surface() = test {
        run { play(channel()) }
        pass(5_000)
        player.hasSurface = false
        pass(60_000)
        player.hasSurface = true
        pass(5_000)
        assertEquals(1, player.opens.size)
    }

    @Test fun a_stream_that_never_showed_a_picture_is_not_frozen() = test {
        player.framesMove = false
        run { play(channel()) }
        pass(60_000)
        assertEquals(1, player.opens.size)
    }

    @Test fun a_few_pictures_are_enough() = test {
        run { play(channel()) }
        pass(1_000)
        repeat(10) {
            player.framesMove = false
            pass(6_000)
            player.framesMove = true
            pass(1_000)
        }
        assertEquals(1, player.opens.size)
    }

    @Test fun an_opening_that_takes_too_long_is_tried_again() = test {
        player.onOpen = {}
        run { play(channel()) }
        pass(14_000)
        assertEquals(Opening(0), state)
        assertTrue(player.isOpen)
        pass(1_000)
        assertEquals(Opening(1), state)
        assertFalse(player.isOpen)
    }

    @Test fun ended_live_stream_reconnects() = test {
        run { play(channel()) }
        pass(20_000)
        player.send(StreamEvent.Ended)
        assertEquals(Opening(1), state)
        pass(1_000)
        assertEquals(Playing, state)
    }

    @Test fun stalled_movie_keeps_position() = test {
        run { play(movie) }
        pass(30_000)
        player.buffer()
        pass(19_000)
        assertEquals(1, player.opens.size)
        pass(3_000)
        assertEquals(listOf(0L, 30_000L), player.opens.map { it.startMs })
    }

    @Test fun a_movie_with_a_still_picture_goes_on() = test {
        run { play(movie) }
        pass(5_000)
        player.framesMove = false
        pass(60_000)
        assertEquals(1, player.opens.size)
    }

    @Test fun a_finished_movie_ends_and_can_start_over() = test {
        run { play(movie, startMs = 5_000) }
        pass(20_000)
        player.send(StreamEvent.Ended)
        assertEquals(Ended, state)
        assertFalse(player.isOpen)
        pass(60_000)
        run { resume() }
        assertEquals(Playing, state)
        assertEquals(0L, player.opens.last().startMs)
    }

    // Network

    @Test fun network_return_retries_at_once() = test {
        run { play(channel()) }
        pass(20_000)
        player.onOpen = { player.fail(UNREACHABLE) }
        player.fail(UNREACHABLE)
        pass(8_000)
        assertEquals(Opening(4), state)
        player.onOpen = { player.ready() }
        run { networkReturned() }
        assertEquals(Playing, state)

        player.onOpen = { player.fail(UNREACHABLE) }
        player.fail(UNREACHABLE)
        pass(60_000)
        assertEquals(Failed(LOST), state)
        val failed = player.opens.size
        run { networkReturned() }
        assertEquals(failed + 1, player.opens.size)
        pass(60_000)
        assertEquals("a whole new series", failed + 6, player.opens.size)
    }

    @Test fun network_return_reopens_a_stream_that_waits() = test {
        run { play(channel()) }
        pass(5_000)
        player.buffer()
        pass(1_000)
        run { networkReturned() }
        pass(300)
        assertEquals(2, player.opens.size)
        assertEquals(Playing, state)
    }

    @Test fun network_change_leaves_a_playing_stream_alone_until_it_breaks() = test {
        run { play(channel()) }
        pass(60_000)
        run { networkReturned() }
        pass(1_000)
        assertEquals(1, player.opens.size)
        player.fail(UNREACHABLE)
        pass(300)
        assertEquals(Playing, state)
        assertEquals(2, player.opens.size)
    }

    @Test fun network_change_does_not_wait_for_the_whole_stall_limit() = test {
        run { play(channel()) }
        pass(60_000)
        run { networkReturned() }
        player.buffer()
        pass(3_300)
        assertEquals(2, player.opens.size)
    }

    @Test fun network_return_does_nothing_while_away_or_paused() = test {
        run { play(channel()) }
        run { appLeft() }
        run { networkReturned() }
        pass(10_000)
        assertEquals(1, player.opens.size)
        run { appReturned() }
        run { pause() }
        run { networkReturned() }
        pass(10_000)
        assertEquals(2, player.opens.size)
    }

    // Leaving

    @Test fun leaving_app_stops_live_and_pauses_movie() = test {
        run { play(channel()) }
        pass(5_000)
        run { appLeft() }
        assertFalse(player.isOpen)
        assertEquals(Paused, state)
        pass(60_000)
        run { appReturned() }
        assertEquals(Playing, state)
        assertEquals(listOf("1", "1"), opened)

        run { play(movie) }
        pass(10_300)
        run { appLeft() }
        assertEquals(Paused, state)
        assertTrue(player.isOpen)
        pass(59_000)
        assertTrue(player.isOpen)
        pass(1_000)
        assertFalse(player.isOpen)
        run { appReturned() }
        pass(5_000)
        assertEquals(Paused, state)
        run { resume() }
        assertEquals(Playing, state)
        assertEquals(10_000L, player.opens.last().startMs)
    }

    @Test fun a_movie_that_is_returned_to_soon_keeps_its_connection() = test {
        run { play(movie) }
        run { appLeft() }
        pass(30_000)
        run { appReturned() }
        pass(60_000)
        run { resume() }
        assertEquals(Playing, state)
        assertEquals(1, player.opens.size)
    }

    @Test fun picture_in_picture_goes_on() = test {
        run { play(channel()) }
        run { setPictureInPicture(true) }
        run { appLeft() }
        pass(60_000)
        assertEquals(Playing, state)
        player.fail(UNREACHABLE)
        run { networkReturned() }
        pass(300)
        assertEquals(Playing, state)
        // Its window was closed.
        run { setPictureInPicture(false) }
        assertFalse(player.isOpen)
    }

    @Test fun a_channel_paused_before_leaving_stays_paused() = test {
        run { play(channel()) }
        run { pause() }
        run { appLeft() }
        assertFalse(player.isOpen)
        run { appReturned() }
        pass(1_000)
        assertEquals(Paused, state)
        run { resume() }
        assertEquals(Playing, state)
    }

    @Test fun nothing_opens_while_away() = test {
        run { appLeft() }
        run { play(channel()) }
        pass(1_000)
        assertEquals(0, player.opens.size)
        run { appReturned() }
        assertEquals(Playing, state)
    }

    @Test fun a_channel_that_failed_opens_on_return() = test {
        player.onOpen = { player.fail(UNREACHABLE) }
        run { play(channel()) }
        pass(60_000)
        run { appLeft() }
        player.onOpen = { player.ready() }
        run { appReturned() }
        assertEquals(Playing, state)
    }

    // Pausing and position

    @Test fun pausing_by_the_system_is_a_pause() = test {
        run { play(channel()) }
        player.send(StreamEvent.PausedBySystem)
        assertEquals(Paused, state)
        pass(60_000)
        run { resume() }
        assertEquals(Playing, state)
        assertEquals("resume", player.log.last())
    }

    @Test fun a_paused_movie_that_loses_its_connection_waits_for_the_person() = test {
        run { play(movie) }
        pass(10_000)
        run { pause() }
        player.fail(UNREACHABLE)
        pass(60_000)
        assertEquals(Paused, state)
        assertEquals(1, player.opens.size)
        run { resume() }
        assertEquals(10_000L, player.opens.last().startMs)
    }

    @Test fun counts_only_real_playing_time() = test {
        run { play(movie) }
        pass(4_000)
        run { pause() }
        pass(20_000)
        run { resume() }
        pass(2_000)
        player.buffer()
        pass(5_000)
        player.ready()
        pass(1_000)
        run { seekTo(500_000) }
        pass(2_000)
        assertEquals(9_000L, controller.progress.value.playedMs)
        assertEquals(502_000L, controller.progress.value.positionMs)
        player.fail(UNREACHABLE)
        pass(3_000)
        assertEquals("goes on after reconnecting", 11_000L, controller.progress.value.playedMs)
        run { play(channel()) }
        assertEquals(0L, controller.progress.value.playedMs)
    }

    @Test fun live_has_no_duration_and_is_not_seekable() = test {
        player.durationMs = 90_000
        run { play(channel()) }
        pass(1_000)
        assertNull(controller.progress.value.durationMs)
        run { seekTo(50_000) }
        pass(1_000)
        assertEquals(2_000L, controller.progress.value.positionMs)
        run { play(movie) }
        pass(1_300)
        assertEquals(90_000L, controller.progress.value.durationMs)
    }

    @Test fun seeking_while_a_retry_waits_moves_the_start() = test {
        run { play(movie) }
        pass(10_000)
        player.fail(UNREACHABLE)
        run { seekTo(70_000) }
        pass(1_000)
        assertEquals(70_000L, player.opens.last().startMs)
    }

    @Test fun tracks_can_be_chosen() = test {
        run { play(movie) }
        run { choose(TrackKind.TEXT, null) }
        assertEquals("choose TEXT null", player.log.last())
    }

    @Test fun the_login_is_not_shown() {
        val shown = "${channel()} ${Opening(1)} ${Failed(REFUSED)} ${Problem(LOST)}"
        assertFalse(shown.contains("demo") || shown.contains("secret") || shown.contains("example"))
    }
}
