package io.github.ensarhamzic.breeze.ui.search

import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.movie
import io.github.ensarhamzic.breeze.ui.player.PlayerTest
import io.github.ensarhamzic.breeze.ui.series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.robolectric.annotation.Config

/** Search inside the whole app. */
class SearchScreenTest : PlayerTest() {
    /** As on a phone. Otherwise Android gives the focus back to the first thing that can have it. Before the activity starts. */
    @get:Rule(order = 1) val touch = object : ExternalResource() {
        override fun before() = InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }

    private fun tab(name: String) = rule.onNode(hasText(name) and isSelectable())

    private fun field() = rule.onNode(hasSetTextAction())

    private fun list() = rule.onNode(hasScrollToIndexAction())

    /** Opens the tab, types [query] and waits for [until]. */
    private fun search(vararg items: Item, query: String, until: String): Long {
        val id = start(*items)
        tab("Search").performClick()
        await("the field") { there(hasSetTextAction()) }
        field().performTextInput(query)
        awaitText(until)
        return id
    }

    private fun channels(count: Int, name: String = "Sport") = Array(count) { channel("${it + 1}", name = "$name ${it + 1}") }

    /** The parts of the text that have a color of their own. */
    private fun markedIn(name: String): List<String> {
        val text = rule.onNode(hasText(name), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].first()
        return text.spanStyles.filter { it.item.color.isSpecified }.map { text.text.substring(it.start, it.end) }
    }

    @Test fun two_hundred_shows_plus() {
        search(*channels(230), movie("1", name = "Sport film"), query = "sport", until = "Channels · 200+")
        awaitText("Movies · 1")
        assertFalse(there(hasText("Series", substring = true) and !isSelectable()))
    }

    @Test fun highlights_original_text() {
        search(channel("1", name = "EX YU: Šport Klub"), query = "sport", until = "Channels · 1")
        assertEquals(listOf("Šport"), markedIn("EX YU: Šport Klub"))
    }

    @Test fun the_keyboard_opens_by_itself_only_for_an_empty_field() {
        search(channel("1", name = "Sport 1"), movie("7", name = "Sport film"), query = "sport", until = "Channels · 1")
        field().assertIsFocused()
        row("Sport film").performClick()
        awaitText("Play")
        back()
        awaitText("Channels · 1")
        field().assertIsNotFocused()
    }

    @Test fun one_tap_clears_and_typing_goes_on() {
        search(channel("1", name = "Sport 1"), query = "sport", until = "Channels · 1")
        field().performImeAction()
        field().assertIsNotFocused()
        button("Clear").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        await("no results") { !there(hasText("Channels · 1")) }
        assertTrue(there(hasText("Channels, movies and series", substring = true)))
        field().assertIsFocused()
        assertFalse(hasButton("Clear"))
    }

    @Test fun says_that_nothing_was_found() {
        search(channel("1", name = "Sport 1"), query = "zz", until = "Nothing found for “zz”.")
        field().performTextReplacement("sport")
        awaitText("Channels · 1")
        assertFalse(there(hasText("Nothing found", substring = true)))
    }

    @Test fun a_group_shows_the_first_few_until_all_are_asked_for() {
        search(*channels(9), movie("1", name = "Sport film"), query = "sport", until = "Channels · 9")
        assertTrue(there(hasText("Sport 5")))
        assertFalse(there(hasText("Sport 6")))
        assertTrue("The next group can be seen", there(hasText("Sport film")))
        button("Channels: Show all").assertHeightIsAtLeast(48.dp).performClick()
        awaitText("Sport 6")
        button("Channels: Show less").performClick()
        await("fewer") { !there(hasText("Sport 6")) }
        assertFalse("One movie is all there is", hasButton("Movies: Show all"))
    }

    @Test fun asking_for_more_or_less_closes_the_keyboard() {
        search(*channels(9), movie("1", name = "Sport film"), query = "sport", until = "Channels · 9")
        for (name in listOf("Channels: Show all", "Channels: Show less")) {
            field().requestFocus()
            field().assertIsFocused()
            button(name).performClick()
            rule.waitForIdle()
            field().assertIsNotFocused()
        }
    }

    @Test fun the_only_group_shows_everything() {
        search(*channels(9), query = "sport", until = "Sport 9")
        assertFalse(hasButton("Channels: Show all"))
    }

    @Test fun a_scroll_closes_the_keyboard() {
        search(*channels(60), query = "sport", until = "Channels · 60")
        field().assertIsFocused()
        list().performTouchInput { swipeUp() }
        rule.waitForIdle()
        field().assertIsNotFocused()
    }

    @Test fun another_query_begins_at_the_top() {
        search(*channels(60), query = "spo", until = "Channels · 60")
        list().performScrollToIndex(50)
        await("a scroll") { !there(hasText("Sport 1")) }
        field().performTextInput("rt")
        awaitText("Sport 1")
    }

    @Test fun a_channel_plays_over_the_results_and_back_returns_to_them() {
        search(*channels(3), query = "sport", until = "Channels · 3")
        play("Sport 2")
        field().assertIsNotFocused()
        tab("Search").assertIsSelected()
        back()
        await("the end") { !app.stream.isOpen }
        assertTrue(there(hasText("Channels · 3")))
        assertTrue(there(hasSetTextAction() and hasText("sport")))
    }

