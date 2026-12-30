package io.github.ensarhamzic.breeze.ui.vod

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.ItemType.MOVIE
import io.github.ensarhamzic.breeze.data.db.ItemType.SERIES
import io.github.ensarhamzic.breeze.playback.PlayState
import io.github.ensarhamzic.breeze.playback.Playable
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.movie
import io.github.ensarhamzic.breeze.ui.player.PlayerTest
import io.github.ensarhamzic.breeze.ui.response
import io.github.ensarhamzic.breeze.ui.series
import io.github.ensarhamzic.breeze.ui.seriesInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val HOUR_MS = 3_600_000L

/** Movies and series inside the whole app, with a player that plays nothing. */
class VodScreenTest : PlayerTest() {
    private fun startVod(): Long {
        app.stream.durationMs = HOUR_MS
        val id = start(channel("1"), movie("m"), movie("n", "Action"), series("s"))
        app.reply = { response("""{"info":{"plot":"About it.","cast":"Ana, Ben","rating":"7.5","duration_secs":6720}}""") }
        return id
    }

    private fun tab(name: String) {
        rule.onNode(hasText(name) and isSelectable()).performClick()
        rule.waitForIdle()
    }

    private fun openMovie() {
        tab("Movies")
        awaitText("Movie m")
        button("Movie m").performClick()
        awaitText("About it.")
    }

    private fun openSeries() {
        app.reply = { seriesInfo(2, 1) }
        tab("Series")
        awaitText("Series s")
        button("Series s").performClick()
        awaitText("Play S1 E1")
    }

    private fun awaitStream(count: Int) = await("stream $count") { app.stream.opens.size == count && app.stream.isOpen }

    private fun seen(id: Long, type: ItemType, key: String, seconds: Long, episode: String = "") =
        app.tracker.record(Playable(id, type, key, episode, "", ""), seconds * 1_000, HOUR_MS, canSeek = true)

    private val isPlaced = SemanticsMatcher("is placed") { it.layoutInfo.isPlaced }

    private fun position() = app.controller.progress.value.positionMs

    @Test fun a_movie_is_played_from_its_page_and_leads_back_there() {
        startVod()
        play()
        openMovie()
        assertFalse("The channel was stopped", app.stream.isOpen)
        for (text in listOf("1 h 52 min", "7.5/10", "Ana, Ben")) assertTrue(text, there(hasText(text, substring = true)))

        button("Play").performClick()
        awaitStream(2)
        showControls()
        assertFalse(there(hasText("LIVE")))
        assertTrue(there(hasContentDescription("Position")))
        assertFalse(hasButton("Exit full screen"))
        assertEquals(1, app.stream.mostOpen)

        rule.runOnUiThread { app.controller.seekTo(2_535_000) }
        pass(1_000)
        back()
        awaitText("Resume from 42:")
        assertFalse(app.stream.isOpen)
        rule.onNode(hasText("Movies") and isSelectable()).assertIsSelected()

        button("Play from beginning").performClick()
        awaitStream(3)
        assertEquals(0, app.stream.opens.last().startMs)
        // The other one is that of the page behind the picture, which cannot be reached.
        rule.onAllNodes(hasContentDescription("Back")).filterToOne(isPlaced).performClick()
        await("the end") { !app.stream.isOpen }

        tab("Movies")
        awaitText("Movie n")
    }

    /** What a refresh does with a list that has only [items] left. */
    private fun refreshed(id: Long, vararg items: io.github.ensarhamzic.breeze.data.db.Item) {
        runBlocking {
            app.replace(id, listOf(channel("1")) + items)
            app.db.stagingDao().deleteLeftEpisodes(id)
        }
        pass(1_000)
    }

    @Test fun a_refresh_without_the_movie_waits_until_it_is_closed() {
        val id = startVod()
        openMovie()
        button("Play").performClick()
        awaitStream(1)
        refreshed(id, movie("n"))
        assertTrue("It goes on", app.stream.isOpen)
        assertEquals("m", player.channel.value?.key)
        assertEquals(1, app.stream.opens.size)

        back()
        awaitText("Movie n")
        assertFalse(app.stream.isOpen)
        assertFalse("Its page is gone too", hasButton("Play"))
    }

