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
        val sound = FakeSound()
        val headphones = FakeHeadphones()
        val controller = PlayerController(player, sound, headphones, scope.backgroundScope) { scope.currentTime }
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

    // Containers

    private enum class Answer { PAGE, PLAYLIST, STREAM }

    /** Fails or opens as the content would. [guess] is what the address looks like. */
    private fun Env.serve(guess: Container, answers: (Int) -> Answer) {
        player.onOpen = {
            when (answers(player.opens.size)) {
                Answer.PAGE ->
                    player.fail(UNSUPPORTED, tryAs = Container.PROGRESSIVE.takeIf { _ -> (it.container ?: guess) == Container.HLS })
                Answer.PLAYLIST ->
                    if ((it.container ?: guess) == Container.HLS) player.ready() else player.fail(UNSUPPORTED, tryAs = Container.HLS)
                Answer.STREAM ->
                    if ((it.container ?: guess) == Container.PROGRESSIVE) player.ready() else player.fail(UNSUPPORTED, tryAs = Container.PROGRESSIVE)
            }
        }
    }

    @Test fun another_container_is_not_an_attempt_and_is_kept_once_it_works() = test {
        serve(Container.PROGRESSIVE) { Answer.PLAYLIST }
        run { play(channel()) }
        assertEquals(Opening(0), state)
        pass(300)
        assertEquals(Playing, state)
        pass(1_000)
        player.fail(UNREACHABLE)
        pass(1_000)
        assertEquals(Playing, state)
        assertEquals(listOf(null, Container.HLS, Container.HLS), player.opens.map { it.container })
    }

    @Test fun one_bad_first_answer_does_not_change_the_container() = test {
        serve(Container.HLS) { if (it == 1) Answer.PAGE else Answer.PLAYLIST }
        run { play(channel()) }
        pass(300)
        assertEquals(Opening(1), state)
        pass(1_000)
        assertEquals(Playing, state)
        assertEquals(listOf(null, Container.PROGRESSIVE, null), player.opens.map { it.container })
    }

    @Test fun one_bad_answer_after_a_drop_does_not_change_the_container() {
        for ((guess, good) in listOf(Container.HLS to Answer.PLAYLIST, Container.PROGRESSIVE to Answer.STREAM)) test {
            val bad = if (guess == Container.HLS) Answer.PAGE else Answer.PLAYLIST
            serve(guess) { if (it == 2) bad else good }
            run { play(channel()) }
            pass(20_000)
            player.fail(UNREACHABLE)
            // The second open is bad, and so is what is tried instead of it.
            pass(10_000)
            assertEquals(Playing, state)
            assertEquals(listOf(null, null, other(guess), null), player.opens.map { it.container })
        }
    }

    private fun other(container: Container) = Container.entries.single { it != container }

    @Test fun a_container_that_worked_survives_a_bad_answer_too() = test {
        serve(Container.PROGRESSIVE) { if (it == 3) Answer.PAGE else Answer.PLAYLIST }
        run { play(channel()) }
        pass(20_000)
        player.fail(UNREACHABLE)
        pass(10_000)
        assertEquals(Playing, state)
        assertEquals(Container.HLS, player.opens.last().container)
    }

    @Test fun an_address_that_is_always_wrong_fails_after_the_usual_attempts() {
        for (guess in Container.entries) test {
            player.onOpen = { player.fail(UNSUPPORTED, tryAs = other(it.container ?: guess)) }
            run { play(channel()) }
            pass(60_000)
            assertEquals(Failed(UNSUPPORTED), state)
            assertEquals("six attempts with one more try each", 12, player.opens.size)
            pass(600_000)
            assertEquals(12, player.opens.size)
        }
    }

    @Test fun a_new_series_starts_from_the_address_again() = test {
        serve(Container.PROGRESSIVE) { if (it <= 2) Answer.PLAYLIST else Answer.STREAM }
        run { play(channel()) }
        pass(1_000)
        player.fail(UNREACHABLE)
        run { retry() }
        pass(300)
        assertEquals(Playing, state)
        assertNull(player.opens.last().container)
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

    @Test fun one_picture_and_then_only_sound_plays_on() = test {
        player.framesMove = false
        player.onOpen = { player.ready(); player.picture() }
        run { play(channel()) }
        pass(600_000)
        assertEquals(Playing, state)
        assertEquals("opened again twice, then left alone", 3, player.opens.size)
        assertTrue(seen.none { it is Failed })
    }

    @Test fun a_picture_every_twelve_seconds_plays_on() = test {
        player.framesMove = false
        player.onOpen = { player.ready(); player.picture() }
        run { play(channel()) }
        repeat(50) {
            pass(12_000)
            if (player.isOpen) player.picture()
        }
        assertEquals(Playing, state)
        assertEquals(3, player.opens.size)
    }

    @Test fun a_channel_whose_picture_moved_is_reopened_for_as_long_as_it_freezes() = test {
        run { play(channel()) }
        pass(20_000)
        // It comes back with one picture each time.
        player.framesMove = false
        player.onOpen = { player.ready(); player.picture() }
        pass(1_800_000)
        val between = openedAt.drop(1).zipWithNext { a, b -> b - a }
        assertTrue("one quick one after the first: $between", between.first() < 15_000)
        assertTrue("then every 30 s: $between", between.drop(1).all { it in 29_000..33_000 })
        assertTrue("$between", between.size > 50)
        assertTrue(seen.none { it is Failed })

        player.onOpen = { player.framesMove = true; player.ready() }
        pass(60_000)
        assertEquals(Playing, state)
        val before = player.opens.size
        pass(3_600_000)
        assertEquals("a moving picture is left alone", before, player.opens.size)

        // It moved for long enough, so the next freeze is quick again.
        player.framesMove = false
        pass(8_000)
        assertEquals(Opening(1), state)
    }

    @Test fun a_channel_whose_picture_moved_and_returns_with_none_is_frozen_too() = test {
        run { play(channel()) }
        pass(20_000)
        player.framesMove = false
        pass(120_000)
        assertTrue("${player.opens.size}", player.opens.size >= 5)
        assertTrue(seen.none { it is Failed })
    }

    /** Shows [refusals] refusals before each opening that works, as when the old connection still counts. */
    private fun Env.freezeWithRefusals(refusals: Int) {
        run { play(channel()) }
        pass(20_000)
        player.framesMove = false
        var left = refusals
        player.onOpen = {
            if (left-- > 0) {
                player.fail(REFUSED)
            } else {
                left = refusals
                player.ready()
                player.picture()
            }
        }
    }

    @Test fun refusals_after_a_picture_freeze_do_not_add_up() {
        for (refusals in 1..3) test {
            freezeWithRefusals(refusals)
            pass(1_800_000)
            assertTrue("$refusals: $state", seen.none { it is Failed })
            // Only those that came through. Between them there was a freeze.
            val worked = player.opens.drop(1).filterIndexed { i, _ -> i % (refusals + 1) == refusals }.map { it.at }
            val between = worked.zipWithNext { a, b -> b - a }
            assertTrue("$refusals: $between", between.size > 40)
            assertTrue("$refusals: $between", between.drop(1).all { it >= 30_000 })

            player.onOpen = { player.framesMove = true; player.ready() }
            pass(60_000)
            assertEquals(Playing, state)
            val opens = player.opens.size
            pass(600_000)
            assertEquals("the picture is back", opens, player.opens.size)
        }
    }

    @Test fun a_server_that_is_dead_after_a_picture_freeze_fails_as_usual() {
        for (refusals in 0..3) test {
            freezeWithRefusals(refusals)
            pass(300_000)
            assertTrue(seen.none { it is Failed })
            while (state != Playing) pass(100)
            val opens = player.opens.size
            player.onOpen = { player.fail(REFUSED) }
            pass(120_000)
            assertEquals(Failed(REFUSED), state)
            assertEquals("the first and five more", opens + 6, player.opens.size)
        }
    }

    @Test fun tapping_or_a_network_change_watches_a_still_picture_again() {
        val again = listOf<PlayerController.() -> Unit>({ play(channel()) }, { networkReturned() })
        for (act in again) test {
            player.framesMove = false
            player.onOpen = { player.ready(); player.picture() }
            run { play(channel()) }
            pass(600_000)
            assertEquals(3, player.opens.size)
            run(act)
            pass(600_000)
            assertEquals(Playing, state)
            assertEquals("twice more", 5, player.opens.size)
        }
    }

    @Test fun tapping_or_a_network_change_does_not_wait_for_the_30_seconds() {
        val again = listOf<PlayerController.() -> Unit>({ play(channel()) }, { networkReturned() })
        for (act in again) test {
            run { play(channel()) }
            pass(20_000)
            player.framesMove = false
            player.onOpen = { player.ready(); player.picture() }
            while (player.opens.size < 3) pass(1_000)
            pass(12_000)
            assertEquals(3, player.opens.size)
            run(act)
            pass(3_000)
            assertEquals(4, player.opens.size)
        }
    }

    @Test fun another_channel_is_watched_from_the_start() = test {
        player.framesMove = false
        player.onOpen = { player.ready(); player.picture() }
        run { play(channel("still")) }
        pass(60_000)
        run { play(channel("2")) }
        pass(60_000)
        assertEquals(3, opened.count { it == "2" })
    }

    @Test fun picture_freezes_do_not_use_up_the_attempts() = test {
        run { play(channel()) }
        repeat(4) {
            player.fail(UNREACHABLE)
            pass(15_000 - 6_000)
        }
        player.framesMove = false
        player.onOpen = { player.ready(); player.picture() }
        pass(600_000)
        assertEquals(Playing, state)
        assertTrue(seen.none { it is Failed })
    }

    @Test fun frozen_time_is_not_playing_time() = test {
        run { play(channel()) }
        pass(3_000)
        player.framesMove = false
        pass(8_000)
        assertEquals(Opening(1), state)
        assertEquals(3_000L, controller.progress.value.playedMs)
        player.framesMove = true
        pass(3_000)
        assertEquals(5_000L, controller.progress.value.playedMs)
    }

    @Test fun frozen_time_does_not_reset_attempts() = test {
        run { play(channel()) }
        player.fail(UNREACHABLE)
        pass(1_000)
        pass(4_000)
        player.framesMove = false
        pass(7_000)
        player.fail(UNREACHABLE)
        assertEquals(Opening(2), state)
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
        pass(9_000)
        run { resume() }
        pass(5_000)
        sound.call()
        assertEquals(Paused, state)
        pass(9_000)
        sound.callEnds()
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

    @Test fun a_movie_is_not_given_up_while_its_index_arrives() = test {
        player.onOpen = {}
        player.bytesPerSecond = 300_000
        run { play(movie) }
        pass(60_000)
        assertEquals(Opening(0), state)
        player.ready()
        pass(1_000)
        assertEquals(Playing, state)
        assertEquals(1, player.opens.size)
    }

    @Test fun a_movie_that_is_opened_again_may_take_as_long() = test {
        run { play(movie) }
        pass(30_000)
        player.onOpen = {}
        player.bytesPerSecond = 300_000
        player.fail(UNREACHABLE)
        pass(60_000)
        assertEquals(Opening(1), state)
        assertEquals(2, player.opens.size)
    }

    @Test fun an_opening_movie_whose_server_falls_silent_is_tried_again() = test {
        player.onOpen = {}
        player.bytesPerSecond = 300_000
        run { play(movie) }
        pass(20_000)
        player.bytesPerSecond = 0
        pass(14_000)
        assertEquals(Opening(0), state)
        pass(1_000)
        assertEquals(Opening(1), state)
    }

    @Test fun a_movie_that_only_trickles_is_given_up_and_can_be_tried_again() = test {
        player.onOpen = {}
        player.bytesPerSecond = 10
        run { play(movie) }
        pass(119_000)
        assertEquals(Opening(0), state)
        pass(1_000)
        assertEquals(Failed(UNREACHABLE), state)
        assertEquals(1, player.opens.size)
        player.onOpen = { player.ready() }
        run { networkReturned() }
        pass(300)
        assertEquals(Playing, state)
    }

    @Test fun a_channel_that_sends_bytes_but_no_picture_is_given_up_as_before() = test {
        player.onOpen = {}
        player.bytesPerSecond = 300_000
        run { play(channel()) }
        pass(15_000)
        assertEquals(Opening(1), state)
        pass(110_000)
        assertEquals(Failed(UNREACHABLE), state)
        assertEquals(6, player.opens.size)
    }

    @Test fun a_movie_that_waits_after_a_jump_goes_on_while_bytes_arrive() {
        for (changesNetwork in listOf(false, true)) test {
            run { play(movie) }
            pass(5_000)
            player.bytesPerSecond = 300_000
            if (changesNetwork) run { networkReturned() }
            run { seekTo(60_000) }
            player.buffer()
            pass(60_000)
            assertEquals(1, player.opens.size)
            player.bytesPerSecond = 0
            pass(22_000)
            assertEquals(2, player.opens.size)
        }
    }

    @Test fun a_movie_that_stands_still_with_enough_to_play_is_opened_again() = test {
        run { play(movie) }
        pass(5_000)
        player.bytesPerSecond = 300_000
        player.positionMoves = false
        pass(20_000)
        assertEquals(Opening(1), state)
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

    @Test fun length_and_seeking_stay_known_while_a_movie_is_opened_again() = test {
        player.durationMs = 90_000
        run { play(movie) }
        pass(2_000)
        assertEquals(90_000L to true, controller.progress.value.let { it.durationMs to it.canSeek })

        player.onOpen = {
            player.durationMs = null
            player.canSeek = false
        }
        player.fail(UNREACHABLE)
        pass(3_000)
        assertTrue("$state", state is Opening)
        assertEquals(90_000L to true, controller.progress.value.let { it.durationMs to it.canSeek })

        run { play(channel()) }
        assertEquals(Progress(), controller.progress.value)
        player.onOpen = { player.ready() }
        player.canSeek = true
        pass(5_000)
        assertFalse("Live has no place to go to", controller.progress.value.canSeek)
    }

    @Test fun a_movie_that_can_only_be_read_from_the_start_begins_there() = test {
        player.onOpen = { if (it.startMs > 0) player.send(StreamEvent.Failed(Problem(UNSUPPORTED, onlyFromStart = true))) else player.ready() }
        run { play(movie, startMs = 60_000) }
        pass(1_000)
        assertEquals(Playing, state)
        assertEquals(listOf(60_000L, 0L), player.opens.map { it.startMs })
        assertEquals(1, player.mostOpen)
    }

    @Test fun one_that_needs_its_end_first_fails_at_once() = test {
        player.onOpen = { player.send(StreamEvent.Failed(Problem(UNSUPPORTED, onlyFromStart = true))) }
        run { play(movie, startMs = 60_000) }
        pass(1_000)
        assertEquals(Failed(UNSUPPORTED), state)
        assertEquals(2, player.opens.size)
    }

    @Test fun one_that_looks_at_its_end_is_tried_again_from_the_start() = test {
        player.onOpen = { if (player.opens.size == 1) player.send(StreamEvent.Failed(Problem(UNSUPPORTED, onlyFromStart = true))) else player.ready() }
        run { play(movie) }
        pass(1_000)
        assertEquals(Playing, state)
        assertEquals(2, player.opens.size)
    }

    @Test fun a_movie_that_cannot_seek_stays_where_it_is() = test {
        player.canSeek = false
        run { play(movie) }
        pass(5_000)
        run { seekTo(60_000) }
        pass(1_000)
        assertEquals(6_000L, controller.progress.value.positionMs)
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

    @Test fun a_movie_that_ends_far_too_early_was_cut_off() = test {
        player.durationMs = 6_000_000
        run { play(movie, startMs = 600_000) }
        pass(20_000)
        player.send(StreamEvent.Ended)
        assertEquals(Opening(1), state)
        pass(1_000)
        assertEquals(Playing, state)
        assertEquals(620_000L, player.opens.last().startMs)

        // It ends there every time.
        player.onOpen = { player.ready(); player.send(StreamEvent.Ended) }
        player.send(StreamEvent.Ended)
        pass(120_000)
        assertEquals(Failed(LOST), state)
        val tries = player.opens.size
        pass(600_000)
        assertEquals("It does not go on for ever", tries, player.opens.size)
        player.onOpen = { player.ready() }
        run { retry() }
        pass(1_000)
        assertTrue("${player.opens.last().startMs}", player.opens.last().startMs in 620_000L..622_000L)
    }

    @Test fun a_movie_that_ends_in_its_credits_has_ended() = test {
        player.durationMs = 6_000_000
        run { play(movie, startMs = 5_700_000) }
        pass(1_000)
        player.send(StreamEvent.Ended)
        assertEquals(Ended, state)
    }

    /** It would play the beginning again and again. */
    @Test fun a_cut_off_movie_that_cannot_seek_is_not_started_over() = test {
        player.durationMs = 6_000_000
        player.canSeek = false
        run { play(movie) }
        pass(600_000)
        player.send(StreamEvent.Ended)
        assertEquals(Failed(LOST), state)
        pass(60_000)
        assertEquals(1, player.opens.size)
    }

    /** Media3 doesn't tell: it lets the time run on over the last picture, up to the length. */
    @Test fun a_movie_whose_data_is_over_too_early_was_cut_off() = test {
        player.durationMs = 6_000_000
        run { play(movie, startMs = 600_000) }
        pass(20_000)
        player.isOver = true
        pass(1_000)
        assertEquals(Opening(1), state)
        pass(1_000)
        assertEquals(Playing, state)
        assertTrue("${player.opens.last().startMs}", player.opens.last().startMs in 620_000L..622_000L)

        // It is over there every time.
        player.onOpen = { player.ready(); player.isOver = true }
        player.isOver = true
        pass(120_000)
        assertEquals(Failed(LOST), state)
        assertFalse("It is not over", Ended in seen)
    }

    @Test fun one_that_cannot_seek_is_not_started_over_then() = test {
        player.durationMs = 6_000_000
        player.canSeek = false
        run { play(movie) }
        pass(600_000)
        player.isOver = true
        pass(1_000)
        assertEquals(Failed(LOST), state)
        pass(60_000)
        assertEquals(1, player.opens.size)
    }

    @Test fun data_that_is_over_in_the_credits_or_without_a_length_is_left_alone() = test {
        player.durationMs = 6_000_000
        run { play(movie, startMs = 5_700_000) }
        player.isOver = true
        pass(5_000)
        assertEquals(Playing, state)
        player.durationMs = null
        run { play(movie.copy(key = "n")) }
        player.isOver = true
        pass(5_000)
        assertEquals(Playing, state)
    }

    /** The player asks for the rest, and gets everything from the start again. */
    @Test fun a_movie_that_cannot_seek_is_not_started_over_when_the_rest_is_missing() = test {
        player.canSeek = false
        run { play(movie) }
        pass(600_000)
        player.send(StreamEvent.Failed(Problem(UNSUPPORTED, onlyFromStart = true)))
        assertEquals(Failed(LOST), state)
        pass(60_000)
        assertEquals(1, player.opens.size)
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

    @Test fun a_confirmed_network_helps_what_failed_but_not_what_is_opening() = test {
        player.onOpen = { player.fail(UNREACHABLE) }
        run { play(channel()) }
        pass(3_500)
        player.onOpen = {}
        run { networkConfirmed() }
        assertEquals(4, player.opens.size)
        run { networkConfirmed() }
        pass(1_000)
        assertEquals("already opening", 4, player.opens.size)

        player.onOpen = { player.fail(UNREACHABLE) }
        player.fail(UNREACHABLE)
        pass(60_000)
        assertEquals(Failed(UNREACHABLE), state)
        player.onOpen = { player.ready() }
        run { networkConfirmed() }
        assertEquals(Playing, state)
        val opens = player.opens.size
        run { networkConfirmed() }
        pass(20_000)
        assertEquals(opens, player.opens.size)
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

    // Calls and other apps

    @Test fun a_movie_goes_on_after_a_long_call() = test {
        run { play(movie) }
        pass(20_000)
        sound.call()
        assertEquals(Paused, state)
        assertEquals("pause", player.log.last())
        pass(1_200_000)
        sound.callEnds()
        assertEquals(Playing, state)
        assertEquals("resume", player.log.last())
        assertEquals(1, player.opens.size)
    }

    @Test fun a_live_channel_that_rests_for_ten_seconds_lets_its_connection_go() {
        val rests = listOf<Pair<Env.() -> Unit, Env.() -> Unit>>(
            Pair({ run { pause() } }, { run { resume() } }),
            Pair({ sound.call() }, { sound.callEnds() }),
            // Paused in the middle of a call: the time counts from the start of the call.
            Pair({ sound.call(); pass(5_000); run { pause() } }, { sound.callEnds(); run { resume() } }),
        )
        for ((rest, goOn) in rests) {
            test {
                run { play(channel()) }
                pass(20_000)
                val from = scope.currentTime
                rest()
                pass(9_900 - (scope.currentTime - from))
                assertTrue(player.isOpen)
                assertEquals(Paused, state)
                pass(100)
                assertFalse(player.isOpen)
                assertEquals(Paused, state)
                pass(1_200_000)
                assertEquals("nothing opens meanwhile", 1, player.opens.size)
                goOn()
                pass(300)
                assertEquals(Playing, state)
                assertEquals(2, player.opens.size)
            }
            test {
                run { play(channel()) }
                pass(20_000)
                val from = scope.currentTime
                rest()
                pass(9_000 - (scope.currentTime - from))
                goOn()
                assertEquals(Playing, state)
                pass(60_000)
                assertEquals("it used its buffer", 1, player.opens.size)
                assertTrue(player.isOpen)
            }
        }
    }

    @Test fun a_paused_movie_keeps_its_connection() = test {
        run { play(movie) }
        pass(20_000)
        run { pause() }
        pass(1_200_000)
        run { resume() }
        assertEquals(Playing, state)
        assertEquals(1, player.opens.size)
    }

    // The sound is taken for a moment and never given back.

    private val taps = mapOf<String, PlayerController.() -> Unit>(
        "resume" to { resume() },
        "same" to { play(channel()) },
        "other" to { play(channel("2")) },
        "retry" to { retry() },
    )

    @Test fun a_tap_asks_for_the_sound_again() {
        for ((name, tap) in taps) for (restMs in listOf(5_000L, 60_000L)) test {
            run { play(channel()) }
            pass(20_000)
            sound.call()
            sound.answer = FocusAnswer.GRANTED
            pass(restMs)
            run { networkReturned() }
            run { networkConfirmed() }
            pass(1_000)
            assertEquals("the network does not ask", 1, sound.requests)
            assertEquals(Paused, state)
            run(tap)
            pass(300)
            assertEquals(name, Playing, state)
            assertEquals(name, 2, sound.requests)
            assertTrue(sound.isHeld)
        }
    }

    @Test fun a_tap_during_a_real_call_waits_for_its_end() {
        for ((name, tap) in taps) for (restMs in listOf(5_000L, 60_000L)) test {
            run { play(channel()) }
            pass(20_000)
            sound.call()
            pass(restMs)
            run(tap)
            pass(60_000)
            assertEquals(name, 2, sound.requests)
            assertEquals(name, Paused, state)
            assertEquals(name, 1, player.opens.size)
            sound.callEnds()
            pass(300)
            assertEquals(name, Playing, state)
        }
    }

    @Test fun a_tap_that_is_refused_is_a_pause_and_the_next_one_asks_again() {
        for ((name, tap) in taps) for (restMs in listOf(5_000L, 60_000L)) test {
            run { play(channel()) }
            pass(20_000)
            sound.call()
            sound.answer = FocusAnswer.REFUSED
            pass(restMs)
            run(tap)
            pass(60_000)
            assertEquals(name, 2, sound.requests)
            assertEquals(name, Paused, state)
            assertFalse(name, player.isOpen)
            sound.answer = FocusAnswer.GRANTED
            run(tap)
            pass(300)
            assertEquals(name, 3, sound.requests)
            assertEquals(name, Playing, state)
        }
    }

    @Test fun a_tap_gives_all_the_attempts_again() {
        val taps = listOf<Env.() -> Unit>(
            { run { play(channel()) } },
            { run { pause() }; run { resume() } },
            { sound.call(); sound.callEnds() },
        )
        for (tap in taps) test {
            // Only the sixth and last opening works, and then that one dies too.
            player.onOpen = { if (player.opens.size == 6) player.ready() else player.fail(UNREACHABLE) }
            run { play(channel()) }
            while (state != Playing) pass(100)
            assertEquals(6, player.opens.size)
            player.positionMoves = false
            tap()
            player.onOpen = { player.positionMoves = true; player.ready() }
            pass(20_000)
            assertEquals(Playing, state)
        }
    }

    // Headphones

    @Test fun unplugging_headphones_pauses_whatever_was_going_on() {
        val before = mapOf<String, Env.() -> Unit>(
            "playing" to {},
            "between two tries" to { player.fail(UNREACHABLE) },
            "opening" to { player.onOpen = {}; player.fail(UNREACHABLE); pass(1_500) },
            "a call" to { sound.call() },
            "a drop during a call" to { sound.call(); player.fail(UNREACHABLE) },
            "a call that covers the app" to { sound.call(); run { appLeft() } },
        )
        for ((name, happens) in before) test {
            run { play(channel()) }
            pass(20_000)
            happens()
            headphones.unplug()
            assertEquals(name, Paused, state)
            assertFalse(name, headphones.isWatched)
            player.onOpen = { player.ready() }
            sound.callEnds()
            run { appReturned() }
            run { networkReturned() }
            pass(60_000)
            assertEquals(name, Paused, state)
            run { resume() }
            pass(300)
            assertEquals(name, Playing, state)
            assertTrue(name, headphones.isWatched)
        }
    }

    @Test fun after_unplugging_headphones_a_failed_channel_does_not_return_by_itself() = test {
        player.onOpen = { player.fail(UNREACHABLE) }
        run { play(channel()) }
        pass(60_000)
        assertEquals(Failed(UNREACHABLE), state)
        headphones.unplug()
        assertEquals("the error stays", Failed(UNREACHABLE), state)
        player.onOpen = { player.ready() }
        run { networkReturned() }
        pass(60_000)
        assertEquals(Failed(UNREACHABLE), state)
        run { retry() }
        pass(300)
        assertEquals(Playing, state)
    }

    @Test fun a_failed_channel_has_nothing_to_pause() = test {
        player.onOpen = { player.fail(UNREACHABLE) }
        run { play(channel()) }
        pass(60_000)
        run { pause() }
        assertEquals(Failed(UNREACHABLE), state)
        assertTrue(headphones.isWatched)
        player.onOpen = { player.ready() }
        run { networkReturned() }
        pass(300)
        assertEquals(Playing, state)
    }

    @Test fun it_knows_whether_the_channel_has_played() = test {
        val hasPlayed = { controller.hasPlayed.value }
        player.onOpen = { player.fail(UNREACHABLE) }
        run { play(channel("1")) }
        pass(2_000)
        assertFalse(hasPlayed())
        player.onOpen = { player.ready() }
        pass(10_000)
        assertTrue(hasPlayed())
        player.onOpen = {}
        run { player.fail(UNREACHABLE) }
        assertTrue(hasPlayed())
        run { play(channel("2")) }
        assertFalse(hasPlayed())
    }

    @Test fun headphones_are_watched_only_while_something_is_meant_to_play() = test {
        assertFalse(headphones.isWatched)
        run { play(movie) }
        assertTrue(headphones.isWatched)
        run { pause() }
        assertFalse(headphones.isWatched)
        run { resume() }
        assertTrue(headphones.isWatched)
        player.send(StreamEvent.Ended)
        assertFalse(headphones.isWatched)
        run { retry() }
        pass(300)
        assertTrue(headphones.isWatched)
        player.fail(UNSUPPORTED, forGood = true)
        assertFalse(headphones.isWatched)
        run { play(channel()) }
        assertTrue(headphones.isWatched)
        run { stop() }
        assertFalse(headphones.isWatched)
    }

    @Test fun a_stream_that_drops_during_a_call_opens_after_it() {
        for (item in listOf(channel(), movie)) test {
            run { play(item) }
            pass(20_000)
            sound.call()
            player.fail(UNREACHABLE)
            assertEquals(Paused, state)
            pass(1_200_000)
            run { networkReturned() }
            pass(1_000)
            assertEquals("nothing opens during the call", 1, player.opens.size)
            sound.callEnds()
            pass(300)
            assertEquals(Playing, state)
            assertEquals(if (item.isLive) 0L else 20_000L, player.opens.last().startMs)
        }
    }

    @Test fun a_call_during_a_retry_stops_it_until_the_end() = test {
        run { play(channel()) }
        pass(20_000)
        player.fail(UNREACHABLE)
        sound.call()
        pass(60_000)
        assertEquals(1, player.opens.size)
        sound.callEnds()
        pass(300)
        assertEquals(Playing, state)
    }

    @Test fun pausing_before_or_during_a_call_stays_a_pause() {
        test {
            run { play(channel()) }
            run { pause() }
            sound.call()
            sound.callEnds()
            pass(60_000)
            assertEquals(Paused, state)
        }
        test {
            run { play(channel()) }
            sound.call()
            run { pause() }
            sound.callEnds()
            pass(60_000)
            assertEquals(Paused, state)
            assertFalse(sound.isHeld)
        }
    }

    @Test fun after_another_app_took_over_the_person_resumes() = test {
        run { play(channel()) }
        sound.taken()
        assertEquals(Paused, state)
        pass(600_000)
        assertEquals(Paused, state)
        run { resume() }
        assertEquals(Playing, state)
        assertEquals(2, sound.requests)
    }

    @Test fun what_is_chosen_during_a_call_opens_after_it() = test {
        sound.answer = FocusAnswer.LATER
        run { play(channel()) }
        pass(60_000)
        assertEquals(Paused, state)
        assertEquals(0, player.opens.size)
        sound.callEnds()
        pass(0)
        assertEquals(Playing, state)
    }

    @Test fun a_refused_sound_is_a_pause() = test {
        sound.answer = FocusAnswer.REFUSED
        run { play(channel()) }
        pass(60_000)
        assertEquals(Paused, state)
        assertEquals(0, player.opens.size)
        sound.answer = FocusAnswer.GRANTED
        run { resume() }
        assertEquals(Playing, state)
    }

    @Test fun a_call_that_covers_the_app_is_not_a_pause() {
        for (item in listOf(channel(), movie)) test {
            run { play(item) }
            pass(10_000)
            sound.call()
            run { appLeft() }
            pass(600_000)
            sound.callEnds()
            pass(1_000)
            assertEquals("not while nobody looks", 1, player.opens.size)
            assertEquals(Paused, state)
            run { appReturned() }
            pass(300)
            assertEquals(Playing, state)
        }
    }

    @Test fun returning_during_a_call_waits_for_its_end() = test {
        run { play(channel()) }
        sound.call()
        run { appLeft() }
        run { appReturned() }
        pass(10_000)
        assertEquals(1, player.opens.size)
        sound.callEnds()
        pass(0)
        assertEquals(Playing, state)
    }

    @Test fun the_sound_is_kept_while_reconnecting_and_let_go_when_done() = test {
        run { play(channel()) }
        player.fail(UNREACHABLE)
        assertTrue(sound.isHeld)
        pass(1_000)
        assertEquals(1, sound.requests)
        run { stop() }
        assertFalse(sound.isHeld)
    }

    // Pausing and position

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

    @Test fun tapping_a_failed_movie_goes_on_from_its_place() = test {
        run { play(movie) }
        pass(30_000)
        player.onOpen = { player.fail(UNREACHABLE) }
        player.fail(UNREACHABLE)
        pass(60_000)
        assertEquals(Failed(LOST), state)
        run { play(movie) }
        assertEquals(30_000L, player.opens.last().startMs)
        pass(60_000)
        run { play(movie, startMs = 0) }
        assertEquals(0L, player.opens.last().startMs)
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
