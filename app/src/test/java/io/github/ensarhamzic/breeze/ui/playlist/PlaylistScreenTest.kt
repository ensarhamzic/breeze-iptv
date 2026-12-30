package io.github.ensarhamzic.breeze.ui.playlist

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.refresh.GuideState
import io.github.ensarhamzic.breeze.ui.HOUR
import io.github.ensarhamzic.breeze.ui.NOW
import io.github.ensarhamzic.breeze.ui.account
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.movie
import io.github.ensarhamzic.breeze.ui.player.PlayerTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

class PlaylistScreenTest : PlayerTest() {
    private val entry = "Home: playlists and settings"

    private fun openSettings() {
        button(entry).performClick()
        awaitText("Playlists and settings")
    }

    private fun tab(name: String) = rule.onNode(hasText(name) and isSelectable())

    private fun expiresIn(id: Long, ms: Long?) = runBlocking {
        val playlist = app.db.catalogDao().playlist(id)!!
        app.db.catalogDao().updatePlaylist(playlist.copy(expiresAt = ms?.let { NOW + it }))
    }

    private fun rename(id: Long, name: String) = runBlocking { app.db.catalogDao().renamePlaylist(id, name) }

    private fun backIsHandled() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.hasEnabledCallbacks() }

    @Test fun every_tab_leads_to_the_playlists_and_back() {
        start(channel("1"), movie("m"), movie("s").copy(type = ItemType.SERIES, name = "Show"))
        for (name in listOf("Live", "Movies", "Series", "Search")) {
            tab(name).performClick()
            await(name) { hasButton(entry) }
            button(entry).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            openSettings()
            button("Back").performClick()
            await("$name again") { hasButton(entry) }
            tab(name).assertIsSelected()
        }
    }

    @Test fun switching_shows_the_other_playlist_everywhere_and_stops_the_old_one() {
        val first = app.playlistWith(listOf(channel("1", name = "Old channel"), movie("m", name = "Old film")))
        rename(first, "Cabin")
        start(channel("1", name = "New channel"), movie("m", name = "New film"))
        tab("Movies").performClick()
        awaitText("New film")
        tab("Live").performClick()
        play("New channel")

        // Without a header while the picture is above the list.
        rule.runOnUiThread { player.close() }
        await("the button") { hasButton(entry) }
        openSettings()
        assertFalse(app.stream.isOpen)
        rule.onNode(hasText("Cabin") and isSelectable()).performClick()
        await("the choice") { app.activeId() == first }
        button("Back").performClick()

        awaitText("Old channel")
        assertFalse(there(hasText("New channel")))
        tab("Movies").performClick()
        awaitText("Old film")
        assertFalse(there(hasText("New film")))
    }

    @Test fun removing_asks_first_and_the_last_one_leads_to_the_form() {
        val id = start(channel("1"))
        openSettings()
        button("Options for Home").performClick()
        rule.onNodeWithText("Remove").performClick()
        awaitText("Remove Home?")
        button("Cancel").performClick()
        rule.waitForIdle()
        assertEquals(listOf(id), app.saved().map { it.id })

        button("Options for Home").performClick()
        rule.onNodeWithText("Remove").performClick()
        awaitText("Remove Home?")
        button("Remove").performClick()

        awaitText("Add your playlist")
        assertEquals(emptyList<Any>(), app.saved())
        assertFalse("Back leaves the app", backIsHandled())
        assertFalse(hasButton("Back"))
    }

    @Test fun a_playlist_can_be_edited_and_added_from_here() {
        start(channel("1"))
        openSettings()
        button("Options for Home").performClick()
        rule.onNodeWithText("Edit").performClick()
        awaitText("Edit playlist")
        rule.onNode(hasText("Name") and hasSetTextAction()).performTextInput("New ")
        button("Save").performClick()
        awaitText("Playlists and settings")
        assertTrue(app.saved().single().name, "New" in app.saved().single().name)

        button("Add playlist").performScrollTo().performClick()
        awaitText("Add your playlist")
        button("Back").performClick()
        awaitText("Playlists and settings")
    }

    @Test fun the_list_and_the_guide_each_say_how_far_they_are() {
        val id = start(channel("1"))
        openSettings()
        rule.onNode(hasText("TV guide") and hasText("Not loaded")).performScrollTo()
        button("Refresh now").performScrollTo().assertIsEnabled()

        app.guide.value = GuideState.LOADING
        await("the guide") { there(hasText("TV guide") and hasText("Updating\u2026")) }
        button("Refreshing\u2026").assertIsNotEnabled()
        app.guide.value = GuideState.FAILED
        await("its end") { there(hasText("TV guide") and hasText("Couldn't load all of it.")) }

        app.reply = { account() }
        button("Refresh now").performClick()
        await("the request") { app.loads == listOf(id) }
    }

    @Test fun hidden_categories_are_shown_again() {
        val id = start(channel("1"), movie("m", "Action"))
        runBlocking { app.db.libraryDao().setHidden(id, ItemType.MOVIE, "Action", true) }
        openSettings()
        rule.onNode(hasText("Hidden categories") and hasText("1")).performScrollTo().performClick()
        button("Show Action").performClick()
        await("none") { there(hasText("Hidden categories") and hasText("None")) }
    }

    private fun choose(row: String, choice: String) {
        rule.onNode(hasText(row) and hasClickAction()).performScrollTo().performClick()
        rule.onNode(hasText(choice) and isSelectable()).performClick()
        await(choice) { there(hasText(row) and hasText(choice)) }
    }

    @Test fun the_theme_and_the_time_are_chosen() {
        start(channel("1"))
        openSettings()
        choose("Theme", "Dark")
        choose("Refresh lists", "Manually")
        choose("Refresh lists", "Every 48 h")
    }

    @Test fun licenses_can_be_read() {
        start(channel("1"))
        openSettings()
        button("Licenses").performScrollTo().performClick()
        awaitText("Breeze IPTV")
        rule.onNode(hasText("Onest", substring = true) and hasClickAction()).performScrollTo().performClick()
        awaitText("SIL OPEN FONT LICENSE")
        back()
        awaitText("Breeze IPTV")
        back()
        awaitText("Playlists and settings")
    }

    @Test fun live_quietly_says_that_the_subscription_ends() {
        val id = start(channel("1"))
        assertFalse(there(hasText("xpire", substring = true)))
        expiresIn(id, 7 * 24 * HOUR)
        awaitText("Expires in 7 days")
        expiresIn(id, 8 * 24 * HOUR)
        await("no warning") { !there(hasText("xpire", substring = true)) }
        expiresIn(id, -HOUR)
        awaitText("Subscription expired")
        tab("Movies").performClick()
        await("Movies") { !there(hasText("xpire", substring = true)) }
    }

    private fun top(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot().top

    @Test @Config(qualifiers = "w1280dp-h800dp-land") fun a_wide_window_has_the_settings_beside_the_playlists() {
        start(channel("1"))
        openSettings()
        val playlist = rule.onNode(hasText("Home") and isSelectable()).getUnclippedBoundsInRoot()
        val refresh = button("Refresh now").getUnclippedBoundsInRoot()
        assertTrue("$playlist $refresh", refresh.left > playlist.right && refresh.top < playlist.bottom + 60.dp)
        assertTrue(top(button("Add playlist")) > playlist.top)
    }

    @Test @Config(qualifiers = "w320dp-h480dp", fontScale = 2f) fun large_text_on_a_small_phone_can_all_be_reached() {
        start(channel("1"))
        openSettings()
        for (text in listOf("Refresh now", "Add playlist", "Theme", "Licenses", "Source code", "Version")) {
            rule.onNode(hasText(text) or hasContentDescription(text)).performScrollTo()
        }
    }
}
