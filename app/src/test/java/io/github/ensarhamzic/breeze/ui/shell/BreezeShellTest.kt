package io.github.ensarhamzic.breeze.ui.shell

import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.ui.FinishFrames
import io.github.ensarhamzic.breeze.ui.Held
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.account
import io.github.ensarhamzic.breeze.ui.response
import io.github.ensarhamzic.breeze.ui.theme.BreezeTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class BreezeShellTest {
    @get:Rule(order = 0) val folder = TemporaryFolder()

    @get:Rule(order = 1) val frames = FinishFrames()

    @get:Rule(order = 2) val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: TestApp
    private lateinit var navController: NavHostController
    private var load: (Long) -> Unit = { app.loads += it }

    @Before fun open() {
        app = TestApp(folder.root)
    }

    @After fun close() {
        rule.activityRule.scenario.onActivity { it.setContent {} }
        rule.waitForIdle()
        app.close()
    }

    /** Always from the same place in the code, as in the app, or saved state would not be found again. */
    private fun start() = rule.activityRule.scenario.onActivity { activity ->
        activity.setContent {
            navController = rememberNavController()
            // The control for looking into what is saved.
            rememberSaveable { "saved-control" }
            BreezeTheme(dark = true) {
                BreezeShell(app.playlists, { app.live() }, app::vod, app::detail, { app.search() }, { app.player() }, { app.settingsScreen() }, pictures, load, navController)
            }
        }
    }

    private val pictures by lazy { Pictures(ImageLoader(rule.activity)) }

    private fun startWithPlaylist(): Long {
        val source = Source.Xtream(XtreamLogin(app.address, "demo", "secret"))
        val id = runBlocking { app.playlists.add("Home", source) }
        app.requests.clear()
        start()
        awaitText("All channels")
        return id
    }

    private fun openTab(name: String) = rule.onNode(hasText(name) and isSelectable()).performClick()

    private fun edit(id: Long) = rule.runOnUiThread { navController.navigate(AddPlaylist(id)) }

    /** Everything Android would write to disk for this activity, as text. */
    private fun savedState(): String {
        val bundle = Bundle()
        rule.runOnUiThread {
            InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(rule.activity, bundle)
        }
        val parcel = Parcel.obtain()
        val bytes = try {
            parcel.writeBundle(bundle)
            parcel.marshall()
        } finally {
            parcel.recycle()
        }
        // A string can be in either encoding, and in UTF-16 begin at an even or an odd place.
        return String(bytes, Charsets.UTF_8) + String(bytes, Charsets.UTF_16LE) +
            String(bytes, 1, bytes.size - 1, Charsets.UTF_16LE)
    }

    /** Looks once, because the activity is stopped after that. */
    private fun assertNotSaved(vararg typed: String) {
        // In the state of the form's own entry, to show that it is part of what is searched.
        rule.runOnUiThread { navController.currentBackStackEntry!!.savedStateHandle["control"] = "entry-control" }

        val saved = savedState()

        for (control in listOf("saved-control", "entry-control")) assertTrue(control, control in saved)
        for (text in typed) assertFalse(text, text in saved)
    }

    @Test fun a_typed_login_does_not_reach_the_saved_state() {
        start()
        awaitText("Add your playlist")
        field("Server").performTextInput("typed-server.test")
        field("Username").performTextInput("typed-username")
        field("Password").performTextInput("typed-password")
        rule.onNodeWithContentDescription("Show password").performClick()
        for ((label, text) in listOf(
            "Server" to "typed-server.test", "Username" to "typed-username", "Password" to "typed-password",
        )) {
            field(label).assertTextContains(text)
        }

        assertNotSaved("typed-server", "typed-username", "typed-password")
    }

    @Test fun a_typed_link_does_not_reach_the_saved_state() {
        start()
        awaitText("Add your playlist")
        rule.onNodeWithText("M3U link").performClick()
        field("M3U link").performTextInput("typed-link.test")
        // Waits until the text has reached the screen; before that nothing could be saved anyway.
        field("M3U link").assertTextContains("typed-link.test")

        assertNotSaved("typed-link")
    }

    private fun awaitText(text: String) = rule.waitUntil(10_000) {
        rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun field(label: String) = rule.onNode(hasText(label) and hasSetTextAction())

    private fun fill() {
        awaitText("Add your playlist")
        field("Server").performTextInput(app.address)
        field("Username").performTextInput("demo")
        field("Password").performTextInput("secret")
    }

    private fun back() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

    private fun backIsHandled() =
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.hasEnabledCallbacks() }

    @Test fun without_a_playlist_the_form_opens_without_the_menu() {
        start()
        awaitText("Add your playlist")

        rule.onAllNodes(hasText("Movies")).assertCountEquals(0)
        rule.onNodeWithText("Add playlist").assertIsNotEnabled()
        assertFalse("Back leaves the app", backIsHandled())
    }

    @Test fun adding_a_playlist_opens_live_for_good() {
        start()
        fill()

        field("Password").performImeAction()

        awaitText("All channels")
        rule.onNode(hasText("Live") and isSelectable()).assertIsSelected()
        assertEquals(app.saved().map { it.id }, app.loads)
        assertFalse("Back leaves the app and not to the form", backIsHandled())
    }

    @Test fun a_wrong_login_is_shown_and_marked() {
        app.reply = { response("", 512) }
        start()
        fill()

        rule.onNodeWithText("Add playlist").performClick()

        awaitText("Wrong username or password.")
        rule.onNodeWithText("Wrong username or password.").assertIsDisplayed()
        val marked = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)
        rule.onAllNodes(marked).assertCountEquals(2)
        field("Server").assertTextContains(app.address)
        field("Password").performTextInput("x")
        rule.onAllNodes(hasText("Wrong username or password.")).assertCountEquals(0)
        rule.onAllNodes(marked).assertCountEquals(0)
    }

    @Test fun back_during_the_check_cancels_it() {
        val held = Held(account())
        app.reply = held
        start()
        fill()
        rule.onNodeWithText("Add playlist").performClick()
        rule.onNodeWithText("Checking\u2026").assertIsNotEnabled()
        rule.onNodeWithText("Username").assertIsNotEnabled()

        back()

        rule.onNodeWithText("Add playlist").assertIsEnabled()
        field("Username").assertTextContains("demo")
        assertFalse("The next Back leaves the app", backIsHandled())
        held.release()
        // A new check begins only when the cancelled one has ended, so its result proves that it has.
        app.reply = { response("", 401) }
        rule.onNodeWithText("Add playlist").performClick()
        awaitText("Wrong username or password.")
        assertEquals(emptyList<Any>(), app.saved())
        assertEquals(emptyList<Long>(), app.loads)
    }

    @Test fun rotation_keeps_the_check_and_the_input() {
        val held = Held(response("", 401))
        app.reply = held
        start()
        fill()
        rule.onNodeWithText("Add playlist").performClick()
        rule.waitUntil(10_000) { app.requests.isNotEmpty() }

        rule.activityRule.scenario.recreate()
        start()

        awaitText("Checking\u2026")
        rule.onNodeWithText("Checking\u2026").assertIsNotEnabled()
        held.release()
        awaitText("Wrong username or password.")
        field("Username").assertTextContains("demo")
        assertEquals(1, app.requests.size)
    }

    @Test fun the_password_is_not_readable_until_it_is_shown() {
        start()
        fill()
        fun readable() = field("Password").fetchSemanticsNode().config[SemanticsProperties.EditableText].text

        assertEquals("\u2022".repeat(6), readable())
        assertTrue(field("Password").fetchSemanticsNode().config.contains(SemanticsProperties.Password))
        rule.onNodeWithContentDescription("Show password").performClick()
        assertEquals("secret", readable())
        rule.onNodeWithContentDescription("Hide password").performClick()
        assertEquals("\u2022".repeat(6), readable())
    }

    @Test fun back_from_a_tab_goes_to_live_and_then_out() {
        startWithPlaylist()
        rule.onNode(hasText("Movies") and isSelectable()).performClick()
        rule.onNode(hasText("Search") and isSelectable()).performClick()
        rule.onNodeWithText("Channels, movies and series").assertIsDisplayed()

        back()

        rule.onNode(hasText("Live") and isSelectable()).assertIsSelected()
        assertFalse(backIsHandled())
    }

    @Test fun a_tab_keeps_its_entry() {
        startWithPlaylist()
        openTab("Movies")
        val entry = rule.runOnIdle { navController.currentBackStackEntry!! }
        rule.runOnUiThread { entry.savedStateHandle["place"] = 7 }
        fun assertKept() = rule.runOnIdle {
            val current = navController.currentBackStackEntry!!
            assertEquals(entry.id, current.id)
            assertEquals(7, current.savedStateHandle.get<Int>("place"))
        }

        openTab("Series")
        openTab("Movies")
        assertKept()

        back()
        rule.onNode(hasText("Live") and isSelectable()).assertIsSelected()
        openTab("Movies")
        assertKept()
    }

    @Test fun a_lost_login_is_entered_again_and_saved() {
        val id = startWithPlaylist()
        app.box.lost = true
        edit(id)
        awaitText("Enter your login again.")
        field("Name").assertTextContains("Home")
        field("Server").performTextInput(app.address)
        field("Username").performTextInput("demo")
        field("Password").performTextInput("new")

        rule.onNodeWithText("Save").performClick()

        // The menu is there again only when the form is gone.
        awaitText("Movies")
        rule.onNode(hasText("Live") and isSelectable()).assertIsSelected()
        assertEquals(listOf(id), app.loads)
    }

    @Test fun editing_a_playlist_that_is_gone_goes_back() {
        val id = startWithPlaylist()

        edit(id + 1)

        rule.waitUntil(10_000) {
            rule.waitForIdle()
            navController.currentDestination?.hasRoute<Live>() == true
        }
        rule.onNode(hasText("Live") and isSelectable()).assertIsSelected()
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }

    private fun announces(text: String) = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and hasText(text)

    @Test fun the_error_of_the_form_is_announced() {
        app.reply = { response("", 401) }
        start()
        fill()
        // There from the start, because only a change in it is announced.
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)).assertCountEquals(1)

        field("Password").performImeAction()

        awaitText("Wrong username or password.")
        rule.onNode(announces("Wrong username or password.")).assertExists()
    }

    @Test fun live_shows_what_went_wrong_and_retries() {
        val id = startWithPlaylist()
        // Both are there before they say something: one for a question, one for what is in the middle.
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)).assertCountEquals(2)
        app.reply = { response("", 500) }
        runBlocking { app.refresh.refresh(id) }
        val error = "The server isn't responding. Check the address and your connection."
        awaitText(error)
        rule.onNode(announces(error)).assertExists()
        // Lists for everything else, an account for the first question.
        app.reply = { if (app.requests.last() == "account") account() else response("[]") }

        rule.onNodeWithText("Retry").performClick()

        rule.waitUntil(10_000) { rule.onAllNodes(hasText(error)).fetchSemanticsNodes().isEmpty() }
        rule.onAllNodes(hasText("Retry")).assertCountEquals(0)
        assertEquals(listOf(id), app.loads)
        rule.waitUntil(10_000) { app.saved().single().updatedAt != null }
    }

    @Test fun menu_is_at_the_bottom_on_a_phone() {
        startWithPlaylist()
        val live = rule.onNode(hasText("Live") and isSelectable())
        live.assertHeightIsAtLeast(48.dp)
        val search = rule.onNode(hasText("Search") and isSelectable()).getUnclippedBoundsInRoot()
        assertEquals(live.getUnclippedBoundsInRoot().top, search.top)
    }

    @Test @Config(qualifiers = "w840dp-h400dp-land") fun menu_is_on_the_left_from_840_dp() {
        startWithPlaylist()
        val live = rule.onNode(hasText("Live") and isSelectable()).getUnclippedBoundsInRoot()
        val search = rule.onNode(hasText("Search") and isSelectable()).getUnclippedBoundsInRoot()
        assertEquals(live.left, search.left)
        assertTrue(search.top > live.top)
    }

    @Test @Config(qualifiers = "w320dp-h480dp", fontScale = 2f) fun large_text_on_a_small_phone_is_reachable() {
        app.reply = { response("", 512) }
        start()
        awaitText("Add your playlist")
        for ((label, text) in listOf("Server" to app.address, "Username" to "demo", "Password" to "secret")) {
            field(label).performScrollTo().performTextInput(text)
        }
        rule.onNodeWithText("Add playlist").performScrollTo().assertIsDisplayed().performClick()

        awaitText("Wrong username or password.")
        rule.onNodeWithText("Wrong username or password.").assertIsDisplayed()
    }
}