    @Test fun a_refresh_without_the_series_waits_in_the_small_window_too() {
        val id = startVod()
        openSeries()
        button("Play S1 E1").performClick()
        awaitStream(1)
        rule.runOnUiThread { player.screen.isPictureInPicture = true }
        refreshed(id, movie("n"), series("t"))
        assertTrue("It goes on", app.stream.isOpen)
        assertEquals("s", player.channel.value?.key)

        rule.runOnUiThread { player.close() }
        awaitText("Series t")
        assertFalse(app.stream.isOpen)
    }

    @Test fun a_page_that_nobody_watches_from_leaves_with_its_movie() {
        val id = startVod()
        openMovie()
        refreshed(id, movie("n"))
        awaitText("Movie n")
        assertFalse(hasButton("Play"))
    }

    @Test fun a_second_tap_counts_from_when_it_begins() {
        startVod()
        openMovie()
        button("Play").performClick()
        awaitStream(1)
        rule.runOnUiThread { app.controller.seekTo(600_000) }
        pass(4_000)
        val before = position()
        picture().performTouchInput {
            click(Offset(width * 0.8f, height * 0.4f))
            advanceEventTime(200)
            down(Offset(width * 0.8f, height * 0.4f))
            advanceEventTime(250)
            up()
        }
        rule.waitForIdle()
        assertTrue("${position() - before}", position() - before in 10_000L..11_500L)
        pass(1_000)
        assertFalse("It was not meant for the controls", hasButton("Pause"))

        val now = position()
        picture().performTouchInput {
            click(Offset(width * 0.8f, height * 0.4f))
            advanceEventTime(350)
            click(Offset(width * 0.8f, height * 0.4f))
        }
        rule.waitForIdle()
        assertTrue("Too late for a second one", position() - now < 5_000)
    }

    @Test fun a_movie_without_an_answer_still_plays() {
        startVod()
        app.reply = { response("", 500) }
        tab("Movies")
        awaitText("Movie m")
        button("Movie m").performClick()
        awaitText("Couldn't load the details.")
        button("Play").performClick()
        awaitStream(1)
        back()

        app.reply = { response("""{"info":{"plot":"About it."}}""") }
        button("Retry").performClick()
        awaitText("About it.")
        assertFalse(there(hasText("Couldn't load the details.")))
    }

    @Test fun two_taps_and_the_buttons_go_ten_seconds() {
        startVod()
        openMovie()
        button("Play").performClick()
        awaitStream(1)
        rule.runOnUiThread { app.controller.seekTo(600_000) }
        pass(4_000)
        assertFalse("The controls are gone", hasButton("Pause"))

        val before = position()
        picture().performTouchInput {
            click(Offset(width * 0.8f, height * 0.4f))
            advanceEventTime(100)
            click(Offset(width * 0.8f, height * 0.4f))
            advanceEventTime(100)
            click(Offset(width * 0.8f, height * 0.4f))
        }
        rule.waitForIdle()
        assertTrue("${position() - before}", position() - before in 20_000L..21_500L)
        assertFalse(hasButton("Pause"))

        pass(1_500)
        picture().performTouchInput { click(Offset(width * 0.2f, height * 0.4f)) }
        pass(1_000)
        assertTrue("One tap shows the controls", hasButton("Pause"))
        val now = position()
        button("Back 10 seconds").performClick()
        rule.waitForIdle()
        assertTrue(position() - now in -10_000L..-8_000L)
    }

    @Test fun a_swipe_shows_the_place_and_goes_there_at_its_end() {
        startVod()
        openMovie()
        button("Play").performClick()
        awaitStream(1)
        rule.runOnUiThread { app.controller.seekTo(600_000) }
        pass(1_000)

        picture().performTouchInput {
            down(Offset(width * 0.25f, height * 0.4f))
            repeat(5) { moveBy(Offset(width * 0.1f, 0f)) }
        }
        rule.waitForIdle()
        assertTrue(there(hasText(" / 1:00:00", substring = true)))
        assertTrue("Not before the finger is lifted", position() < 610_000)
        picture().performTouchInput { up() }
        rule.waitForIdle()
        assertTrue("${position()}", position() in 1_000_000L..1_060_000L)
    }

