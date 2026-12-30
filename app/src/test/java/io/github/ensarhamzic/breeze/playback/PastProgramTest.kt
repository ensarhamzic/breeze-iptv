package io.github.ensarhamzic.breeze.playback

import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.playback.FailReason.LOST
import io.github.ensarhamzic.breeze.playback.FailReason.REFUSED
import io.github.ensarhamzic.breeze.playback.FailReason.UNREACHABLE
import io.github.ensarhamzic.breeze.playback.FailReason.UNSUPPORTED
import io.github.ensarhamzic.breeze.playback.PlayState.Ended
import io.github.ensarhamzic.breeze.playback.PlayState.Failed
import io.github.ensarhamzic.breeze.playback.PlayState.Opening
import io.github.ensarhamzic.breeze.playback.PlayState.Paused
import io.github.ensarhamzic.breeze.playback.PlayState.Playing
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MINUTE = 60_000L
private val START = Instant.parse("2027-01-15T20:00:00Z").toEpochMilli()

/** How [PlayerController] plays a program from the archive of a channel. */
@OptIn(ExperimentalCoroutinesApi::class)
class PastProgramTest {
    private class Env(val scope: TestScope, sinceStart: Long) {
        val player = FakePlayer { scope.currentTime }
        val sound = FakeSound()
        val began = START + sinceStart
        val controller = PlayerController(
            player, sound, FakeHeadphones(), scope.backgroundScope, wallClock = { began + scope.currentTime },
        ) { scope.currentTime }
        val state get() = controller.state.value
        val progress get() = controller.progress.value

