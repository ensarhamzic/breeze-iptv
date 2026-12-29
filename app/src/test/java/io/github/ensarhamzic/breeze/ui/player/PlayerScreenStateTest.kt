package io.github.ensarhamzic.breeze.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PHONE = 411
private const val TABLET = 900

class PlayerScreenStateTest {
    private val state = PlayerScreenState()

    private fun window(landscape: Boolean, smallest: Int = PHONE, isWatching: Boolean = true, isWhole: Boolean = true) =
        state.windowChanged(landscape, smallest, isWatching, isWhole)

    @Test fun a_tap_shows_the_controls_and_another_one_hides_them() {
        state.tap()
        assertTrue(state.isShown)
        state.tap()
        assertFalse(state.isShown)
    }

    @Test fun everything_that_shows_them_starts_their_time_over() {
        state.show()
        val touches = state.touches
        state.show()
        assertTrue(state.touches != touches)
    }

    @Test fun back_goes_one_step_at_a_time() {
        window(landscape = false)
        state.enterFullScreen()
        state.open(PlayerSheet.AUDIO)

        assertTrue(state.back())
        assertNull(state.sheet)
        assertEquals(FullScreen.ASKED, state.fullScreen)

        state.lock()
        assertFalse(state.isShown)
        assertTrue(state.back())
        assertTrue("Only shows how to unlock", state.isLocked && state.isShown)
        assertTrue(state.back())
        assertTrue("Never leaves while locked", state.isLocked && state.fullScreen != null)

        state.unlock()
        assertTrue(state.back())
        assertNull(state.fullScreen)
        assertFalse("Nothing is left but to close the player", state.back())
    }

    @Test fun the_button_wants_landscape_until_it_is_left() {
        window(landscape = false)
        state.enterFullScreen()
        assertTrue(state.wantsLandscape)
        // The window follows. Then the phone is held upright, which a tablet that isn't turned by force can say.
        window(landscape = true)
        window(landscape = false)
        assertEquals(FullScreen.ASKED, state.fullScreen)
        state.leaveFullScreen()
        assertFalse(state.wantsLandscape)
    }

    @Test fun a_large_tablet_stays_as_it_is_held() {
        window(landscape = false, smallest = TABLET)
        state.enterFullScreen()
        assertEquals(FullScreen.ASKED, state.fullScreen)
        assertFalse(state.wantsLandscape)
    }

    @Test fun turning_the_phone_enters_and_turning_it_back_leaves() {
        window(landscape = false)
        window(landscape = true)
        assertEquals(FullScreen.TURNED, state.fullScreen)
        assertFalse("Otherwise turning it back would not be noticed", state.wantsLandscape)
        window(landscape = false)
        assertNull(state.fullScreen)
    }

    @Test fun turning_means_nothing_without_a_channel_on_a_tablet_or_next_to_another_app() {
        window(landscape = false, isWatching = false)
        window(landscape = true, isWatching = false)
        assertNull(state.fullScreen)
        window(landscape = true)
        assertNull("It was turned before the channel was opened", state.fullScreen)

        window(landscape = false, smallest = TABLET)
        window(landscape = true, smallest = TABLET)
        assertNull(state.fullScreen)

        window(landscape = false)
        window(landscape = true, isWhole = false)
        assertNull(state.fullScreen)
    }

    @Test fun leaving_while_still_held_sideways_does_not_enter_again() {
        window(landscape = false)
        window(landscape = true)
        state.leaveFullScreen()
        window(landscape = true)
        assertNull(state.fullScreen)
    }

    @Test fun the_lock_holds_the_picture_sideways() {
        window(landscape = false)
        window(landscape = true)
        state.lock()
        assertTrue(state.wantsLandscape)
        window(landscape = false)
        assertEquals(FullScreen.TURNED, state.fullScreen)
    }

    @Test fun a_locked_screen_only_offers_to_unlock() {
        state.enterFullScreen()
        state.lock()
        state.open(PlayerSheet.ASPECT)
        assertNull(state.sheet)
        state.tap()
        assertTrue(state.isShown && state.isLocked)
        state.unlock()
        assertTrue(state.isShown && !state.isLocked)
    }

    @Test fun closing_the_player_forgets_everything_about_the_screen() {
        window(landscape = false)
        state.enterFullScreen()
        state.open(PlayerSheet.AUDIO)
        state.reset()
        assertNull(state.fullScreen)
        assertNull(state.sheet)
        assertFalse(state.isShown || state.isLocked || state.wantsLandscape)
    }

    @Test fun the_picture_still_covers_the_screen_until_the_phone_has_turned_back() {
        val screen = PlayerScreenState()
        screen.windowChanged(landscape = false, smallestWidth = 400, isWatching = true)
        screen.enterFullScreen()
        screen.windowChanged(landscape = true, smallestWidth = 400, isWatching = true)
        screen.leaveFullScreen()
        assertTrue(screen.isTurning)
        assertFalse(screen.wantsLandscape)
        screen.windowChanged(landscape = false, smallestWidth = 400, isWatching = true)
        assertFalse(screen.isTurning)
        assertNull(screen.fullScreen)
    }

    @Test fun a_phone_that_is_held_sideways_does_not_turn_back() {
        val screen = PlayerScreenState()
        screen.windowChanged(landscape = false, smallestWidth = 400, isWatching = true)
        screen.windowChanged(landscape = true, smallestWidth = 400, isWatching = true)
        screen.leaveFullScreen()
        assertFalse("It was turned by hand", screen.isTurning)

        screen.enterFullScreen()
        screen.leaveFullScreen()
        assertTrue(screen.isTurning)
        screen.stayed()
        assertFalse(screen.isTurning)
    }

    @Test fun closing_the_player_does_not_wait_for_the_phone() {
        val screen = PlayerScreenState()
        screen.windowChanged(landscape = true, smallestWidth = 400, isWatching = true)
        screen.enterFullScreen()
        screen.reset()
        assertFalse(screen.isTurning)
    }
}
