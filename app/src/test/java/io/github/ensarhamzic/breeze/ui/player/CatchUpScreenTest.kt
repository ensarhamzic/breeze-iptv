package io.github.ensarhamzic.breeze.ui.player

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.playback.FailReason
import io.github.ensarhamzic.breeze.playback.PlayState
import io.github.ensarhamzic.breeze.playback.StreamEvent
import io.github.ensarhamzic.breeze.playback.catchUpTemplates
import io.github.ensarhamzic.breeze.playback.storedCatchUp
import io.github.ensarhamzic.breeze.ui.HOUR
import io.github.ensarhamzic.breeze.ui.NOW
import io.github.ensarhamzic.breeze.ui.channel
import java.util.TimeZone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** Past programs, from the list of channels to the picture. NOW is 08:00 in UTC. */
class CatchUpScreenTest : PlayerTest() {
    private val zone = TimeZone.getDefault()

    init {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After fun zoneBack() = TimeZone.setDefault(zone)

    private fun archived(key: String = "1", days: Int? = 2): Item = channel(key, epgId = "one").copy(archiveDays = days)

    /** What is on: from two days ago, an hour each and [NOW] in the middle of one. */
    private fun startWithPrograms(first: Item = archived()): Long {
        val id = start(first, channel("2"))
        for (hours in -40..5) insert(id, startOf("Show $hours"), "Show $hours")
        return id
    }

    private fun startOf(show: String) = NOW + show.substringAfter(' ').toInt() * HOUR - HOUR / 2

    private fun insert(id: Long, from: Long, title: String) = app.db.openHelper.writableDatabase.execSQL(
        "INSERT INTO Programme (playlistId, epgId, start, stop, title) VALUES (?, 'one', ?, ?, ?)",
        arrayOf<Any>(id, from, from + HOUR, title),
    )

    private fun openPrograms(name: String = "Channel 1") {
        row(name).performSemanticsAction(SemanticsActions.OnLongClick)
        awaitText("Programs")
        button("Programs").performClick()
        await("the programs") { there(listed("Show 0")) }
    }

    private val programs = hasScrollToIndexAction() and hasAnyDescendant(isHeading())

    /** Not the row of the channel, which says too what is on. */
    private fun listed(title: String): SemanticsMatcher = hasText(title) and hasAnyAncestor(programs)

    private fun program(title: String): SemanticsMatcher = listed(title) and hasClickAction()

    private fun playPast(title: String) {
        rule.onNode(programs).performScrollToNode(hasText(title))
        rule.onNode(program(title)).performClick()
        await("$title plays") { app.stream.isOpen && startOf(title) == app.stream.opens.last().item.past?.start }
        pass(500)
    }

    private fun state() = app.controller.state.value

    @Test fun only_channels_with_an_archive_have_a_clock() {
        startWithPrograms()
        await("the clock") { there(hasContentDescription("Past programs available")) }
        assertEquals(1, rule.onAllNodes(hasContentDescription("Past programs available"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun the_programs_are_grouped_by_day() {
        startWithPrograms()
        openPrograms()
        val list = rule.onNode(programs)
        list.performScrollToNode(hasText("Yesterday") and isHeading())
        // 08:00 less 8.5 hours is still the day before.
        list.performScrollToNode(hasText("Show -8"))
        assertTrue(there(hasText("23:30") or hasText("11:30 PM", substring = true)))
        list.performScrollToNode(hasText("Show -40"))
        assertTrue(there(isHeading() and hasText("13", substring = true)))
        assertTrue(there(program("Show -40")))
    }

    @Test fun what_comes_can_be_seen_but_not_played() {
        startWithPrograms()
        openPrograms()
        assertTrue(there(program("Show 0") and hasText("Watch from start", substring = true)))
        rule.onNode(programs).performScrollToNode(hasText("Show 1"))
        assertFalse(there(program("Show 1")))
    }

    @Test fun without_an_archive_the_list_begins_with_now() {
        startWithPrograms(archived(days = null))
        openPrograms()
        assertFalse(there(listed("Show -1")))
        assertFalse(there(program("Show 0")))
        assertFalse(there(hasText("Watch from start", substring = true)))
    }

    @Test fun a_channel_without_programs_says_so() {
        start(channel("1"))
        row("Channel 1").performSemanticsAction(SemanticsActions.OnLongClick)
        awaitText("Programs")
        button("Programs").performClick()
        awaitText("There are no programs for this channel.")
    }

    @Test fun a_past_program_plays_like_a_movie() {
        startWithPrograms()
        openPrograms()
        playPast("Show -3")

        val item = app.stream.opens.single().item
        assertEquals(NOW - 3 * HOUR - HOUR / 2, item.past!!.start)
        assertEquals("${app.address}/timeshift/demo/secret/60/2027-01-15:04-30/1.ts", item.url)
        awaitText("Show -3")
        showControls()
        // Until it is known that this is no double tap.
        await("the seek bar") { there(hasContentDescription("Position")) }
        assertTrue(hasButton("Forward 10 seconds"))
        assertFalse(there(hasText("LIVE")))
        fullScreen()
        assertTrue(there(hasText("Show -3")))
        assertTrue(there(hasContentDescription("Position")))

        button("Back to live").performClick()
        await("live again") { app.stream.opens.size == 2 && app.stream.isOpen }
        assertNull(app.stream.opens.last().item.past)
        assertTrue(isOpen("Channel 1"))
        assertEquals(1, app.stream.mostOpen)
    }

    /** The address asked for, of a list whose server never said its time zone, on a phone that is in Tokyo. */
    private fun askedFor(kind: String, source: String?): String {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        val templates = catchUpTemplates(kind, source, "http://example.test:8080/live/name/word/1.ts")
        startWithPrograms(archived().copy(archiveUrl = storedCatchUp(kind, templates)))
        openPrograms()
        playPast("Show -3")
        return app.stream.opens.last().item.url
    }

    @Test fun an_xc_list_without_a_time_zone_is_asked_in_utc() =
        assertEquals("http://example.test:8080/timeshift/name/word/60/2027-01-15:04-30/1.ts", askedFor("xc", null))

    @Test fun an_xc_list_with_its_own_address_is_asked_in_utc_too() =
        assertEquals("http://example.test:8080/a/2027-01-15/04-30", askedFor("XC", "http://example.test:8080/a/{Y}-{m}-{d}/{H}-{M}"))

    @Test fun any_other_list_without_a_time_zone_is_asked_in_that_of_the_phone() =
        assertEquals("http://example.test:8080/a/2027-01-15/13-30", askedFor("default", "http://example.test:8080/a/{Y}-{m}-{d}/{H}-{M}"))

    @Test fun the_programs_open_from_full_screen_too() {
        startWithPrograms()
        play()
        fullScreen()
        button("Programs").performClick()
        await("the programs") { there(listed("Show 0")) }
        playPast("Show 0")
        assertEquals(NOW - HOUR / 2, app.stream.opens.last().item.past!!.start)
        // The one that plays is marked.
        showControls()
        button("Programs").performClick()
        await("the programs") { there(listed("Show 0")) }
        rule.onNode(program("Show 0")).assertIsSelected()
        back()
        assertEquals("Only the panel closed", PlayState.Playing, state())
    }

    @Test fun at_the_end_the_next_program_is_offered() {
        startWithPrograms()
        openPrograms()
        playPast("Show -3")
        rule.runOnUiThread { app.controller.seekTo(HOUR - 5_000) }
        pass(12_000)
        assertEquals(PlayState.Ended, state())
        awaitText("Show -2")
        assertTrue(hasButton("Back to live"))
        button("Play next").performClick()
        await("the next one") { app.stream.isOpen && startOf("Show -2") == app.stream.opens.last().item.past?.start }
    }

    @Test fun what_catches_up_with_the_channel_goes_back_to_it() {
        startWithPrograms()
        openPrograms()
        playPast("Show 0")
        // Half of it has not been sent yet, so this is as far as it goes.
        rule.runOnUiThread { app.controller.seekTo(HOUR) }
        pass(1_000)
        assertTrue("${app.controller.progress.value}", app.controller.progress.value.positionMs > HOUR / 2 - 60_000)
        app.stream.send(StreamEvent.Ended)
        await("live again") { app.stream.isOpen && app.stream.opens.last().item.past == null }
        assertFalse(there(hasText("The program is over.")))
        pass(500)
        assertEquals(PlayState.Playing, state())
        assertEquals("The archive is closed first", 1, app.stream.mostOpen)
        assertFalse(there(hasText("The program is over.")))
    }

    @Test fun an_archive_that_breaks_off_does_not_skip_to_the_channel() {
        startWithPrograms()
        openPrograms()
        playPast("Show 0")
        pass(5_000)
        app.stream.send(StreamEvent.Ended)
        pass(2_000)
        assertBrokenOff { app.stream.send(StreamEvent.Ended) }
        // Only when it is wanted.
        button("Back to live").performClick()
        await("live again") { app.stream.isOpen && app.stream.opens.last().item.past == null }
    }

    @Test fun an_archive_with_nothing_more_in_it_does_not_skip_to_the_channel() {
        startWithPrograms()
        openPrograms()
        playPast("Show 0")
        pass(5_000)
        app.stream.onOpen = { app.stream.send(StreamEvent.Ended) }
        assertBrokenOff { app.stream.send(StreamEvent.Ended) }
        val place = app.controller.progress.value.positionMs
        app.stream.onOpen = { app.stream.ready() }
        button("Retry").performClick()
        await("it plays") { state() == PlayState.Playing }
        assertEquals(startOf("Show 0"), app.stream.opens.last().item.past?.start)
        assertTrue("$place", place > 0 && app.controller.progress.value.positionMs >= place)
    }

    private fun assertBrokenOff(end: () -> Unit) {
        rule.runOnUiThread { end() }
        repeat(6) { pass(500) }
        awaitText("The connection was lost.")
        assertTrue(hasButton("Retry") && hasButton("Back to live"))
        assertFalse(app.stream.isOpen)
        assertEquals("The channel was not opened", startOf("Show 0"), app.stream.opens.last().item.past?.start)
    }

    @Test fun a_program_that_is_gone_leads_back_to_the_channel() {
        startWithPrograms()
        openPrograms()
        app.stream.onOpen = { if (it.item.past != null) app.stream.fail(FailReason.REFUSED, isMissing = true) else app.stream.ready() }
        rule.onNode(programs).performScrollToNode(hasText("Show -3"))
        rule.onNode(program("Show -3")).performClick()
        repeat(12) { pass(500) }
        awaitText("This program isn't available anymore.")
        button("Back to live").performClick()
        await("live again") { app.stream.isOpen && app.stream.opens.last().item.past == null }
        pass(500)
        assertEquals(PlayState.Playing, state())
        assertFalse(there(hasText("This program isn't available anymore.")))
    }

    @Test fun a_past_program_is_not_continued_but_its_channel_was_watched() {
        val id = startWithPrograms()
        openPrograms()
        playPast("Show -3")
        repeat(15) { pass(5_000) }
        rule.runOnUiThread { app.controller.pause() }
        pass(500)
        val watched = runBlocking { app.db.libraryDao().watch(id, ItemType.LIVE, "1", "") }
        assertEquals("No place in it", 0L, watched?.positionMs)
        assertEquals(1, runBlocking { app.db.libraryDao().shelves(id, ItemType.LIVE).first() }.recent)
    }

    // Letters have no width in these tests, so every word takes 48 dp, and this window is just wide enough for them.
    @Test @Config(qualifiers = "w350dp-h320dp-land-xhdpi") fun the_words_below_the_picture_never_touch() {
        startWithPrograms()
        openPrograms()
        playPast("Show -3")
        showControls()
        await("the controls") { hasButton("Full screen") }
        fullScreen()
        await("the words") { hasButton("Audio") }
        val words = listOf("Programs", "Audio", "Subtitles", "Aspect ratio", "Lock")
            .map { button(it).fetchSemanticsNode().boundsInRoot }
        val gaps = words.zipWithNext().filter { (a, b) -> a.top == b.top }.map { (a, b) -> b.left - a.right }
        assertTrue("$gaps", gaps.isNotEmpty() && gaps.all { it >= with(rule.density) { 12.dp.toPx() } - 1 })
    }
}
