package io.github.ensarhamzic.breeze.ui.player

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import coil3.ImageLoader
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.playback.PictureSize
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
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The player inside the whole app, with a player that plays nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp-xhdpi")
abstract class PlayerTest {
    @get:Rule(order = 0) val folder = TemporaryFolder()

    @get:Rule(order = 1) val frames = FinishFrames()

    @get:Rule(order = 2) val rule = createAndroidComposeRule<ComponentActivity>()

    protected lateinit var app: TestApp
    protected lateinit var player: PlayerViewModel

    @Before fun open() {
        app = TestApp(folder.root)
        app.stream.picture.value = PictureSize(1280, 720, 1f)
    }

    @After fun close() {
        rule.activityRule.scenario.onActivity { it.setContent {} }
        rule.waitForIdle()
        app.close()
    }

    protected val pictures by lazy { Pictures(ImageLoader(rule.activity)) }

    protected fun start(vararg channels: Item): Long {
        val id = app.playlistWith(channels.toList())
        show()
        awaitText(channels.first().name)
        return id
    }

    /** Also for an activity that was made again. */
    protected open fun show() {
        rule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                BreezeTheme(dark = true) {
                    BreezeShell(app.playlists, { app.live() }, app::vod, app::detail, { app.search() }, { app.player().also { player = it } }, { app.settingsScreen() }, pictures, {})
                }
            }
        }
    }

    protected fun startWithThree() = start(channel("1"), channel("2"), channel("3"))

    protected fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
        rule.mainClock.advanceTimeBy(ms)
        rule.waitForIdle()
    }

    protected fun await(what: String, condition: () -> Boolean) = rule.waitUntil(what, 10_000) {
        shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
        rule.waitForIdle()
        condition()
    }

    protected fun there(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }

    protected fun awaitText(text: String) = await(text) { there(hasText(text, substring = true)) }

    protected fun row(name: String) =
        rule.onNode(hasText(name) and hasClickAction() and hasAnyAncestor(hasScrollToIndexAction()))

    protected fun picture() = rule.onNodeWithContentDescription("Picture")

    protected fun button(name: String) = rule.onNode((hasText(name) or hasContentDescription(name)) and hasClickAction())

    protected fun hasButton(name: String) = there((hasText(name) or hasContentDescription(name)) and hasClickAction())

    protected fun play(name: String = "Channel 1") {
        row(name).performClick()
        await("$name plays") { isOpen(name) }
    }

    /** The stream that is open is that of the channel or movie with this name. */
    protected fun isOpen(name: String): Boolean {
        val shown = player.channel.value
        return app.stream.isOpen && shown?.name == name && app.stream.opens.last().item.key == shown.key
    }

    protected fun showControls() {
        if (!hasButton("Pause") && !hasButton("Play")) picture().performClick()
        rule.waitForIdle()
    }

    protected fun fullScreen() {
        showControls()
        button("Full screen").performClick()
        rule.waitForIdle()
    }

    protected fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    protected fun swipe(from: Offset, by: Offset) {
        picture().performTouchInput { swipe(from, from + by, 200) }
        rule.waitForIdle()
    }

    protected fun programme(id: Long, from: Int, title: String) = app.db.openHelper.writableDatabase.execSQL(
        "INSERT INTO Programme (playlistId, epgId, start, stop, title) VALUES (?, 'one', ?, ?, ?)",
        arrayOf<Any>(id, NOW + from * HOUR, NOW + (from + 1) * HOUR, title),
    )
}
