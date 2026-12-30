package io.github.ensarhamzic.breeze.ui.shell

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.movie
import io.github.ensarhamzic.breeze.ui.player.PlayerTest
import io.github.ensarhamzic.breeze.ui.series
import io.github.ensarhamzic.breeze.ui.seriesInfo
import io.github.ensarhamzic.breeze.ui.theme.BreezeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

private const val HINT = "Choose a channel to watch it here."

/** The app in a window that changes its size, as with a foldable or next to another app. */
@Config(qualifiers = "w1280dp-h800dp-land-mdpi")
class TwoPaneTest : PlayerTest() {
    private var size by mutableStateOf(DpSize(1280.dp, 800.dp))

    override fun show() {
        rule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val real = LocalWindowInfo.current
                val window = object : WindowInfo by real {
                    override val containerDpSize get() = size
                }
                BreezeTheme(dark = true) {
                    CompositionLocalProvider(LocalWindowInfo provides window) {
                        Box(Modifier.size(size)) {
                            BreezeShell(
                                app.playlists, { app.live() }, app::vod, app::detail, { app.search() }, { app.player().also { player = it } },
                                { app.settingsScreen() }, pictures, {},
                            )
                        }
                    }
                }
            }
        }
    }

    private fun resize(width: Int, height: Int) {
        rule.runOnIdle { size = DpSize(width.dp, height.dp) }
        rule.waitForIdle()
    }

    private fun bounds(text: String) = rule.onNode(hasText(text)).getUnclippedBoundsInRoot()

    @Test fun live_says_what_the_free_half_is_for_until_something_plays() {
        startWithThree()
        assertTrue(bounds(HINT).left >= 400.dp)
        assertTrue(row("Channel 1").getUnclippedBoundsInRoot().right <= 500.dp)

        play()
        assertFalse(there(hasText(HINT)))
        assertTrue(picture().getUnclippedBoundsInRoot().left >= 400.dp)

        rule.runOnUiThread { player.close() }
        awaitText(HINT)
        resize(700, 800)
        assertFalse(there(hasText(HINT)))
    }

    @Test fun the_stream_and_the_place_survive_another_size() {
        start(*Array(200) { channel("$it") })
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Channel 90"))
        play("Channel 90")
        for ((width, height) in listOf(700 to 800, 400 to 800, 1280 to 800, 850 to 500)) {
            resize(width, height)
            assertTrue("$width", there(hasText("Channel 90") and hasClickAction()))
        }
        assertEquals(1, app.stream.opens.size)
        assertTrue(app.stream.isOpen)
    }

    private fun isSeen(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().any { it.boundsInRoot.height > 0 }

    @Test fun a_series_has_its_episodes_beside_it() {
        start(channel("1"), series("s"))
        app.reply = { seriesInfo(9, plot = "About it.") }
        rule.onNode(hasText("Series") and isSelectable()).performClick()
        awaitText("Series s")
        button("Series s").performClick()
        awaitText("1. Part 1.1")

        val episode = bounds("1. Part 1.1")
        assertTrue(episode.left > bounds("About it.").right)
        assertTrue("$episode", episode.top < 250.dp)

        resize(1280, 300)
        rule.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("Part 1.", substring = true)))
            .performScrollToNode(hasText("6. Part 1.6"))
        assertFalse(isSeen("1. Part 1.1"))
        resize(700, 300)
        assertTrue("One list, at the same episode", isSeen("6. Part 1.6"))
        resize(1280, 300)
        assertTrue("And back", isSeen("6. Part 1.6"))
        assertTrue("From its beginning", isSeen("Drama"))
    }

    private fun openSeries() {
        start(channel("1"), series("s"))
        app.reply = { seriesInfo(9, plot = "About it.") }
        rule.onNode(hasText("Series") and isSelectable()).performClick()
        awaitText("Series s")
        button("Series s").performClick()
        awaitText("1. Part 1.1")
    }

    private fun page(text: String) = rule.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText(text, substring = true)))

    /** By less than the first item, and then says where the page is. */
    private fun scrollALittle(): Dp {
        page("Drama").performSemanticsAction(SemanticsActions.ScrollBy) { assertTrue(it(0f, 60f)) }
        rule.waitForIdle()
        return bounds("Drama").top
    }

    @Test fun a_series_is_where_it_was_after_an_episode_in_full_screen() {
        size = DpSize(411.dp, 500.dp)
        openSeries()
        val before = bounds("Drama").top
        val place = scrollALittle()
        assertTrue("$before $place", place < before - 50.dp)
        button("1. Part 1.1").performClick()
        await("the episode") { app.stream.isOpen }
        // The phone turns with the picture.
        resize(914, 411)
        rule.runOnUiThread { player.close() }
        resize(411, 500)
        await("the page") { there(hasText("Drama")) }
        assertEquals(place, bounds("Drama").top)
    }

    @Test fun a_series_keeps_its_place_when_two_columns_come_and_go() {
        size = DpSize(411.dp, 500.dp)
        openSeries()
        val place = scrollALittle()
        resize(900, 500)
        assertTrue("Two columns", bounds("1. Part 1.1").left > bounds("About it.").right)
        resize(411, 500)
        assertEquals("Inside the first item", place, bounds("Drama").top)

        page("Part 1.").performScrollToNode(hasText("6. Part 1.6"))
        val episode = bounds("6. Part 1.6").top
        // So high that every episode fits.
        resize(900, 1400)
        resize(411, 500)
        assertEquals("At an episode", episode, bounds("6. Part 1.6").top)

        resize(900, 300)
        page("Part 1.").performScrollToNode(hasText("3. Part 1.3"))
        rule.waitForIdle()
        resize(411, 500)
        assertTrue("Where it was scrolled since", isSeen("3. Part 1.3") && !isSeen("2. Part 1.2"))
    }

    @Test fun posters_are_larger_where_there_is_room() {
        start(channel("1"), *Array(30) { movie("$it") })
        rule.onNode(hasText("Movies") and isSelectable()).performClick()
        awaitText("Movie 0")
        fun width() = button("Movie 0").getUnclippedBoundsInRoot().let { it.right - it.left }
        assertTrue("${width()}", width() >= 140.dp)
        resize(700, 800)
        assertTrue("${width()}", width() < 140.dp)
    }
}
