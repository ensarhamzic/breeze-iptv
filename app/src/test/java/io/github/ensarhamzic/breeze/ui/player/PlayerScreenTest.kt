package io.github.ensarhamzic.breeze.ui.player

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import io.github.ensarhamzic.breeze.data.Aspect
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.playback.FailReason
import io.github.ensarhamzic.breeze.playback.PictureSize
import io.github.ensarhamzic.breeze.playback.Track
import io.github.ensarhamzic.breeze.playback.TrackKind
import io.github.ensarhamzic.breeze.ui.FinishFrames
import io.github.ensarhamzic.breeze.ui.HOUR
import io.github.ensarhamzic.breeze.ui.NOW
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.shell.BreezeShell
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.theme.BreezeTheme
import java.util.concurrent.TimeUnit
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The player inside the whole app, with a player that plays nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp-xhdpi")
class PlayerScreenTest {
    @get:Rule(order = 0) val folder = TemporaryFolder()

    @get:Rule(order = 1) val frames = FinishFrames()

    @get:Rule(order = 2) val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: TestApp
    private lateinit var player: PlayerViewModel

    @Before fun open() {
        app = TestApp(folder.root)
        app.stream.picture.value = PictureSize(1280, 720, 1f)
    }

    @After fun close() {
        rule.activityRule.scenario.onActivity { it.setContent {} }
        rule.waitForIdle()
        app.close()
    }

    private val pictures by lazy { Pictures(ImageLoader(rule.activity)) }