    @Test fun the_bar_goes_to_a_place_and_is_missing_where_that_cannot_be_done() {
        startVod()
        openMovie()
        button("Play").performClick()
        awaitStream(1)
        pass(1_000)
        showControls()
        rule.onNode(hasContentDescription("Position")).performTouchInput { click(Offset(width * 0.5f, height * 0.5f)) }
        rule.waitForIdle()
        assertTrue("${position()}", position() in 1_790_000L..1_810_000L)
        rule.onNode(hasContentDescription("Position")).performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(900_000f)) }
        rule.waitForIdle()
        assertTrue("${position()}", position() in 900_000L..902_000L)

        app.stream.canSeek = false
        pass(1_000)
        showControls()
        assertFalse(there(hasContentDescription("Position")))
        assertFalse(hasButton("Forward 10 seconds"))
        assertTrue(hasButton("Pause"))
    }

    @Test fun a_series_goes_on_with_the_right_episode() {
        val id = startVod()
        openSeries()
        assertTrue(there(hasText("1. Part 1.1", substring = true)))
        assertTrue(there(hasText("50 min", substring = true)))
        button("Season 2").performClick()
        awaitText("1. Part 2.1")

        seen(id, SERIES, "s", 3_590, "101")
        seen(id, SERIES, "s", 1_800, "102")
        awaitText("Resume S1 E2")
        button("Season 1").performClick()
        await("the marks") { there(hasStateDescription("Watched")) && there(hasStateDescription("50% watched")) }

        button("Resume S1 E2").performClick()
        awaitStream(1)
        assertEquals("102" to 1_795_000L, app.stream.opens.last().let { it.item.episodeKey to it.startMs })
        showControls()
        assertTrue(there(hasText("S1 E2 · Part 1.2")))
    }

    @Test fun the_next_episode_is_offered_and_can_be_turned_down() {
        startVod()
        openSeries()
        button("Play S1 E1").performClick()
        awaitStream(1)
        pass(2_000)
        app.stream.end()
        awaitText("S1 E2 · Part 1.2")
        awaitText("Starts in")
        assertFalse(hasButton("Pause"))
        button("Cancel").performClick()
        rule.waitForIdle()
        assertEquals(PlayState.Idle, app.controller.state.value)
        awaitText("Play S1 E2")

        button("Play S1 E2").performClick()
        awaitStream(2)
        pass(2_000)
        app.stream.end()
        awaitText("S2 E1 · Part 2.1")
        button("Play now").performClick()
        await("the next one") { app.stream.opens.size == 3 && app.stream.isOpen }
        assertEquals("201", app.stream.opens.last().item.episodeKey)
    }

    @Test fun continue_watching_is_only_in_all_and_can_be_removed() {
        val id = startVod()
        seen(id, MOVIE, "m", 1_800)
        tab("Movies")
        awaitText("Continue watching")
        assertTrue(there(hasText("30 min left", substring = true)))

        rule.onNode(hasContentDescription("Remove from continue watching")).performClick()
        await("its end") { !there(hasText("Continue watching")) }
        awaitText("Movie m was removed.")
        button("Undo").performClick()
        awaitText("Continue watching")

        rule.onNode(hasText("All movies") and hasClickAction()).performClick()
        awaitText("Recently watched")
        button("Recently watched").performClick()
        await("the shelf") { !there(hasText("Continue watching")) && hasButton("Remove from recently watched") }
        assertTrue(hasButton("Movie m"))
    }

    @Test fun a_long_press_makes_a_favorite() {
        startVod()
        tab("Movies")
        awaitText("Movie n")
        button("Movie n").performTouchInput { longClick() }
        awaitText("Add to favorites")
        rule.onNode(hasText("Add to favorites") and hasClickAction()).performClick()
        await("the mark") { there(hasStateDescription("Favorite")) }
        button("Movie n").performClick()
        await("the star") { hasButton("Remove from favorites") }
        rule.onNode(hasContentDescription("Remove from favorites")).assertIsDisplayed()
    }

    private fun androidx.compose.ui.test.TouchInjectionScope.click(at: Offset) {
        down(at)
        advanceEventTime(30)
        up()
    }
}
