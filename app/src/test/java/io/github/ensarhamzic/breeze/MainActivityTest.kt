package io.github.ensarhamzic.breeze

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.provider.Settings
import android.view.View
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ActivityScenario
import io.github.ensarhamzic.breeze.data.ThemeMode
import io.github.ensarhamzic.breeze.data.refresh.ScheduledApp
import io.github.ensarhamzic.breeze.ui.FinishFrames
import io.github.ensarhamzic.breeze.ui.clockPattern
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

    /** English has other rules for numbers than Serbian, where 21 counts like 1. */
    @Test @Config(qualifiers = "sr") fun the_texts_follow_english_rules_on_any_phone() {
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                assertEquals("21 channels", it.resources.getQuantityString(R.plurals.channels, 21, 21))
                assertEquals("28,021 channels", it.resources.getQuantityString(R.plurals.channels, 28_021, 28_021))
                assertEquals("The clock is that of the phone", "HH:mm", clockPattern(it))
            }
        }
    }

    @Test @Config(qualifiers = "ar") fun nothing_is_mirrored() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { assertEquals(View.LAYOUT_DIRECTION_LTR, it.window.decorView.layoutDirection) }
        }
    }

    @Test @Config(qualifiers = "sr-w400dp-h800dp-port-night", fontScale = 2f) fun the_rest_is_as_the_phone_says_also_when_it_changes() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var found: Configuration
            fun shown(): Configuration {
                scenario.onActivity { found = it.resources.configuration }
                return found
            }
            assertEquals("en", shown().locales[0].language)
            assertEquals(2f, shown().fontScale)
            assertEquals(Configuration.UI_MODE_NIGHT_YES, shown().uiMode and Configuration.UI_MODE_NIGHT_MASK)
            assertEquals(400 to 800, shown().run { screenWidthDp to screenHeightDp })

            RuntimeEnvironment.setQualifiers("+w800dp-h400dp-land-notnight")
            RuntimeEnvironment.setFontScale(1.5f)
            scenario.recreate()

            assertEquals(1.5f, shown().fontScale)
            assertEquals(Configuration.UI_MODE_NIGHT_NO, shown().uiMode and Configuration.UI_MODE_NIGHT_MASK)
            // Not the language: Robolectric puts that of the phone over everything here, and Android does not.
            assertEquals(800 to 400, shown().run { screenWidthDp to screenHeightDp })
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