    private fun start(vararg channels: Item): Long {
        val id = app.playlistWith(channels.toList())
        rule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                BreezeTheme(dark = true) {
                    BreezeShell(app.playlists, { app.live() }, { app.player().also { player = it } }, pictures, {})
                }
            }
        }
        awaitText(channels.first().name)
        return id
    }

    private fun startWithThree() = start(channel("1"), channel("2"), channel("3"))

    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
        rule.mainClock.advanceTimeBy(ms)
        rule.waitForIdle()
    }

    private fun await(what: String, condition: () -> Boolean) = rule.waitUntil(what, 10_000) {
        shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
        rule.waitForIdle()
        condition()
    }

    private fun there(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }

    private fun awaitText(text: String) = await(text) { there(hasText(text, substring = true)) }

    private fun row(name: String) =
        rule.onNode(hasText(name) and hasClickAction() and hasAnyAncestor(hasScrollToIndexAction()))

    private fun picture() = rule.onNodeWithContentDescription("Picture")

    private fun button(name: String) = rule.onNode((hasText(name) or hasContentDescription(name)) and hasClickAction())

    private fun hasButton(name: String) = there((hasText(name) or hasContentDescription(name)) and hasClickAction())

    private fun play(name: String = "Channel 1") {
        row(name).performClick()
        await("$name plays") { app.stream.isOpen && app.stream.opens.last().item.title == name }
    }

    private fun showControls() {
        if (!hasButton("Pause") && !hasButton("Play")) picture().performClick()
        rule.waitForIdle()
    }

    private fun fullScreen() {
        showControls()
        button("Full screen").performClick()
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun swipe(from: Offset, by: Offset) {
        picture().performTouchInput { swipe(from, from + by, 200) }
        rule.waitForIdle()
    }

    private fun programme(id: Long, from: Int, title: String) = app.db.openHelper.writableDatabase.execSQL(
        "INSERT INTO Programme (playlistId, epgId, start, stop, title) VALUES (?, 'one', ?, ?, ?)",
        arrayOf<Any>(id, NOW + from * HOUR, NOW + (from + 1) * HOUR, title),
    )

    // Opening and closing

    @Test fun a_tap_opens_the_channel_above_the_same_list() {
        val id = start(channel("1", epgId = "one"), channel("2"))
        listOf("Evening News", "Weather").forEachIndexed { hour, title -> programme(id, hour, title) }

        play()

        picture().assertIsDisplayed()
        await("the program") { there(hasText("Evening News \u00b7 until", substring = true)) }
        rule.onNodeWithText("Next: Weather").assertIsDisplayed()
        row("Channel 1").assertIsSelected()
        row("Channel 2").assertIsDisplayed()
        assertFalse("The picture has the room of the title", there(hasText("All channels")))
        rule.onNode(hasText("Live") and isSelectable()).assertIsDisplayed()
        val bounds = picture().getUnclippedBoundsInRoot()
        assertEquals(16f / 9, (bounds.right - bounds.left) / (bounds.bottom - bounds.top), 0.02f)
    }

    @Test fun without_a_guide_there_is_only_the_name() {
        startWithThree()
        play()
        assertFalse(there(hasText("until", substring = true)) || there(hasText("Next:", substring = true)))
    }

    @Test fun another_tap_changes_the_channel() {
        startWithThree()
        play()
        play("Channel 2")
        row("Channel 2").assertIsSelected()
        assertEquals(1, app.stream.mostOpen)
        assertEquals("The same view all the time", 1, app.stream.views.distinct().size)
    }

    @Test fun the_channel_that_plays_is_in_sight_and_the_list_keeps_its_place() {
        start(*Array(200) { channel("$it", name = "Channel $it.") })
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(100)
        rule.waitForIdle()
        // Low enough to be under the edge of the shorter list.
        play("Channel 107.")
        pass(1_000)
        row("Channel 107.").assertIsDisplayed()

        player.zap(1)
        await("108") { player.channel.value?.key == "108" }
        pass(1_000)
        row("Channel 108.").assertIsDisplayed()

        back()
        await("the title") { there(hasText("All channels")) }
        assertFalse(there(hasText("Channel 0.")))
        row("Channel 108.").assertIsDisplayed()
    }

    @Test fun the_picture_stays_the_same_view_in_full_screen_and_back() {
        startWithThree()
        play()
        repeat(3) {
            fullScreen()
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, rule.activity.requestedOrientation)
            assertFalse("The list is out of reach", there(hasText("Channel 2")))
            button("Exit full screen").performClick()
            rule.waitForIdle()
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, rule.activity.requestedOrientation)
            row("Channel 2").assertIsDisplayed()
        }
        assertEquals(1, app.stream.views.size)
        assertEquals(1, app.stream.opens.size)
    }

    @Test fun back_goes_from_the_sheet_to_the_list() {
        startWithThree()
        play()
        fullScreen()
        app.stream.tracks.value = listOf(audio("0:0", "en"))
        rule.waitForIdle()
        button("Audio").performClick()
        awaitText("English")

        back()
        assertFalse(there(hasText("English")))
        back()
        row("Channel 2").assertIsDisplayed()
        assertTrue(app.stream.isOpen)
        back()
        assertFalse(there(hasContentDescription("Picture")))
        await("the stream ends") { !app.stream.isOpen }
        assertFalse("The next Back leaves the app", rule.runOnIdle { rule.activity.onBackPressedDispatcher.hasEnabledCallbacks() })
    }

    @Test fun another_tab_closes_the_player() {
        startWithThree()
        play()
        rule.onNode(hasText("Movies") and isSelectable()).performClick()
        await("the stream ends") { !app.stream.isOpen }
        rule.onNode(hasText("Live") and isSelectable()).performClick()
        awaitText("All channels")
        assertFalse(there(hasContentDescription("Picture")))
    }

    @Test fun a_lost_login_leads_to_the_form() {
        startWithThree()
        app.box.lost = true
        row("Channel 1").performClick()
        awaitText("Enter your login again.")
        button("Enter login").performClick()
        awaitText("Edit playlist")
        assertFalse(there(hasContentDescription("Picture")))
    }

    // The controls

    @Test fun the_controls_hide_after_a_tap_or_three_seconds() {
        startWithThree()
        play()
        assertFalse(hasButton("Full screen"))
        picture().performClick()
        assertTrue(hasButton("Full screen"))
        pass(2_500)
        assertTrue(hasButton("Full screen"))
        pass(1_000)
        assertFalse(hasButton("Full screen"))

        // Next to the button in the middle.
        repeat(2) { picture().performTouchInput { click(percentOffset(0.25f, 0.5f)) } }
        pass(300)
        assertFalse(hasButton("Full screen"))
    }

    @Test fun the_controls_stay_while_a_finger_is_down() {
        startWithThree()
        play()
        picture().performClick()
        button("Full screen").performTouchInput { down(center) }
        pass(5_000)
        assertTrue(hasButton("Full screen"))
        button("Full screen").performTouchInput { cancel() }
        pass(4_000)
        assertFalse(hasButton("Full screen"))
    }

    @Test fun every_control_is_large_enough_and_says_what_it_does() {
        startWithThree()
        play()
        app.stream.tracks.value = listOf(audio("0:0", "en"), text("1:0", "en"))
        showControls()
        for (name in listOf("Add to favorites", "Full screen", "Pause")) {
            button(name).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
        fullScreen()
        for (name in listOf("Add to favorites", "Audio", "Subtitles", "Aspect ratio", "Lock", "Exit full screen", "Pause")) {
            button(name).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
        rule.onNodeWithText("LIVE").assertIsDisplayed()
    }

    @Test fun without_picture_in_picture_there_is_no_button_for_it() {
        startWithThree()
        play()
        showControls()
        assertFalse(hasButton("Picture in picture"))
    }

    @Test fun the_star_adds_and_removes_a_favorite() {
        startWithThree()
        play()
        showControls()
        button("Add to favorites").performClick()
        await("the star is full") { hasButton("Remove from favorites") }
        fullScreen()
        button("Remove from favorites").performClick()
        await("the star is empty") { hasButton("Add to favorites") }
    }

    @Test fun a_paused_channel_offers_to_play() {
        startWithThree()
        play()
        showControls()
        button("Pause").performClick()
        pass(4_000)
        assertFalse(hasButton("Full screen"))
        button("Play").assertIsDisplayed()
        assertFalse(app.stream.views.last()!!.keepScreenOn)
        button("Play").performClick()
        pass(100)
        assertTrue(app.stream.views.last()!!.keepScreenOn)
    }

    // Full screen

    @Test @Config(qualifiers = "w800dp-h400dp-land-xhdpi") fun swipes_change_the_channel_only_in_full_screen() {
        startWithThree()
        play()
        val (left, right) = Offset(-300f, 0f) to Offset(300f, 0f)
        swipe(Offset(500f, 200f), left)
        pass(1_000)
        assertEquals("1", player.channel.value?.key)

        fullScreen()
        swipe(Offset(800f, 400f), left)
        await("the next") { player.channel.value?.key == "2" }
        assertFalse("It began on the button in the middle, which was not pressed", "pause" in app.stream.log)
        assertTrue("Its name shows at once", there(hasText("Channel 2")))
        swipe(Offset(800f, 400f), right)
        await("the one before") { player.channel.value?.key == "1" }
        // From the edge it is for Android, and up and down is not a change.
        swipe(Offset(1590f, 400f), left)
        swipe(Offset(800f, 400f), Offset(-100f, -300f))
        swipe(Offset(800f, 400f), Offset(-60f, 0f))
        pass(1_000)
        assertEquals("1", player.channel.value?.key)
    }

    @Test @Config(qualifiers = "w800dp-h400dp-land-xhdpi") fun a_locked_picture_only_offers_to_unlock() {
        startWithThree()
        play()
        fullScreen()
        button("Lock").performClick()
        pass(500)
        assertFalse(hasButton("Exit full screen") || hasButton("Unlock"))
        swipe(Offset(800f, 400f), Offset(-300f, 0f))
        pass(1_000)
        assertEquals("1", player.channel.value?.key)

        back()
        assertTrue(hasButton("Unlock"))
        assertFalse(hasButton("Exit full screen"))
        pass(4_000)
        assertFalse(hasButton("Unlock"))
        picture().performClick()
        button("Unlock").performClick()
        rule.waitForIdle()
        assertTrue(hasButton("Exit full screen"))
    }

    @Test fun the_aspect_ratio_is_chosen_in_a_sheet() {
        startWithThree()
        play()
        fullScreen()
        button("Aspect ratio").performClick()
        rule.onNode(hasText("Fit") and isSelectable()).assertIsSelected()
        pass(300)
        assertFalse("The sheet has the picture to itself", hasButton("Lock"))
        rule.onNode(hasText("Zoom") and isSelectable()).performClick()
        await("zoom") { player.aspect.value == Aspect.ZOOM }
    }

    // Tracks

    private fun audio(id: String, language: String?, selected: Boolean = false, playable: Boolean = true) =
        Track(id, TrackKind.AUDIO, language, null, selected, playable)

    private fun text(id: String, language: String?) = Track(id, TrackKind.TEXT, language, null, false, true)

    @Test fun tracks_are_chosen_by_name_and_those_that_cannot_play_are_said() {
        startWithThree()
        play()
        app.stream.tracks.value =
            listOf(audio("0:0", "en", selected = true), audio("1:0", null), audio("2:0", "de", playable = false), text("3:0", "sr"))
        fullScreen()
        button("Audio").performClick()
        rule.onNode(hasText("English") and isSelectable()).assertIsSelected()
        rule.onNode(hasText("German") and isSelectable()).assertIsNotEnabled()
        rule.onNode(hasText("Track 2") and isSelectable()).performClick()
        rule.waitForIdle()
        assertTrue("choose AUDIO 1:0" in app.stream.log)

        showControls()
        button("Subtitles").performClick()
        rule.onNode(hasText("Off") and isSelectable()).assertIsSelected()
        rule.onNode(hasText("Serbian") and isSelectable()).performClick()
        rule.waitForIdle()
        assertTrue("choose TEXT 3:0" in app.stream.log)
    }

    @Test fun without_tracks_there_is_nothing_to_choose() {
        startWithThree()
        play()
        fullScreen()
        button("Subtitles").assertIsNotEnabled()
    }

    // What the picture says

    private val busy = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)

    @Test fun a_slow_opening_shows_that_it_is_going_on() {
        app.stream.onOpen = {}
        startWithThree()
        play()
        assertFalse(there(busy))
        pass(700)
        assertTrue(there(busy))
        rule.runOnUiThread { app.stream.ready() }
        pass(100)
        assertFalse(there(busy))
    }

    @Test fun reconnecting_is_said() {
        startWithThree()
        play()
        app.stream.onOpen = {}
        rule.runOnUiThread { app.stream.fail(FailReason.UNREACHABLE) }
        pass(100)
        rule.onNodeWithText("Reconnecting\u2026").assertIsDisplayed()
    }

    @Test fun a_channel_that_fails_says_why_and_offers_the_next() {
        app.stream.onOpen = { if (it.item.key != "2") app.stream.fail(FailReason.UNSUPPORTED, forGood = true) else app.stream.ready() }
        startWithThree()
        play0()
        rule.onNodeWithText("This format isn't supported.").assertIsDisplayed()
        assertFalse(app.stream.views.last()!!.keepScreenOn)
        button("Retry").performClick()
        await("another try") { app.stream.opens.size == 2 }
        awaitText("This channel isn't working.")
        button("Next channel").performClick()
        await("the next") { player.channel.value?.key == "2" && app.stream.isOpen }
        pass(100)
        assertFalse(there(hasText("This channel isn't working.")))
    }

    private fun play0() {
        row("Channel 1").performClick()
        awaitText("This channel isn't working.")
    }

    @Test fun a_channel_without_a_picture_shows_its_name() {
        app.stream.picture.value = null
        startWithThree()
        play()
        assertFalse("Not while the picture may still come", there(hasContentDescription("Channel 1")))
        pass(800)
        rule.onNodeWithContentDescription("Channel 1").assertIsDisplayed()
    }

    @Test fun in_picture_in_picture_there_is_only_the_picture() {
        startWithThree()
        play()
        showControls()
        rule.runOnUiThread { player.screen.isPictureInPicture = true }
        rule.waitForIdle()
        assertFalse(there(hasText("Channel 1")) || hasButton("Full screen") || there(hasText("Live")))
        val whole = rule.onAllNodes(isRoot()).fetchSemanticsNodes().first().size
        val surface = app.stream.views.last()!!
        assertEquals(whole.width, surface.width)

        rule.runOnUiThread { player.screen.isPictureInPicture = false }
        rule.waitForIdle()
        row("Channel 2").assertIsDisplayed()
        assertEquals(1, app.stream.opens.size)
    }

    // Other sizes

    @Test @Config(qualifiers = "w1280dp-h900dp-land-mdpi") fun a_tablet_shows_the_menu_the_list_and_the_picture_together() {
        val id = start(channel("1", epgId = "one"), channel("2"))
        listOf("Evening News", "Weather", "Film").forEachIndexed { hour, title -> programme(id, hour, title) }
        play()
        rule.onNodeWithText("All channels").assertIsDisplayed()
        val list = row("Channel 2").getUnclippedBoundsInRoot()
        val picture = picture().getUnclippedBoundsInRoot()
        assertTrue(rule.onNode(hasText("Live") and isSelectable()).getUnclippedBoundsInRoot().right <= list.left)
        assertTrue(list.right <= picture.left)
        awaitText("Weather")
        rule.onNodeWithText("Next").assertIsDisplayed()
        rule.onNodeWithText("Film", substring = true).assertIsDisplayed()

        fullScreen()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, rule.activity.requestedOrientation)
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f) fun large_text_on_a_small_phone_leaves_room_for_the_list() {
        val id = start(channel("1", epgId = "one"), channel("2"))
        listOf("Evening News", "Weather").forEachIndexed { hour, title -> programme(id, hour, title) }
        play()
        pass(1_000)
        row("Channel 1").assertIsDisplayed()
        app.stream.onOpen = { app.stream.fail(FailReason.REFUSED, forGood = true) }
        rule.runOnUiThread { app.stream.fail(FailReason.REFUSED, forGood = true) }
        awaitText("This channel isn't working.")
    }

    // Logins

    @Test fun the_login_is_neither_saved_nor_readable_on_the_screen() {
        startWithThree()
        play()
        fullScreen()
        val bundle = Bundle()
        val shown = rule.onAllNodes(SemanticsMatcher("any") { true }).fetchSemanticsNodes().flatMap { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } +
                node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } +
                listOfNotNull(node.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label)
        }
        assertTrue("Channel 1" in shown)
        rule.runOnUiThread {
            InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(rule.activity, bundle)
        }
        val parcel = Parcel.obtain()
        parcel.writeBundle(bundle)
        val bytes = parcel.marshall()
        parcel.recycle()
        val saved = String(bytes, Charsets.UTF_8) + String(bytes, Charsets.UTF_16LE) +
            String(bytes, 1, bytes.size - 1, Charsets.UTF_16LE)
        assertFalse((shown + saved).any { "secret" in it || app.address in it })
    }
}