    @Test fun the_next_channel_is_the_next_result() {
        search(channel("1", name = "Sport"), channel("2", name = "News"), channel("3", name = "Sport 2"), query = "sport", until = "Channels · 2")
        play("Sport")
        rule.runOnIdle { player.zap(1) }
        await("the next result") { app.stream.opens.last().item.title == "Sport 2" }
        rule.runOnIdle { player.zap(1) }
        await("the first again") { app.stream.opens.last().item.title == "Sport" }
    }

    @Test fun the_channel_stays_in_full_view_when_its_program_is_known_late() {
        val id = search(*channels(60).map { it.copy(epgId = if (it.key == "40") "one" else null) }.toTypedArray(), query = "sport", until = "Channels · 60")
        play("Sport 2")
        rule.runOnIdle { repeat(38) { player.zap(1) } }
        await("the channel") { app.stream.opens.last().item.title == "Sport 40" }
        pass(5_000)
        val before = list().getUnclippedBoundsInRoot()
        programme(id, 0, "The match")
        app.db.invalidationTracker.refreshAsync()
        await("a lower list") { list().getUnclippedBoundsInRoot().height < before.height }
        val row = row("Sport 40").getUnclippedBoundsInRoot()
        assertTrue("$row in ${list().getUnclippedBoundsInRoot()}", row.bottom <= list().getUnclippedBoundsInRoot().bottom)
    }

    @Test fun leaving_search_stops_the_channel() {
        search(*channels(3), query = "sport", until = "Channels · 3")
        play("Sport 2")
        tab("Live").performClick()
        await("the end") { !app.stream.isOpen }
        awaitText("All channels")
        assertEquals("It is not opened again there", 1, app.stream.opens.size)
        tab("Search").performClick()
        awaitText("Channels · 3")
        assertFalse(app.stream.isOpen)
    }

    @Test fun a_channel_of_live_stops_in_search() {
        start(*channels(3))
        play("Sport 1")
        tab("Search").performClick()
        await("the end") { !app.stream.isOpen }
    }

    @Test fun a_movie_opens_its_page_and_back_returns_to_the_same_place() {
        val movies = Array(60) { movie("$it", name = "Sport ${it + 1}") }
        search(channel("1", name = "News"), *movies, query = "sport", until = "Movies · 60")
        list().performScrollToIndex(50)
        awaitText("Sport 50")
        row("Sport 50").performClick()
        awaitText("Play")
        tab("Search").assertIsSelected()
        back()
        awaitText("Movies · 60")
        assertTrue("The same place", there(hasText("Sport 50")))
        assertTrue(there(hasSetTextAction() and hasText("sport")))
        tab("Search").assertIsSelected()
    }

    @Test fun a_series_opens_its_page_and_its_tab_leads_back() {
        search(channel("1", name = "News"), series("1", name = "Sport story"), query = "sport", until = "Series · 1")
        row("Sport story").performClick()
        await("the page") { !there(hasSetTextAction()) }
        tab("Search").assertIsSelected().performClick()
        awaitText("Series · 1")
        row("Sport story").performClick()
        await("the page again") { !there(hasSetTextAction()) }
        tab("Series").performClick()
        await("the tab, not the page") { there(hasText("Sport story")) && there(hasText("All series", substring = true)) }
        tab("Series").assertIsSelected()
    }

    @Test fun a_new_activity_keeps_the_query_and_what_is_open() {
        val id = search(*channels(9), movie("1", name = "Sport film"), query = "sport", until = "Channels · 9")
        button("Channels: Show all").performClick()
        awaitText("Sport 6")
        rule.activityRule.scenario.recreate()
        show()
        awaitText("Sport 6")
        assertTrue(there(hasSetTextAction() and hasText("sport")))
        assertEquals(id, app.activeId())
    }

    @Test fun shows_what_is_on_and_otherwise_the_category() {
        val id = start(channel("1", "Sports", epgId = "one", name = "Sport 1"), channel("2", "Regional", name = "Sport 2"), movie("1", "Drama", name = "Sport film"))
        programme(id, 0, "The match")
        tab("Search").performClick()
        await("the field") { there(hasSetTextAction()) }
        field().performTextInput("sport")
        awaitText("The match")
        awaitText("Regional")
        awaitText("Drama")
        assertFalse(there(hasText("Sports")))
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun it_is_a_column_next_to_the_menu_in_a_wide_window() {
        search(*channels(3), query = "sport", until = "Channels · 3")
        list().assertWidthIsEqualTo(720.dp)
    }

    @Test fun what_was_found_is_announced_as_a_heading() {
        search(channel("1", name = "Sport 1"), query = "sport", until = "Channels · 1")
        val isHeading = SemanticsMatcher("is a heading") { it.config.getOrNull(SemanticsProperties.Heading) != null }
        rule.onNode(hasText("Channels · 1") and isHeading).assertExists()
        rule.onNodeWithText("Sport 1").assertExists()
    }
}
