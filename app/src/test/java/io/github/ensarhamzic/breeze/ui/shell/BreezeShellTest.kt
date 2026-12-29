package io.github.ensarhamzic.breeze.ui.shell

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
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

    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: TestApp

    @Before fun open() {
        app = TestApp(folder.root)
    }

    @After fun close() = app.close()

    /** Always from the same place in the code, as in the app, or saved state would not be found again. */
    private fun start() = rule.activityRule.scenario.onActivity { activity ->
        activity.setContent {
            BreezeTheme(dark = true) { BreezeShell(app.playlists, app.refresh, { app.loads += it }) }
        }
    }

    private fun startWithPlaylist() {
        runBlocking { app.playlists.add("Home", Source.Xtream(XtreamLogin(app.address, "demo", "secret"))) }
        app.requests.clear()
        start()
        awaitText("Home")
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

        awaitText("127.0.0.1".takeIf { it in app.address } ?: "localhost")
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
        held.release()
        assertFalse("The next Back leaves the app", backIsHandled())
        assertEquals(emptyList<Any>(), app.saved())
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
        rule.onNodeWithText("Not ready yet.").assertIsDisplayed()

        back()

        rule.onNode(hasText("Live") and isSelectable()).assertIsSelected()
        assertFalse(backIsHandled())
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
