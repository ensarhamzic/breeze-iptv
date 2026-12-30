package io.github.ensarhamzic.breeze

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.graphics.drawable.ColorDrawable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ActivityScenario
import io.github.ensarhamzic.breeze.data.ThemeMode
import io.github.ensarhamzic.breeze.data.refresh.ScheduledApp
import io.github.ensarhamzic.breeze.ui.FinishFrames
import io.github.ensarhamzic.breeze.ui.waitUntil
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = ScheduledApp::class)
class MainActivityTest {
    @get:Rule val frames = FinishFrames()

    private val app get() = RuntimeEnvironment.getApplication() as BreezeApp

    private fun choose(theme: ThemeMode) = runBlocking { app.container.settings.update { it.copy(theme = theme) } }

    @Test fun the_window_has_the_colors_of_the_choice_without_a_restart() {
        choose(ThemeMode.DARK)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var first: MainActivity
            scenario.onActivity { first = it }
            fun background() = (first.window.decorView.background as? ColorDrawable)?.color
            waitUntil("dark") { background() == Color(0xFF101A1F).toArgb() }

            choose(ThemeMode.LIGHT)

            waitUntil("light") { background() == Color(0xFFEEF2F2).toArgb() }
            scenario.onActivity { assertEquals(first, it) }
        }
    }

    /** Below Android 12 Android would show a window in the colors of the system first. */
    @Test @Config(sdk = [30]) fun an_old_android_shows_no_window_before_the_app() =
        assertEquals(true, app.resources.getBoolean(R.bool.no_window_before_the_app))

    @Test fun a_new_android_does() = assertEquals(false, app.resources.getBoolean(R.bool.no_window_before_the_app))

    /** Android also tells the app about the choice as a change of its mode. A foldable can change the density. */
    @Test fun a_change_of_the_mode_or_the_screen_does_not_restart() {
        val handled = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0).configChanges
        val expected = ActivityInfo.CONFIG_UI_MODE or ActivityInfo.CONFIG_DENSITY or ActivityInfo.CONFIG_KEYBOARD or
            ActivityInfo.CONFIG_KEYBOARD_HIDDEN or ActivityInfo.CONFIG_NAVIGATION
        assertEquals(expected, handled and expected)
    }
}