        /** What each opening asked the server for: the length in minutes and the time. */
        val asked get() = player.opens.map { open ->
            open.item.url.let { if ("timeshift.php" in it) "php " + it.substringAfter("start=") else it.substringAfter("/secret/").substringBeforeLast('/') }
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

    /** The program is long over, unless something else is said. */
    private fun test(sinceStart: Long = 600 * MINUTE, block: Env.() -> Unit) = runTest { Env(this, sinceStart).block() }

    private val urls = StreamUrls(Source.Xtream(XtreamLogin("http://example.test:8080", "demo", "secret")))

    private fun program(start: Long = START, minutes: Long = 60, key: String = "1") = Playable(
        1, ItemType.LIVE, key, title = "One", url = "http://example.test:8080/demo/secret/$key.ts",
        past = Past(start, start + minutes * MINUTE, "News", xtreamCatchUp(urls, key, ZoneOffset.UTC)),
    )

    private val channel = program().copy(past = null)

    @Test fun it_plays_like_a_movie_of_its_own_length() = test {
        player.durationMs = 61 * MINUTE
        run { play(program()) }
        pass(5_000)
        assertEquals(Playing, state)
        assertEquals(listOf("60/2027-01-15:20-00"), asked)
        assertEquals(Progress(5_000, 60 * MINUTE, 5_000, false, canSeek = true), progress)
    }

    @Test fun the_channel_itself_is_another_stream() = test {
        run { play(channel) }
        pass(1_000)
        run { play(program()) }
        pass(1_000)
        run { play(program().copy(title = "Renamed")) }
        run { play(program(START - 60 * MINUTE)) }
        pass(1_000)
        run { play(channel) }
        pass(1_000)
        assertEquals(4, player.opens.size)
        assertEquals(1, player.mostOpen)
        assertEquals(channel.url, player.opens.last().item.url)
        assertFalse(progress.canSeek)
    }

    @Test fun a_program_that_begins_between_minutes_starts_at_its_second() = test {
        run { play(program(START + 20_000)) }
        assertEquals(listOf("61/2027-01-15:20-00"), asked)
        assertEquals("The first 20 seconds belong to the one before", 20_000L, player.opens.single().startMs)
        assertEquals(0L, progress.positionMs)
        pass(3_000)
        assertEquals(3_000L, progress.positionMs)
    }

    @Test fun a_stream_that_can_seek_stays_open() = test {
        player.durationMs = 60 * MINUTE
        run { play(program()) }
        run { seekTo(30 * MINUTE + 5_000) }
        pass(1_000)
        assertEquals(1, player.opens.size)
        assertEquals(30 * MINUTE + 6_000, progress.positionMs)
    }

    @Test fun without_seeking_it_asks_for_a_later_start() = test {
        player.canSeek = false
        run { play(program()) }
        pass(10_000)
        run { seekTo(30 * MINUTE + 5_000) }
        assertEquals("The server knows only minutes", 30 * MINUTE, progress.positionMs)
        assertEquals("Nothing has failed", Opening(0), state)
        assertFalse(player.isOpen)
        pass(300)
        assertEquals(listOf("60/2027-01-15:20-00", "30/2027-01-15:20-30"), asked)
        assertEquals(30 * MINUTE, progress.positionMs)
        run { seekTo(10 * MINUTE + 5_000) }
        pass(300)
        assertEquals("50/2027-01-15:20-10", asked.last())
        assertEquals(1, player.mostOpen)
        assertTrue(progress.canSeek)
    }

    @Test fun many_jumps_ask_only_for_the_last_one() = test {
        player.canSeek = false
        run { play(program()) }
        pass(1_000)
        repeat(5) {
            run { seekTo((it + 1) * 10 * MINUTE) }
            pass(100)
        }
        pass(1_000)
        assertEquals(listOf("60/2027-01-15:20-00", "10/2027-01-15:20-50"), asked)
    }

    @Test fun a_step_ahead_never_leads_back() = test {
        player.canSeek = false
        // The player begins at the beginning of what arrives.
        player.startsAtZero = true
        run { play(program()) }
        pass(30_000)
        run { seekTo(40_000) }
        pass(300)
        assertEquals("59/2027-01-15:20-01", asked.last())
        assertEquals(MINUTE, progress.positionMs)
        pass(5_000)
        run { seekTo(55_000) }
        pass(300)
        assertEquals("60/2027-01-15:20-00", asked.last())
        assertEquals(0L, progress.positionMs)
    }

    @Test fun it_can_be_moved_while_it_is_paused() = test {
        player.canSeek = false
        run { play(program()) }
        run { pause() }
        run { seekTo(20 * MINUTE) }
        pass(5_000)
        assertEquals(Paused, state)
        assertEquals(1, player.opens.size)
        assertEquals(20 * MINUTE, progress.positionMs)
        run { resume() }
        pass(300)
        assertEquals("40/2027-01-15:20-20", asked.last())
        assertEquals(Playing, state)
    }

    @Test fun it_comes_back_where_it_was() = test {
        run { play(program()) }
        pass(10 * MINUTE + 20_000)
        player.fail(UNREACHABLE)
        assertEquals(Opening(1), state)
        assertEquals(10 * MINUTE + 20_000, progress.positionMs)
        pass(1_000)
        assertEquals("50/2027-01-15:20-10", asked.last())
        assertEquals(20_000L, player.opens.last().startMs)
        assertEquals(10 * MINUTE + 20_000, progress.positionMs)
        run { networkReturned() }
        assertEquals(1, player.mostOpen)
    }

    @Test fun a_server_that_sends_everything_is_still_asked_for_the_place() = test {
        run { play(program()) }
        pass(10 * MINUTE + 20_000)
        player.onOpen = {
            if (it.startMs > 0) player.send(StreamEvent.Failed(Problem(UNSUPPORTED, onlyFromStart = true))) else player.ready()
        }
        player.fail(UNREACHABLE)
        player.canSeek = false
        pass(2_000)
        assertEquals(Playing, state)
        assertEquals(listOf("50/2027-01-15:20-10", "50/2027-01-15:20-10"), asked.takeLast(2))
        assertEquals(0L, player.opens.last().startMs)
        // It is not asked in vain again.
        val before = player.opens.size
        run { seekTo(30 * MINUTE + 20_000) }
        pass(300)
        assertEquals(before + 1, player.opens.size)
    }

    // The end

    @Test fun it_ends_when_the_program_does() = test {
        player.durationMs = null
        run { play(program(minutes = 2)) }
        pass(119_000)
        assertEquals(Playing, state)
        pass(2_000)
        assertEquals(Ended, state)
        assertFalse(player.isOpen)
        assertFalse(sound.isHeld)
    }

    @Test fun an_end_a_little_early_is_the_end() = test {
        run { play(program()) }
        pass(59 * MINUTE)
        player.send(StreamEvent.Ended)
        assertEquals(Ended, state)
    }

    @Test fun an_archive_in_pieces_goes_on_with_the_next_one() = test {
        run { play(program()) }
        pass(20 * MINUTE)
        player.send(StreamEvent.Ended)
        assertEquals(Opening(1), state)
        pass(1_000)
        assertEquals("40/2027-01-15:20-20", asked.last())
        assertEquals(Playing, state)
    }

    @Test fun what_ends_twice_at_the_same_place_is_over() = test {
        run { play(program()) }
        pass(20 * MINUTE)
        player.send(StreamEvent.Ended)
        pass(1_000)
        player.send(StreamEvent.Ended)
        assertEquals(Ended, state)
        assertEquals(2, player.opens.size)
    }

    @Test fun an_end_before_the_last_one_is_another_place() = test {
        player.canSeek = false
        player.startsAtZero = true
        run { play(program()) }
        pass(20 * MINUTE + 50_000)
        player.send(StreamEvent.Ended)
        pass(1_000)
        assertEquals("It begins again at the minute", "40/2027-01-15:20-20", asked.last())
        pass(20_000)
        player.send(StreamEvent.Ended)
        assertEquals(Opening(1), state)
        pass(1_000)
        assertEquals(Playing, state)
        assertEquals(1, player.mostOpen)
    }

    @Test fun a_program_that_goes_on_plays_as_far_as_there_is_something() = test(sinceStart = 20 * MINUTE) {
        player.canSeek = false
        run { play(program()) }
        assertEquals("60/2027-01-15:20-00", asked.single())
        run { seekTo(50 * MINUTE) }
        assertEquals("Not after now", 19 * MINUTE, progress.positionMs)
        pass(300)
        assertEquals("41/2027-01-15:20-19", asked.last())
        pass(30_000)
        player.send(StreamEvent.Ended)
        assertEquals("It has caught up with the channel", Ended, state)
    }

    @Test fun an_archive_that_stops_far_behind_the_channel_is_a_lost_connection() = test(sinceStart = 40 * MINUTE) {
        run { play(program()) }
        pass(10 * MINUTE)
        player.send(StreamEvent.Ended)
        pass(1_000)
        assertEquals("It is tried once more", Playing, state)
        player.send(StreamEvent.Ended)
        assertEquals(Failed(LOST), state)
        assertEquals(10 * MINUTE, progress.positionMs)
        assertFalse(player.isOpen)
        assertFalse(sound.isHeld)
        run { retry() }
        pass(1_000)
        assertEquals(Playing, state)
        assertEquals("50/2027-01-15:20-10", asked.last())
    }

    @Test fun an_empty_stream_far_behind_the_channel_is_a_lost_connection() = test(sinceStart = 40 * MINUTE) {
        run { play(program()) }
        pass(10 * MINUTE + 30_000)
        player.onOpen = { player.send(StreamEvent.Ended) }
        player.fail(UNREACHABLE)
        pass(60_000)
        assertEquals(Failed(LOST), state)
        assertEquals(10 * MINUTE + 30_000, progress.positionMs)
        assertEquals("Not again and again", 3, player.opens.size)
        assertEquals(1, player.mostOpen)
    }

    @Test fun it_starts_over_after_the_end() = test {
        run { play(program(minutes = 1)) }
        pass(2 * MINUTE)
        assertEquals(Ended, state)
        run { resume() }
        pass(300)
        assertEquals(Playing, state)
        assertEquals(listOf("1/2027-01-15:20-00", "1/2027-01-15:20-00"), asked)
    }

    // Refused

    @Test fun the_other_address_is_tried_once() = test {
        player.onOpen = { if ("timeshift.php" in it.item.url) player.ready() else player.fail(REFUSED) }
        run { play(program()) }
        pass(300)
        assertEquals(Playing, state)
        assertEquals(listOf("60/2027-01-15:20-00", "php 2027-01-15:20-00&duration=60"), asked)
        assertEquals(listOf("open 1", "stop", "open 1"), player.log)
        // The next one knows which one it is.
        run { play(program(START - 60 * MINUTE)) }
        pass(300)
        assertEquals("php 2027-01-15:19-00&duration=60", asked.last())
        assertEquals(3, player.opens.size)
    }

    @Test fun a_channel_with_one_address_can_come_after_one_with_two() = test {
        player.canSeek = false
        player.onOpen = { if ("/timeshift/" in it.item.url) player.fail(REFUSED) else player.ready() }
        run { play(program()) }
        pass(300)
        assertEquals("php 2027-01-15:20-00&duration=60", asked.last())
        // Of the same list, but with another kind of archive.
        val address = "http://example.test:8080/demo/secret/2.ts"
        val links = CatchUpLinks(urls.hide("$address?utc={utc}"), urls, ZoneOffset.UTC)
        run { play(program(key = "2").copy(past = Past(START, START + 60 * MINUTE, "Other", links))) }
        pass(1_000)
        run { seekTo(30 * MINUTE) }
        pass(300)
        assertEquals(Playing, state)
        assertEquals("$address?utc=${(START + 30 * MINUTE) / 1_000}", player.opens.last().item.url)
        assertEquals(30 * MINUTE, progress.positionMs)
        // The first one still knows its address.
        val before = player.opens.size
        run { play(program(START - 60 * MINUTE)) }
        pass(300)
        assertEquals("php 2027-01-15:19-00&duration=60", asked.last())
        assertEquals(before + 1, player.opens.size)
    }

    /** For some seconds the server still counts the connection that was closed. */
    @Test fun a_busy_server_after_a_drop_is_not_a_program_that_is_gone() = test {
        run { play(program()) }
        pass(10 * MINUTE)
        val until = scope.currentTime + 10_000
        player.onOpen = { if (scope.currentTime < until) player.fail(REFUSED) else player.ready() }
        player.fail(UNREACHABLE)
        pass(9_000)
        assertTrue("$state", state is Opening)
        assertEquals(10 * MINUTE, progress.positionMs)
        pass(7_000)
        assertEquals(Playing, state)
        assertTrue("${progress.positionMs}", progress.positionMs in 10 * MINUTE..10 * MINUTE + 7_000)
        assertEquals("Only the address that worked", 0, asked.count { it.startsWith("php") })
        assertEquals(1, player.mostOpen)
    }

    @Test fun a_busy_server_after_a_jump_is_not_a_program_that_is_gone() = test {
        player.canSeek = false
        run { play(program()) }
        pass(10_000)
        val until = scope.currentTime + 10_000
        player.onOpen = { if (scope.currentTime < until) player.fail(REFUSED) else player.ready() }
        run { seekTo(30 * MINUTE) }
        pass(9_000)
        assertTrue("$state", state is Opening)
        assertEquals(30 * MINUTE, progress.positionMs)
        pass(7_000)
        assertEquals(Playing, state)
        assertEquals("30/2027-01-15:20-30", asked.last())
        assertEquals(1, player.mostOpen)
    }

    @Test fun what_has_played_and_stays_refused_failed_like_any_other_and_keeps_its_place() = test {
        run { play(program()) }
        pass(10 * MINUTE)
        player.onOpen = { player.fail(REFUSED) }
        player.fail(UNREACHABLE)
        pass(60_000)
        assertEquals(Failed(LOST), state)
        assertEquals("All the usual attempts", 6, player.opens.size)
        assertEquals(10 * MINUTE, progress.positionMs)
        player.onOpen = { player.ready() }
        run { retry() }
        pass(300)
        assertEquals(Playing, state)
        assertEquals("50/2027-01-15:20-10", asked.last())
    }

    @Test fun a_page_from_a_busy_server_is_a_lost_connection_for_what_has_played() = test {
        run { play(program()) }
        pass(10 * MINUTE)
        // As in the real player, they are kept for the picture that stays.
        player.tracks.value = listOf(Track("1", TrackKind.AUDIO, null, null, selected = true, playable = true))
        player.onOpen = { player.fail(UNSUPPORTED) }
        player.fail(UNREACHABLE)
        pass(60_000)
        assertEquals(Failed(LOST), state)
        assertEquals(10 * MINUTE, progress.positionMs)
    }

    @Test fun errors_of_the_network_are_no_refusals() = test {
        var attempts = 0
        player.onOpen = { player.fail(if (++attempts <= 3) UNREACHABLE else REFUSED) }
        run { play(program()) }
        // After 0, 1, 3 and 7 seconds. The last one is refused, in both forms.
        pass(7_500)
        assertEquals(5, attempts)
        assertEquals("One refusal does not mean that it is gone", Opening(4), state)
        player.onOpen = { player.ready() }
        pass(8_000)
        assertEquals(Playing, state)
    }

    /** The server can still count the channel that was closed just before. */
    @Test fun a_program_right_after_the_channel_waits_for_a_busy_server() = test {
        run { play(channel) }
        pass(5_000)
        val until = scope.currentTime + 6_000
        player.onOpen = { if (scope.currentTime < until) player.fail(REFUSED) else player.ready() }
        run { play(program()) }
        pass(5_900)
        assertTrue("$state", state is Opening)
        pass(2_500)
        assertEquals(Playing, state)
        assertEquals("The other address is tried once", 1, asked.count { it.startsWith("php") })
        assertEquals(1, player.mostOpen)
    }

    @Test fun a_program_that_stays_refused_is_given_up_after_ten_seconds() = test {
        player.onOpen = { player.fail(REFUSED) }
        run { play(program()) }
        pass(9_900)
        assertTrue("$state", state is Opening)
        pass(300)
        assertEquals(Failed(REFUSED), state)
        assertEquals(1, asked.count { it.startsWith("php") })
        assertFalse(sound.isHeld)
    }

    @Test fun an_address_the_server_does_not_know_is_not_asked_again_while_the_other_is_busy() = test {
        val until = scope.currentTime + 6_000
        player.onOpen = {
            when {
                "/timeshift/" in it.item.url -> player.fail(REFUSED, isMissing = true)
                scope.currentTime < until -> player.fail(REFUSED)
                else -> player.ready()
            }
        }
        run { play(program()) }
        pass(8_000)
        assertEquals(Playing, state)
        assertEquals(1, asked.count { !it.startsWith("php") })
    }

    @Test fun an_address_that_has_worked_is_not_left_for_one_that_is_refused() = test {
        player.onOpen = { if ("/timeshift/" in it.item.url) player.fail(REFUSED, isMissing = true) else player.ready() }
        run { play(program()) }
        pass(3_000)
        assertEquals(Playing, state)

        var misses = 0
        player.onOpen = {
            when {
                "/timeshift/" in it.item.url -> player.fail(REFUSED)
                misses++ == 0 -> player.fail(REFUSED, isMissing = true)
                else -> player.ready()
            }
        }
        run { play(program(START - 60 * MINUTE)) }
        pass(3_000)
        assertEquals(Playing, state)
        assertTrue(asked.last().startsWith("php"))
    }

    @Test fun a_program_that_is_gone_is_refused_soon() = test {
        player.onOpen = { player.fail(REFUSED, isMissing = true) }
        run { play(program()) }
        pass(5_000)
        assertEquals(Failed(REFUSED), state)
        assertEquals(1, asked.count { it.startsWith("php") })
        assertEquals(4, asked.size)
        assertFalse(sound.isHeld)
        // The channel is not affected.
        player.onOpen = { player.ready() }
        run { play(channel) }
        pass(300)
        assertEquals(Playing, state)
        assertEquals(1, player.mostOpen)
    }

    @Test fun a_page_instead_of_a_program_means_that_it_is_gone_too() = test {
        player.onOpen = { player.fail(UNSUPPORTED) }
        run { play(program()) }
        pass(10_500)
        assertEquals(Failed(REFUSED), state)
        assertEquals(1, asked.count { it.startsWith("php") })
    }

    @Test fun what_the_phone_cannot_play_is_not_gone() = test {
        player.onOpen = { player.fail(UNSUPPORTED, forGood = true) }
        run { play(program()) }
        assertEquals(Failed(UNSUPPORTED), state)
        assertEquals(1, asked.size)
    }

    @Test fun a_server_that_does_not_answer_gets_the_usual_attempts() = test {
        player.onOpen = { player.fail(UNREACHABLE) }
        run { play(program()) }
        pass(60_000)
        assertEquals(Failed(UNREACHABLE), state)
        assertEquals(6, asked.size)
        player.onOpen = { player.ready() }
        run { retry() }
        pass(1_000)
        player.onOpen = { player.fail(UNREACHABLE) }
        player.fail(UNREACHABLE)
        pass(60_000)
        assertEquals(Failed(LOST), state)
    }

    @Test fun a_playlist_that_slides_is_measured_by_what_was_played() = test {
        player.slides = true
        player.durationMs = 30_000
        run { play(program()) }
        pass(90_000)
        assertEquals(90_000L, progress.positionMs)
        run { seekTo(20 * MINUTE) }
        pass(300)
        assertEquals("40/2027-01-15:20-20", asked.last())
        assertEquals(20 * MINUTE, progress.positionMs)
    }

    @Test fun the_login_is_not_shown() {
        val shown = "${program()} ${program().past} ${program().past!!.links} ${program().past!!.links.link(0, START, START, START)}"
        assertFalse(shown, listOf("demo", "secret", "example").any { it in shown })
    }
}
