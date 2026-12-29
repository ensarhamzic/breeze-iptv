package io.github.ensarhamzic.breeze.ui.player

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import io.github.ensarhamzic.breeze.MainActivity
import io.github.ensarhamzic.breeze.playback.FailReason
import io.github.ensarhamzic.breeze.playback.PictureSize
import io.github.ensarhamzic.breeze.playback.PlayState
import io.github.ensarhamzic.breeze.ui.channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

private const val WINDOW = "Picture in picture"
private const val FAILED = "This channel isn't working."
private const val RECONNECTING = "Reconnecting\u2026"

/** Picture in picture. What Android does about it is played by the test. */
class SmallWindowTest : PlayerTest() {
    @Before fun allow() = shadowOf(rule.activity.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)

    private val asked get() = rule.activity.isInPictureInPictureMode

    /** Android says that the window became small, or large or closed. */
    private fun becomes(small: Boolean) {
        rule.runOnUiThread { rule.activity.onPictureInPictureModeChanged(small, rule.activity.resources.configuration) }
        rule.waitForIdle()
    }

    private fun shrink() {
        showControls()
        button(WINDOW).performClick()
        rule.waitForIdle()
        assertTrue("It was not asked for", asked)
        becomes(small = true)
    }

    /** The button in the small window. */
    private fun press() {
        rule.activity.sendBroadcast(Intent("io.github.ensarhamzic.breeze.TOGGLE_PLAYING").setPackage(rule.activity.packageName))
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    private fun state() = player.controller.state.value

    private fun fail(forGood: Boolean = false) = rule.runOnUiThread { app.stream.fail(FailReason.UNREACHABLE, forGood) }

    private fun awaitFailed() = await("it fails") { pass(1_000); state() is PlayState.Failed }

    private fun hasControls() = hasButton("Full screen") || hasButton("Pause") || hasButton(WINDOW) || hasButton("Retry")

    // When it can start

    @Test fun it_starts_only_from_something_that_plays_or_will_again() {
        app.stream.onOpen = {}
        startWithThree()
        play()
        showControls()
        button(WINDOW).assertIsNotEnabled()

        rule.runOnUiThread { app.stream.ready() }
        rule.waitForIdle()
        button(WINDOW).assertIsEnabled()
        fail()
        rule.waitForIdle()
        assertTrue(state() is PlayState.Opening)
        button(WINDOW).assertIsEnabled()

        await("it plays again") { app.stream.isOpen }
        rule.runOnUiThread { app.stream.ready() }
        rule.runOnUiThread { player.togglePlaying() }
        rule.waitForIdle()
        showControls()
        button(WINDOW).assertIsNotEnabled()

        rule.runOnUiThread { player.togglePlaying() }
        await("it plays") { state() == PlayState.Playing }
        fail(forGood = true)
        rule.runOnUiThread { player.screen.show() }
        rule.waitForIdle()
        button(WINDOW).assertIsNotEnabled()
        assertFalse(asked)
    }

    @Test fun it_starts_by_itself_only_then() {
        val window = SmallWindow(rule.activity)
        fun starts(state: PlayState, hasPlayed: Boolean): Boolean {
            window.update(state, hasPlayed, null)
            return window.params().isAutoEnterEnabled
        }
        assertTrue(starts(PlayState.Playing, true))
        assertTrue(starts(PlayState.Opening(1), true))
        assertFalse(starts(PlayState.Opening(0), false))
        assertFalse(starts(PlayState.Opening(2), false))
        for (state in listOf(PlayState.Idle, PlayState.Paused, PlayState.Ended, PlayState.Failed(FailReason.LOST))) {
            assertFalse("$state", starts(state, true))
            window.enter()
            assertFalse("$state", asked)
        }
    }

    @Test fun its_button_does_what_it_says() {
        val window = SmallWindow(rule.activity)
        fun label(state: PlayState): String {
            window.update(state, true, null)
            return window.params().actions.single().title.toString()
        }
        assertEquals("Pause", label(PlayState.Playing))
        assertEquals("Pause", label(PlayState.Opening(1)))
        assertEquals("Play", label(PlayState.Paused))
        assertEquals("Retry", label(PlayState.Failed(FailReason.LOST)))
    }

    /** Before Android 12. Only the number is that of Android 11: no older one is here to run on. */
    @Test fun on_older_phones_it_starts_when_the_app_is_left() {
        app.stream.onOpen = {}
        startWithThree()
        play()
        val leave = {
            rule.runOnUiThread { ReflectionHelpers.callInstanceMethod<Unit>(rule.activity, "onUserLeaveHint") }
            rule.waitForIdle()
        }
        val now = Build.VERSION.SDK_INT
        try {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.R)
            leave()
            assertFalse("Nothing has played yet", asked)
            rule.runOnUiThread { app.stream.ready() }
            rule.waitForIdle()
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", now)
            leave()
            assertFalse("From Android 12 on it starts without this", asked)
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.R)
            leave()
            assertTrue(asked)
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", now)
        }
    }

    // While it is small

    @Test fun it_shows_only_the_picture_even_if_the_controls_were_on() {
        startWithThree()
        play()
        showControls()
        assertTrue(hasControls())
        // With Home, so nothing was pressed in the app.
        becomes(small = true)
        assertFalse(hasControls() || there(hasText("Channel 1")) || there(hasContentDescription("Picture")))
        becomes(small = false)
        assertFalse(hasControls())
        assertTrue(there(hasContentDescription("Picture")))
        assertEquals(1, app.stream.opens.size)
    }

    @Test fun it_says_that_the_channel_reconnects_or_does_not_work() {
        startWithThree()
        play()
        shrink()
        app.stream.onOpen = {}
        fail()
        pass(100)
        rule.onNodeWithText(RECONNECTING).assertIsDisplayed()
        assertFalse(hasControls())

        app.stream.onOpen = { app.stream.fail(FailReason.UNREACHABLE) }
        awaitFailed()
        rule.onNodeWithText(FAILED).assertIsDisplayed()
        assertFalse(there(hasText(RECONNECTING)))
        assertFalse("Nothing can be tapped there", hasControls() || hasButton("Next channel"))
    }

    @Test fun its_button_pauses_plays_and_tries_again() {
        startWithThree()
        play()
        shrink()
        press()
        assertEquals(PlayState.Paused, state())
        press()
        assertEquals(PlayState.Playing, state())

        app.stream.onOpen = { app.stream.fail(FailReason.UNREACHABLE) }
        fail()
        awaitFailed()
        val before = app.stream.opens.size
        press()
        pass(400)
        assertTrue("It tries again", app.stream.opens.size > before)
        awaitFailed()
        app.stream.onOpen = { app.stream.ready() }
        player.controller.networkReturned()
        await("It returns with the network") { state() == PlayState.Playing }
    }

    // How it ends

    @Test fun made_large_again_it_plays_on() {
        startWithThree()
        play()
        shrink()
        becomes(small = false)
        assertEquals("1", player.channel.value?.key)
        assertEquals(1, app.stream.opens.size)
        assertTrue(app.stream.isOpen)
    }

    @Test fun closed_it_stops_and_the_app_is_upright() {
        startWithThree()
        play()
        fullScreen()
        button(WINDOW).performClick()
        becomes(small = true)
        // Android stops the activity first, and says only then that the window is gone.
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.onActivity {
            it.onPictureInPictureModeChanged(false, it.resources.configuration)
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, it.requestedOrientation)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(player.channel.value)
        assertFalse(app.stream.isOpen)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Test fun with_the_screen_off_the_stream_rests() {
        startWithThree()
        play()
        shrink()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        player.controller.appLeft()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(app.stream.isOpen)
        assertEquals("1", player.channel.value?.key)

        player.controller.appReturned()
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        await("it plays again") { app.stream.isOpen }
        assertTrue(player.screen.isPictureInPicture)
        // Only the small window is seen, not the app.
        player.controller.appLeft()
        pass(1_000)
        assertTrue(app.stream.isOpen)
    }

    // The rest of the app

    @Test fun a_moving_picture_does_not_draw_the_app_again() {
        app.playlistWith(listOf(channel("1")))
        player = app.player()
        var drawn = 0
        lateinit var window: SmallWindow
        rule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                window = rememberSmallWindow(player)!!
                SideEffect { drawn++ }
            }
        }
        rule.waitForIdle()
        val before = drawn
        repeat(5) {
            rule.runOnUiThread { window.movedTo(Rect(0, it, 400, it + 200)) }
            rule.waitForIdle()
            assertEquals(Rect(0, it, 400, it + 200), window.params().sourceRectHint)
        }
        assertEquals(before, drawn)
        // The window itself is not where it grows from.
        rule.runOnUiThread { window.update(PlayState.Playing, true, PictureSize(1280, 720, 1f)); window.enter() }
        rule.runOnUiThread { window.movedTo(Rect(0, 0, 90, 50)) }
        assertEquals(Rect(0, 4, 400, 204), window.params().sourceRectHint)
    }

    @Test fun there_is_never_a_second_window_of_the_app() {
        val info = rule.activity.packageManager.getActivityInfo(ComponentName(rule.activity, MainActivity::class.java), 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
    }
}
