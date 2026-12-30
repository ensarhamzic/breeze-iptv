package io.github.ensarhamzic.breeze.ui.player

import android.os.Looper
import android.os.SystemClock
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.MOVIE
import io.github.ensarhamzic.breeze.data.db.ItemType.SERIES
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.playback.FailReason
import io.github.ensarhamzic.breeze.playback.PlayState
import io.github.ensarhamzic.breeze.playback.StreamEvent
import io.github.ensarhamzic.breeze.ui.NOW
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.movie
import io.github.ensarhamzic.breeze.ui.series
import io.github.ensarhamzic.breeze.ui.waitUntil
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

private const val HOUR_MS = 3_600_000L

/** What the player does with movies and episodes: where they start, what is remembered, and what comes after them. */
@RunWith(RobolectricTestRunner::class)
class WatchVodTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var app: TestApp
    /** Made at its first use, after the playlist: a late "no playlist is active" would close what plays. */
    private val player by lazy { app.player { NOW + SystemClock.uptimeMillis() } }
    private var id = 0L
    private lateinit var film: Item
    private lateinit var show: Item
    private lateinit var episodes: List<Episode>

    @Before fun open() {
        app = TestApp(folder.root)
        app.stream.durationMs = HOUR_MS
        id = app.playlistWith(listOf(channel("1"), movie("m"), series("s")))
        film = movie("m").copy(playlistId = id)
        show = series("s").copy(playlistId = id)
        episodes = listOf(1, 2).map { Episode(id, "s", "e$it", 1, it, "Part $it", "mkv", null) }
        runBlocking { app.db.catalogDao().insertEpisodes(episodes) }
    }

    @After fun close() = app.close()

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun await(what: String, condition: () -> Boolean) = waitUntil(what) {
        pass(20)
        condition()
    }

    private fun awaitOpen(count: Int) = await("stream $count") { app.stream.opens.size == count && app.stream.isOpen }

    private fun stored(item: Item, episode: String = ""): Watch? = runBlocking {
        // Asking for the place waits for what is being written.
        app.tracker.resumeAt(io.github.ensarhamzic.breeze.playback.Playable(id, item.type, item.key, episode, ""))
        app.db.libraryDao().watch(id, item.type, item.key, episode)
    }

    @Test fun a_movie_fills_the_screen_and_starts_at_its_beginning() {
        player.watch(film)
        awaitOpen(1)

        val opened = app.stream.opens.single()
        assertEquals("${app.address}/movie/demo/secret/m.mkv" to 0L, opened.item.url to opened.startMs)
        assertEquals(FullScreen.ASKED, player.screen.fullScreen)
        assertTrue("Only closing leads out", !player.screen.back())
    }

    @Test fun the_place_is_written_every_ten_seconds_and_a_movie_goes_on_there() {
        player.watch(film)
        awaitOpen(1)
        player.controller.seekTo(600_000)
        pass(9_000)
        assertNull(stored(film))
        pass(2_000)
        val first = stored(film)!!.positionMs
        assertTrue("$first", first in 609_000L..612_000L)
        pass(10_000)
        assertTrue(stored(film)!!.positionMs in 619_000L..622_000L)

        pass(5_000)
        player.close()
        val last = stored(film)!!.positionMs
        assertTrue("Leaving writes it too: $last", last in 624_000L..627_000L)

        player.watch(film)
        awaitOpen(2)
        assertEquals(last - 5_000, app.stream.opens.last().startMs)
        player.close()
        player.watch(film, fromStart = true)
        awaitOpen(3)
        assertEquals(0, app.stream.opens.last().startMs)
    }

    @Test fun pausing_and_leaving_the_app_write_the_place() {
        player.watch(film)
        awaitOpen(1)
        player.controller.seekTo(600_000)
        pass(3_000)
        player.togglePlaying()
        val paused = stored(film)!!.positionMs
        assertTrue("$paused", paused in 602_000L..604_000L)

        player.togglePlaying()
        pass(4_000)
        player.controller.appLeft()
        assertTrue(stored(film)!!.positionMs >= paused + 3_000)
    }

    @Test fun opening_alone_is_not_watching() {
        app.stream.onOpen = {}
        player.watch(film)
        await("the attempt") { app.stream.opens.size == 1 }
        pass(1_000)
        player.close()
        assertNull(stored(film))
    }

    @Test fun a_failure_keeps_the_place() {
        player.watch(film)
        awaitOpen(1)
        player.controller.seekTo(600_000)
        pass(5_000)
        app.stream.fail(FailReason.UNSUPPORTED, forGood = true)
        await("the failure") { player.controller.state.value is PlayState.Failed }
        assertTrue(stored(film)!!.positionMs >= 604_000)
    }

    @Test fun a_movie_leads_back_to_its_page_at_the_end() {
        player.watch(film)
        awaitOpen(1)
        pass(2_000)
        app.stream.end()
        await("the end") { player.channel.value == null }
        assertEquals(PlayState.Idle, player.controller.state.value)
        assertNull(player.screen.fullScreen)
        assertEquals(0L, runBlocking { app.tracker.resumeAt(io.github.ensarhamzic.breeze.playback.Playable(id, MOVIE, "m", url = "")) })
        assertTrue(stored(film)!!.let { it.positionMs >= it.durationMs })
    }

    @Test fun a_movie_that_ends_in_the_small_window_stays_there() {
        player.watch(film)
        awaitOpen(1)
        player.screen.isPictureInPicture = true
        app.stream.end()
        pass(5_000)
        assertEquals("m", player.channel.value?.key)
        player.screen.isPictureInPicture = false
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        await("the end") { player.channel.value == null }
    }

    @Test fun the_next_episode_begins_after_ten_seconds() {
        player.watch(show, episodes[0])
        awaitOpen(1)
        assertEquals("${app.address}/series/demo/secret/e1.mkv", app.stream.opens.single().item.url)
        pass(2_000)
        app.stream.end()
        await("the countdown") { player.nextUp.value?.seconds == 10 }
        assertEquals("e2", player.nextUp.value?.episode?.key)
        pass(5_000)
        assertTrue(player.nextUp.value!!.seconds in 4..6)
        assertEquals(1, app.stream.opens.size)
        pass(6_000)
        awaitOpen(2)
        assertEquals("e2", player.episode.value?.key)
        assertEquals("e2", app.stream.opens.last().item.episodeKey)
        assertNull(player.nextUp.value)
        assertEquals(1, app.stream.mostOpen)

        // The last one leads back.
        pass(2_000)
        app.stream.end()
        await("the end") { player.channel.value == null }
    }

    @Test fun the_next_episode_can_be_called_off_or_begun_at_once() {
        player.watch(show, episodes[0])
        awaitOpen(1)
        pass(2_000)
        app.stream.end()
        await("the countdown") { player.nextUp.value != null }
        player.close()
        pass(15_000)
        assertNull(player.nextUp.value)
        assertEquals(1, app.stream.opens.size)
        assertNull(player.channel.value)

        player.watch(show, episodes[0], fromStart = true)
        awaitOpen(2)
        pass(1_000)
        player.playNext()
        await("the next one") { app.stream.opens.size == 3 && app.stream.isOpen }
        assertEquals("e2", app.stream.opens.last().item.episodeKey)
        assertEquals(1, app.stream.mostOpen)
    }

    @Test fun play_in_the_small_window_begins_the_next_episode_at_once() {
        player.watch(show, episodes[0])
        awaitOpen(1)
        pass(2_000)
        player.screen.isPictureInPicture = true
        app.stream.end()
        await("the countdown") { player.nextUp.value != null }
        player.togglePlaying()
        awaitOpen(2)
        assertEquals("e2", app.stream.opens.last().item.episodeKey)
        assertEquals("e2", player.episode.value?.key)
        assertNull(player.nextUp.value)
        pass(15_000)
        assertEquals("Only once", 2, app.stream.opens.size)
    }

    @Test fun play_before_the_countdown_is_there_does_the_same() {
        player.watch(show, episodes[0])
        awaitOpen(1)
        pass(2_000)
        app.stream.end()
        player.togglePlaying()
        awaitOpen(2)
        assertEquals("e2", app.stream.opens.last().item.episodeKey)
    }

    @Test fun what_has_nothing_after_it_starts_over_in_the_small_window() {
        player.watch(film)
        awaitOpen(1)
        player.screen.isPictureInPicture = true
        app.stream.end()
        pass(1_000)
        player.togglePlaying()
        awaitOpen(2)
        assertEquals("m" to 0L, app.stream.opens.last().let { it.item.key to it.startMs })

        player.watch(show, episodes[1])
        awaitOpen(3)
        app.stream.end()
        pass(1_000)
        player.togglePlaying()
        awaitOpen(4)
        assertEquals("e2" to 0L, app.stream.opens.last().let { it.item.episodeKey to it.startMs })
    }

    @Test fun an_end_far_too_early_is_not_the_end() {
        player.watch(show, episodes[0])
        awaitOpen(1)
        player.controller.seekTo(600_000)
        pass(3_000)
        app.stream.send(StreamEvent.Ended)
        awaitOpen(2)
        assertNull(player.nextUp.value)
        assertEquals("e1", player.episode.value?.key)
        assertTrue("${app.stream.opens.last().startMs}", app.stream.opens.last().startMs in 603_000L..604_000L)
        player.close()
        assertTrue(stored(show, "e1")!!.let { it.positionMs in 603_000L..605_000L && it.durationMs == HOUR_MS })
    }

    @Test fun switching_episodes_writes_the_place_in_the_old_one() {
        player.watch(show, episodes[0])
        awaitOpen(1)
        player.controller.seekTo(600_000)
        pass(4_000)
        player.playNext()
        awaitOpen(2)
        assertTrue(stored(show, "e1")!!.positionMs >= 603_000)
        assertNull(stored(show, "e2"))
    }

    @Test fun a_channel_after_a_movie_is_a_channel_again() {
        player.watch(film)
        awaitOpen(1)
        player.close()
        player.open(channel("1").copy(playlistId = id), Shelf.All)
        awaitOpen(2)
        assertTrue(app.stream.opens.last().item.isLive)
        assertNull(player.screen.fullScreen)
        player.screen.enterFullScreen()
        assertTrue("Out of the full screen first", player.screen.back())
        assertEquals(1, app.stream.mostOpen)
        assertEquals(SERIES, show.type)
    }
}
