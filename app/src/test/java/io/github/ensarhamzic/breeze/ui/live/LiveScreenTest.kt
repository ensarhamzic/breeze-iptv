package io.github.ensarhamzic.breeze.ui.live

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.viewModelScope
import coil3.ColorImage
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.size.Size
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.ui.FinishFrames
import io.github.ensarhamzic.breeze.ui.HOUR
import io.github.ensarhamzic.breeze.ui.Held
import io.github.ensarhamzic.breeze.ui.NOW
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.account
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.response
import io.github.ensarhamzic.breeze.ui.shell.ChannelRow
import io.github.ensarhamzic.breeze.ui.shell.ChannelRowPlaceholder
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.shell.firstLetter
import io.github.ensarhamzic.breeze.ui.theme.BreezeTheme
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp-xhdpi")
class LiveScreenTest {
    @get:Rule(order = 0) val folder = TemporaryFolder()

    @get:Rule(order = 1) val frames = FinishFrames()

    @get:Rule(order = 2) val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: TestApp
    private lateinit var live: LiveViewModel
    private val played = ArrayList<String>()
    private val logos = CopyOnWriteArrayList<String>()
    private val logoSizes = CopyOnWriteArrayList<Size>()

    /** Knows every logo except the broken ones, without a network. */
    private val pictures by lazy { Pictures(loader) }

    private val loader by lazy {
        ImageLoader.Builder(rule.activity).components {
            add(object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    val address = chain.request.data.toString()
                    logos += address
                    logoSizes += chain.size
                    if ("broken" in address) return ErrorResult(null, chain.request, IllegalStateException("broken"))
                    val image = ColorImage(androidx.compose.ui.graphics.Color.Green.toArgb(), 10, 10)
                    return SuccessResult(image, chain.request, DataSource.NETWORK)
                }
            })
        }.build()
    }

    @Before fun open() {
        app = TestApp(folder.root)
    }

    @After fun close() {
        rule.activityRule.scenario.onActivity { it.setContent {} }
        rule.waitForIdle()
        app.close()
    }

    /** Whether the Live tab is the open one. */
    private var onTab by mutableStateOf(true)

    private var playing by mutableStateOf<Item?>(null)

    /** What the player above the list takes. */
    private var above by mutableStateOf(0.dp)

    private fun start() {
        live = app.live()
        rule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                // Like the menu: a tab that is left keeps only what it saves.
                val tabs = rememberSaveableStateHolder()
                BreezeTheme(dark = true) {
                    if (onTab) {
                        tabs.SaveableStateProvider("live") {
                            Column {
                                Spacer(Modifier.height(above))
                                LiveScreen(live, pictures, onPlay = { channel, _ -> played += channel.key }, playing = playing)
                            }
                        }
                    }
                }
            }
        }
        await("the state") { live.state.value != null }
    }

    private fun startWith(vararg channels: Item): Long =
        app.playlistWith(channels.toList()).also {
            start()
            awaitText(channels.first().name)
        }

    private fun there(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** Lets the time of the main thread pass too, where the ViewModel waits. */
    private fun await(what: String, condition: () -> Boolean) = rule.waitUntil(what, 10_000) {
        shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
        rule.waitForIdle()
        condition()
    }

    private fun awaitText(text: String) = await(text) { there(hasText(text, substring = true)) }

    private fun awaitGone(text: String) = await("$text gone") { !there(hasText(text, substring = true)) }

    private fun row(name: String) = rule.onNode(hasText(name) and hasClickAction())

    private fun list() = rule.onNode(hasScrollToIndexAction())

    private fun inDialog(text: String) = rule.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    private fun openPanel() {
        rule.onNode(titleButton).performClick()
        awaitText("Find a category")
    }

    private val titleButton = SemanticsMatcher("opens the categories") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open categories"
    }

    private fun SemanticsNodeInteraction.act(label: String) {
        val action = fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }
        rule.runOnUiThread { action.action() }
    }

    private fun back() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

    private fun programme(id: Long, epgId: String, start: Long, stop: Long, title: String) =
        app.db.openHelper.writableDatabase.execSQL(
            "INSERT INTO Programme (playlistId, epgId, start, stop, title) VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any>(id, epgId, start, stop, title),
        )

    private fun favorite(id: Long, vararg keys: String) = runBlocking {
        keys.forEach { app.db.libraryDao().setFavorite(id, LIVE, it, true) }
    }

    private fun watched(id: Long, vararg keys: String) = runBlocking {
        keys.forEachIndexed { i, key ->
            app.db.libraryDao().recordWatch(Watch(id, LIVE, key, positionMs = 0, durationMs = 0, watchedAt = i.toLong()))
        }
    }

    private fun shelf(id: Long, shelf: Shelf) = runBlocking { app.settings.setShelf(id, LIVE, shelf) }

    private fun top(name: String): Dp = row(name).getUnclippedBoundsInRoot().top

    // Rows

    @Test fun a_row_shows_what_is_on_and_reads_as_one_item() {
        val id = app.playlistWith(listOf(channel("1", epgId = "one"), channel("2", epgId = "two"), channel("3")))
        programme(id, "one", NOW - HOUR, NOW + HOUR, "Evening News")
        favorite(id, "1")
        start()
        awaitText("Evening News")

        row("Channel 1").assert(hasText("Evening News")).assert(hasStateDescription("Favorite")).assertIsDisplayed()
        // No picture, letter or bar is there on its own.
        val texts = row("Channel 1").fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        assertEquals(listOf("Channel 1", "Evening News"), texts)
        rule.onAllNodes(hasText("C")).assertCountEquals(0)
        assertEquals(1, row("Channel 3").fetchSemanticsNode().config[SemanticsProperties.Text].size)
        assertFalse(SemanticsProperties.StateDescription in row("Channel 3").fetchSemanticsNode().config)
    }

    @Test @Config(fontScale = 2f) fun large_text_leaves_room_for_the_progress() {
        val id = app.playlistWith(listOf(channel("1", epgId = "one"), channel("2", epgId = "two"), channel("3")))
        programme(id, "one", NOW - HOUR, NOW + HOUR, "Evening News")
        start()
        awaitText("Evening News")

        val title = rule.onNode(hasText("Evening News"), useUnmergedTree = true).getUnclippedBoundsInRoot()
        val whole = row("Channel 1").getUnclippedBoundsInRoot()
        // 9 dp around the row, and the bar with the space above it.
        assertTrue("${whole.bottom - title.bottom}", whole.bottom - title.bottom >= 9.dp + 7.dp)
        // It must not jump when the guide arrives.
        assertEquals(whole.height, row("Channel 2").getUnclippedBoundsInRoot().height)
        // The server can be asked about a channel without a guide id too.
        assertEquals(whole.height, row("Channel 3").getUnclippedBoundsInRoot().height)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test @Config(qualifiers = "w320dp-h1200dp-xhdpi", fontScale = 2f) fun large_text_has_two_lines_and_the_rows_do_not_jump() {
        val long = "Sky Cinema Premiere 4K"
        val id = app.playlistWith(
            listOf(channel("1", epgId = "one", name = long), channel("2", epgId = "two", name = long), channel("3", name = "Nova"), channel("4", epgId = "one", name = "Hayat")),
        )
        programme(id, "one", NOW - HOUR, NOW + HOUR, "Evening Football: Second Half")
        start()
        awaitText("Evening Football: Second Half")

        for (text in listOf(long, "Evening Football: Second Half")) {
            val layouts = ArrayList<TextLayoutResult>()
            rule.onAllNodes(hasText(text), useUnmergedTree = true)[0].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            assertEquals(text, 2, layouts.single().lineCount)
            assertFalse(text, layouts.single().hasVisualOverflow)
        }
        val heights = rule.onAllNodes(hasClickAction() and hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().map { it.size.height }
        assertEquals("$heights", heights[0], heights[1])
        assertEquals("$heights", heights[2], heights[3])
    }

    @Test @Config(fontScale = 2f) fun a_row_that_is_still_being_read_is_as_high_as_a_real_one() = placeholderIsAsHigh()

    @Test @Config(fontScale = 1.25f) fun also_with_slightly_larger_text() = placeholderIsAsHigh()

    @Test fun also_with_normal_text() = placeholderIsAsHigh()

    private fun placeholderIsAsHigh() {
        rule.setContent {
            BreezeTheme(dark = true) {
                Column {
                    Box(Modifier.testTag("row")) { ChannelRow("Nova", null, pictures, mayHaveGuide = true) }
                    Box(Modifier.testTag("placeholder")) { ChannelRowPlaceholder() }
                }
            }
        }
        val row = rule.onNodeWithTag("row").getUnclippedBoundsInRoot().height
        assertEquals(row.value, rule.onNodeWithTag("placeholder").getUnclippedBoundsInRoot().height.value, 1f)
    }

    @Test fun rows_are_equally_high_with_and_without_a_logo_and_a_program() {
        val login = StreamUrls(Source.Xtream(XtreamLogin(app.address, "demo", "secret")))
        val hidden = login.hide("http://example.test:8080/demo/secret/one.png")
        assertFalse("secret" in hidden)
        val id = app.playlistWith(
            listOf(
                channel("1", epgId = "one").copy(logo = hidden),
                channel("2").copy(logo = "http://example.test:8080/broken.png"),
                channel("3"),
            ),
        )
        programme(id, "one", NOW - HOUR, NOW + HOUR, "Evening News")
        start()
        awaitText("Evening News")

        await("both logos") { logos.size == 2 }
        // As large as they are drawn: 38 dp, with 2 pixels each.
        assertEquals(List(2) { Size(76, 76) }, logoSizes)
        assertTrue("$logos", "http://example.test:8080/demo/secret/one.png" in logos)
        val heights = listOf("Channel 1", "Channel 2", "Channel 3").map { row(it).getUnclippedBoundsInRoot().height }
        assertEquals(List(3) { 64.dp }, heights)
    }

    @Test fun without_a_logo_a_name_shows_its_first_letter() {
        assertEquals("Š", firstLetter("šport klub"))
        assertEquals("A", firstLetter("|-- (Arena)"))
        assertEquals("2", firstLetter("[24] News"))
        assertEquals("\uD835\uDC00", firstLetter("\uD835\uDC00rena"))
        assertEquals("", firstLetter("***"))
    }

    @Test fun a_tap_plays() {
        startWith(channel("1"), channel("2"))

        row("Channel 2").performClick()

        assertEquals(listOf("2"), played)
    }

    @Test fun a_long_press_offers_the_favorites() {
        val id = startWith(channel("1"), channel("2"))

        row("Channel 2").performTouchInput { longClick() }
        awaitText("Add to favorites")
        inDialog("Channel 2").assertIsDisplayed()
        inDialog("Add to favorites").assertHeightIsAtLeast(48.dp).performClick()

        await("a favorite") { live.favorites.value == setOf("2") }
        awaitGone("Add to favorites")
        row("Channel 2").assert(hasStateDescription("Favorite"))
        row("Channel 2").performTouchInput { longClick() }
        awaitText("Remove from favorites")
        inDialog("Remove from favorites").performClick()
        await("no favorite") { live.favorites.value.isEmpty() }
        assertEquals(emptyList<String>(), played)
        assertEquals(id, live.state.value!!.playlist.id)
    }

    @Test fun talkback_can_do_the_same() {
        startWith(channel("1"))

        row("Channel 1").act("Add to favorites")
        await("a favorite") { live.favorites.value == setOf("1") }
        rule.waitForIdle()
        row("Channel 1").act("Remove from favorites")

        await("no favorite") { live.favorites.value.isEmpty() }
    }

    // Staying in place

    private fun many(range: IntRange, prefix: String = "") = range.map { channel("$prefix$it") }

    /** Looks all the time until some time after [changed], so that a jump there and back is noticed. */
    private fun awaitInPlace(name: String, top: Dp, changed: () -> Boolean) {
        var looks = 0
        await("$name in place") {
            assertEquals(top, top(name))
            if (changed()) looks++
            looks == 25
        }
        assertEquals(1, rule.onAllNodes(hasText(name)).fetchSemanticsNodes().size)
    }

    @Test fun the_first_visible_channel_stays_when_the_list_is_replaced() {
        val old = many(0..999)
        val id = app.playlistWith(old)
        start()
        awaitText("Channel 0")
        list().performScrollToIndex(500)
        awaitText("Channel 500")
        list().performTouchInput { swipeBy(-23f) }
        rule.waitForIdle()
        val before = top("Channel 501")

        // 400 more above it and 50 fewer, so it is far outside of what was loaded.
        runBlocking { app.replace(id, many(1..400, "new") + old.drop(50)) }
        awaitInPlace("Channel 501", before) { live.state.value!!.count == 1350 }

        // And back, with fewer above it than now.
        runBlocking { app.replace(id, old.drop(300)) }
        awaitInPlace("Channel 501", before) { live.state.value!!.count == 700 }
    }

    @Test fun its_neighbor_takes_the_place_of_a_channel_that_is_gone() {
        val old = many(0..999)
        val id = app.playlistWith(old)
        start()
        awaitText("Channel 0")
        list().performScrollToIndex(500)
        awaitText("Channel 500")
        val before = top("Channel 501")

        runBlocking { app.replace(id, many(1..400, "new") + old.filter { it.key != "500" }) }

        awaitInPlace("Channel 501", before) { live.state.value!!.count == 1399 }
    }

    /** Leaves the tab with channel 501 near the top, replaces the list, and comes back. */
    private fun replacedWhileAway(new: (List<Item>) -> List<Item>, whileAway: () -> Unit = {}): Dp {
        val old = many(0..999)
        val id = app.playlistWith(old)
        start()
        awaitText("Channel 0")
        list().performScrollToIndex(500)
        awaitText("Channel 500")
        list().performTouchInput { swipeBy(-23f) }
        rule.waitForIdle()
        val before = top("Channel 501")
        onTab = false
        await("away") { !there(hasScrollToIndexAction()) }

        val list = new(old)
        runBlocking { app.replace(id, list) }
        await("the new list") { live.state.value!!.count == list.size }
        whileAway()
        // Long enough for the list behind to load again too.
        repeat(10) { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
        onTab = true
        return before
    }

    private fun awaitBackAt(name: String, top: Dp) {
        await("back at $name") { there(hasText(name)) && top(name) == top }
        awaitInPlace(name, top) { true }
    }

    @Test fun the_first_visible_channel_is_still_there_after_another_tab() {
        val before = replacedWhileAway({ old -> many(1..400, "new") + old.drop(50) })
        awaitBackAt("Channel 501", before)
    }

    @Test fun it_is_there_too_when_there_are_fewer_above_it() {
        val before = replacedWhileAway({ old -> old.drop(300) })
        awaitBackAt("Channel 501", before)
    }

    @Test fun after_another_tab_the_neighbor_takes_the_place_of_a_channel_that_is_gone() {
        val before = replacedWhileAway({ old -> many(1..400, "new") + old.filter { it.key != "500" } })
        awaitBackAt("Channel 501", before)
    }

    @Test fun it_is_found_after_the_app_was_stopped_too() {
        val before = replacedWhileAway({ old -> many(1..400, "new") + old.drop(50) }) {
            // What was loaded is gone, and only what was saved is left.
            live.viewModelScope.cancel()
            live = app.live()
            await("the state") { live.state.value != null }
        }
        awaitBackAt("Channel 501", before)
    }

    @Test fun another_shelf_does_not_take_over_the_place() {
        val id = app.playlistWith(many(0..999) + many(1..200, "kid").map { it.copy(categoryKey = "Kids") })
        shelf(id, Shelf.Of("Kids"))
        start()
        awaitText("Channel kid1")
        list().performScrollToIndex(100)
        awaitText("Channel kid101")
        onTab = false
        await("away") { !there(hasScrollToIndexAction()) }

        // Its category goes away.
        runBlocking { app.replace(id, many(0..999)) }
        await("the new list") { live.state.value!!.count == 1000 }
        onTab = true

        awaitText("Channel 0")
        row("Channel 0").assertIsDisplayed()
    }

    private fun androidx.compose.ui.test.TouchInjectionScope.swipeBy(y: Float) {
        down(center)
        // First beyond the slop, then by exactly this much.
        moveBy(Offset(0f, -viewConfiguration.touchSlop))
        moveBy(Offset(0f, y))
        advanceEventTime(500)
        up()
    }

    @Test fun another_shelf_begins_at_the_top() {
        val id = app.playlistWith(many(0..999) + many(1..200, "kid").map { it.copy(categoryKey = "Kids") })
        start()
        awaitText("Channel 0")
        list().performScrollToIndex(500)
        awaitText("Channel 500")

        shelf(id, Shelf.Of("Kids"))

        awaitText("Channel kid1")
        row("Channel kid1").assertIsDisplayed()
    }

    @Test fun a_dead_logo_is_not_asked_for_again_until_something_changes() {
        val broken = "http://example.test:8080/broken.png"
        app.playlistWith(many(0..200).mapIndexed { i, item -> if (i == 0) item.copy(logo = broken) else item })
        start()
        awaitText("Channel 0")
        await("asked") { logos.size == 1 }

        repeat(2) {
            list().performScrollToIndex(150)
            awaitText("Channel 150")
            list().performScrollToIndex(0)
            awaitText("Channel 0")
        }
        assertEquals(listOf(broken), logos)

        pictures.forgetDead()

        await("asked again") { logos.size == 2 }
    }

    // Saving

    @Test fun what_cannot_be_saved_is_said() {
        startWith(channel("1"))
        app.makeFull("Favorite")

        row("Channel 1").act("Add to favorites")

        awaitText("Couldn't save. Check the free space on this device.")
        row("Channel 1").assertIsDisplayed()
    }

    // The panel

    @Test fun the_panel_finds_and_opens_a_category() {
        startWith(channel("1", "News"), channel("2", "Šport"), channel("3", "Šport"))
        rule.onNodeWithText("3 channels").assertExists()

        openPanel()
        inDialog("Šport").assert(hasText("2")).assertIsNotSelected().assertHeightIsAtLeast(48.dp)
        inDialog("All channels").assertIsSelected()
        inDialog("Favorites").assertIsNotSelected()
        inDialog("Recently watched").assertIsNotSelected()
        rule.onNode(hasSetTextAction()).performTextInput("sport")
        await("only the match") { !there(hasText("News") and hasAnyAncestor(isDialog())) }
        inDialog("Šport").performClick()

        awaitGone("Find a category")
        awaitText("2 channels")
        rule.onNode(titleButton).assert(hasText("Šport"))
        awaitGone("Channel 1")
    }

    @Test fun a_search_without_a_match_says_so() {
        startWith(channel("1", "News"))
        openPanel()

        rule.onNode(hasSetTextAction()).performTextInput("zzz")

        awaitText("No categories found.")
    }

    @Test fun a_category_is_hidden_and_shown_again() {
        startWith(channel("1", "News"), channel("2", "Kids"))
        openPanel()
        rule.onAllNodes(hasText("Hidden categories", substring = true)).assertCountEquals(0)

        inDialog("Kids").performTouchInput { longClick() }
        awaitText("Hide category")
        rule.onNodeWithText("Hide category").performClick()

        awaitText("Hidden categories (1)")
        rule.onAllNodes(hasText("Kids")).assertCountEquals(0)
        inDialog("Hidden categories (1)").performClick()
        await("the button") { there(hasContentDescription("Show Kids")) }
        rule.onNode(hasContentDescription("Show Kids")).assertHeightIsAtLeast(48.dp).performClick()
        await("shown") { live.state.value!!.shelves.hidden.isEmpty() }
        // Nothing is left there, so the categories are back.
        awaitText("Find a category")
        inDialog("Kids").assertExists()
    }

    @Test fun hidden_categories_open_where_they_can_be_seen() {
        val id = app.playlistWith((1..60).map { channel("$it", "Category $it") })
        runBlocking { for (i in 1..2) app.db.libraryDao().setHidden(id, LIVE, "Category $i", true) }
        start()
        awaitText("Channel 3")
        openPanel()
        val panel = rule.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
        panel.performScrollToIndex(61)

        inDialog("Hidden categories (2)").assert(hasStateDescription("Collapsed")).performClick()
        await("said") { there(hasText("Hidden categories (2)") and hasStateDescription("Expanded")) }

        await("both") {
            listOf("Show Category 1", "Show Category 2").all { rule.onNode(hasContentDescription(it)).isDisplayed() }
        }
    }

    @Test fun rows_with_a_button_are_as_high_as_the_others() {
        val id = app.playlistWith(many(1..2))
        watched(id, "1")
        shelf(id, Shelf.Recent)
        start()
        awaitText("Channel 1")

        assertEquals(64.dp, row("Channel 1").getUnclippedBoundsInRoot().height)
    }

    @Test fun only_categories_can_be_hidden() {
        startWith(channel("1", "News"))
        openPanel()

        for (name in listOf("Favorites", "Recently watched", "All channels")) {
            val config = inDialog(name).fetchSemanticsNode().config
            assertFalse(name, SemanticsActions.OnLongClick in config)
            assertFalse(name, SemanticsActions.CustomActions in config)
        }
        inDialog("News").act("Hide category")
        await("hidden") { live.state.value!!.shelves.hidden.size == 1 }
    }

    @Test fun hiding_the_open_category_offers_undo_on_the_list() {
        val id = app.playlistWith(listOf(channel("1", "News"), channel("2", "Kids")))
        shelf(id, Shelf.Of("Kids"))
        start()
        awaitText("Channel 2")
        openPanel()

        inDialog("Kids").act("Hide category")

        // The panel would cover the offer.
        awaitGone("Find a category")
        awaitText("Kids is hidden.")
        await("all channels") { there(titleButton and hasText("All channels")) }
        rule.onNodeWithText("Undo").performClick()
        await("back") { live.state.value!!.shelf == Shelf.Of("Kids") }
        awaitGone("Kids is hidden.")
    }

    @Test fun five_hundred_categories_are_not_all_drawn() {
        startWith(*(1..500).map { channel("$it", "Category $it") }.toTypedArray())

        openPanel()

        inDialog("Category 1").assertExists()
        rule.onAllNodes(hasText("Category 400")).assertCountEquals(0)
    }

    // Favorites

    @Test fun empty_shelves_say_what_to_do() {
        val id = startWith(channel("1"))

        shelf(id, Shelf.Favorites)
        awaitText("No favorites yet. Touch and hold a channel to add one.")
        shelf(id, Shelf.Recent)
        awaitText("Nothing watched yet.")
    }

    private fun startReordering(): Long {
        val id = app.playlistWith(many(1..4))
        favorite(id, "1", "2", "3", "4")
        shelf(id, Shelf.Favorites)
        start()
        awaitText("Channel 1")
        rule.onNodeWithText("Reorder").performClick()
        awaitText("Done")
        return id
    }

    private fun shown(vararg names: String) = names.map { row(it).getUnclippedBoundsInRoot().top }.let { it == it.sorted() }

    @Test fun a_channel_is_dragged_by_its_handle() {
        val id = startReordering()
        // Anywhere else it scrolls.
        rule.onNode(hasText("Channel 1")).performTouchInput { swipeDown() }
        rule.waitForIdle()
        assertEquals(listOf("1", "2", "3", "4"), live.reordering.value!!.map { it.key })

        rule.onNode(hasText("Channel 1")).performTouchInput {
            down(Offset(width - 32.dp.toPx(), centerY))
            repeat(20) { moveBy(Offset(0f, 7.5.dp.toPx())) }
            up()
        }
        rule.waitForIdle()

        assertEquals(listOf("2", "3", "1", "4"), live.reordering.value!!.map { it.key })
        rule.onNodeWithText("Done").performClick()
        awaitText("Reorder")
        assertEquals(listOf("2", "3", "1", "4"), saved(id))
        await("the new order") { there(hasText("Channel 1")) && shown("Channel 2", "Channel 3", "Channel 1", "Channel 4") }
    }

    // The channel that plays

    @Test fun the_list_goes_to_the_channel_only_when_it_changes() {
        val id = startWith(*many(1..200).toTypedArray())
        playing = channel("150").copy(playlistId = id)
        await("150") { rule.onAllNodes(hasText("Channel 150")).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_000)
        list().performScrollToIndex(20)
        rule.waitForIdle()

        // Everything is made again from what was saved, as when the font size is changed.
        onTab = false
        rule.waitForIdle()
        onTab = true
        awaitText("Channel 21")
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertTrue(there(hasText("Channel 21")))
        assertFalse(there(hasText("Channel 150")))

        playing = channel("180").copy(playlistId = id)
        awaitText("Channel 180")
        // Closed and opened again, it is a change.
        playing = null
        rule.waitForIdle()
        list().performScrollToIndex(20)
        playing = channel("180").copy(playlistId = id)
        awaitText("Channel 180")
    }

    /** Plays channel 150 of 200 and waits long enough for the list to be done with it. */
    private fun playFarDown() {
        val id = startWith(*many(1..200).toTypedArray())
        above = 200.dp
        playing = channel("150").copy(playlistId = id)
        awaitText("Channel 150")
        rule.mainClock.advanceTimeBy(5_000)
        rule.waitForIdle()
    }

    private fun bottomOfList() = list().getUnclippedBoundsInRoot().bottom

    @Test fun the_channel_that_plays_stays_in_full_view_when_the_player_grows_late() {
        playFarDown()
        above = 224.dp
        rule.waitForIdle()
        val row = row("Channel 150").getUnclippedBoundsInRoot()
        assertTrue("$row in ${bottomOfList()}", row.bottom <= bottomOfList())
        // Any number of times.
        above = 260.dp
        rule.waitForIdle()
        assertTrue(row("Channel 150").getUnclippedBoundsInRoot().bottom <= bottomOfList())
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test @Config(qualifiers = "w320dp-h1200dp-xhdpi", fontScale = 2f) fun a_channel_with_a_higher_row_than_the_others_is_in_full_view() {
        val long = "Sky Cinema Premiere 4K"
        val id = startWith(*many(1..200).map { if (it.key == "150") it.copy(name = long) else it.copy(name = "TV ${it.key}") }.toTypedArray())
        playing = channel("150", name = long).copy(playlistId = id)
        awaitText(long)
        rule.mainClock.advanceTimeBy(5_000)
        rule.waitForIdle()
        val row = row(long).getUnclippedBoundsInRoot()
        assertTrue("$row in ${bottomOfList()}", row.bottom <= bottomOfList())
    }

    @Test fun a_list_that_was_scrolled_away_from_the_channel_stays_there() {
        playFarDown()
        list().performTouchInput { swipeDown() }
        rule.waitForIdle()
        assertFalse(there(hasText("Channel 150") and hasClickAction()) && row("Channel 150").isDisplayed())
        val first = (1..200).first { there(hasText("Channel $it")) && row("Channel $it").isDisplayed() }
        val before = top("Channel ${first + 1}")
        above = 224.dp
        rule.waitForIdle()
        assertEquals(before.value + 24f, top("Channel ${first + 1}").value, 1f)
    }

    @Test fun the_list_stays_where_it_is_after_reordering() {
        val id = app.playlistWith(many(1..60))
        favorite(id, *(1..60).map { "$it" }.toTypedArray())
        shelf(id, Shelf.Favorites)
        playing = channel("50").copy(playlistId = id)
        start()
        awaitText("Channel 50")
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("Reorder").performClick()
        awaitText("Done")
        list().performScrollToIndex(0)
        rule.waitForIdle()
        rule.onNodeWithText("Done").performClick()
        awaitText("Reorder")
        await("the list") { there(hasText("Channel 1")) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertTrue(there(hasText("Channel 1")))
        assertFalse(there(hasText("Channel 50")))
    }

    private fun saved(id: Long) = runBlocking { app.db.libraryDao().favorites(id, LIVE).map { it.key } }

    @Test fun talkback_moves_channels_and_back_saves() {
        val id = startReordering()
        fun actions(name: String) =
            rule.onNode(hasText(name)).fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertEquals(listOf("Move down"), actions("Channel 1"))
        assertEquals(listOf("Move up", "Move down"), actions("Channel 2"))
        assertEquals(listOf("Move up"), actions("Channel 4"))

        rule.onNode(hasText("Channel 4")).act("Move up")
        rule.waitForIdle()
        rule.onNode(hasText("Channel 1")).act("Move down")
        rule.waitForIdle()
        back()

        awaitText("Reorder")
        assertEquals(listOf("2", "1", "4", "3"), saved(id))
    }

    @Test fun one_favorite_has_no_order() {
        val id = app.playlistWith(many(1..4))
        favorite(id, "1")
        shelf(id, Shelf.Favorites)
        start()
        awaitText("Channel 1")

        rule.onAllNodes(hasText("Reorder")).assertCountEquals(0)
    }

    // Recently watched

    @Test fun a_recent_channel_is_removed_and_put_back() {
        val id = app.playlistWith(many(1..3))
        watched(id, "1", "2", "3")
        shelf(id, Shelf.Recent)
        start()
        awaitText("Channel 2")
        assertTrue(shown("Channel 3", "Channel 2", "Channel 1"))
        val buttons = rule.onAllNodes(hasContentDescription("Remove from recently watched"))
        buttons.assertCountEquals(3)
        buttons[1].assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()

        awaitText("Channel 2 was removed.")
        await("two left") { rule.onAllNodes(hasContentDescription("Remove from recently watched")).fetchSemanticsNodes().size == 2 }
        rule.onNodeWithText("Undo").performClick()

        await("back in its place") { there(hasText("Channel 2") and hasClickAction()) && shown("Channel 3", "Channel 2", "Channel 1") }
    }

    // Loading

    @Test fun pulling_down_refreshes() {
        val id = startWith(channel("1"))

        list().performTouchInput { swipeDown() }

        await("the load") { app.loads == listOf(id) }
    }

    @Test fun the_indicator_follows_a_refresh_from_elsewhere() {
        val id = startWith(channel("1"))
        val held = Held(account())
        app.reply = held
        val updating = hasContentDescription("Updating the list")
        assertFalse(there(updating))

        app.load(id)

        await("the indicator") { there(updating) }
        held.release()
        await("its end") { !there(updating) }
    }

    @Test fun the_title_refreshes_for_those_who_cannot_pull() {
        val id = startWith(channel("1"))

        rule.onNode(titleButton).act("Refresh")

        await("the load") { app.loads == listOf(id) }
    }

    @Test fun the_first_load_counts() {
        val id = app.playlistWith(emptyList(), updatedAt = null)
        val held = Held(response("[]"))
        app.reply = {
            when (app.requests.last()) {
                "account" -> account()
                "get_live_streams" -> response((1..3).joinToString(",", "[", "]") { """{"stream_id":$it,"name":"Channel $it"}""" })
                "get_vod_categories" -> held()
                else -> response("[]")
            }
        }
        start()

        app.load(id)

        // They are there before the rest has arrived.
        awaitText("Channel 3")
        assertTrue(there(hasContentDescription("Updating the list")))
        held.release()
    }

    @Test fun a_first_load_shows_how_far_it_is() {
        val id = app.playlistWith(emptyList(), updatedAt = null)
        val held = Held(response("[]"))
        app.reply = { if (app.requests.last() == "account") account() else held() }
        start()

        app.load(id)

        awaitText("0 items loaded")
        held.release()
        awaitText("This playlist has no channels.")
    }

    @Test fun everything_hidden_is_not_an_empty_playlist() {
        val id = app.playlistWith(listOf(channel("1", "News")))
        runBlocking { app.db.libraryDao().setHidden(id, LIVE, "News", true) }

        start()

        awaitText("All categories are hidden.")
    }

    private val unreachable = "The server isn't responding. Check the address and your connection."

    @Test fun a_failed_refresh_keeps_the_list_and_retries() {
        val id = app.playlistWith(listOf(channel("1")), lastError = "UNREACHABLE")
        app.reply = { if (app.requests.last() == "account") account() else response("[]") }
        start()

        awaitText("Not updated since")
        rule.onNode(hasText(unreachable, substring = true)).assertIsDisplayed()
        awaitText("Channel 1")
        row("Channel 1").assertIsDisplayed().performClick()
        assertEquals(listOf("1"), played)
        rule.onNodeWithText("Retry").assertHeightIsAtLeast(48.dp).performClick()
        await("the load") { app.loads == listOf(id) }
        awaitGone("Not updated since")
    }

    @Test fun without_any_list_the_reason_is_in_the_middle() {
        app.playlistWith(emptyList(), updatedAt = null, lastError = "UNREACHABLE")
        start()

        awaitText(unreachable)
        rule.onAllNodes(hasText("Not updated since", substring = true)).assertCountEquals(0)
        val middle = rule.onNodeWithText("Retry").getUnclippedBoundsInRoot()
        assertTrue("$middle", middle.top > 200.dp && middle.bottom < 600.dp)
    }

    @Test fun a_list_that_never_loaded_in_full_has_no_time() {
        app.playlistWith(listOf(channel("1")), updatedAt = null, lastError = "UNREACHABLE")
        start()

        awaitText("Not everything has loaded.")
        awaitText("Channel 1")
    }

    @Test fun a_playlist_without_channels_asks_about_a_much_smaller_list_too() {
        val id = app.playlistWith(emptyList())
        runBlocking { app.db.catalogDao().insertItems(many(1..10).map { it.copy(playlistId = id, type = ItemType.MOVIE) }) }
        app.reply = {
            when (app.requests.last()) {
                "account" -> account()
                "get_vod_streams" -> response("""[{"stream_id":1,"name":"One"}]""")
                else -> response("[]")
            }
        }
        start()
        app.load(id)
        val question = "The new list has 1 movie instead of 10."

        awaitText(question)
        rule.onNodeWithText("This playlist has no channels.").assertExists()
        rule.onNodeWithText("Use new list").performClick()
        awaitGone(question)
    }

    @Test fun a_much_smaller_list_is_a_question() {
        val id = app.playlistWith(many(1..10))
        app.reply = {
            when (app.requests.last()) {
                "account" -> account()
                "get_live_streams" -> response("""[{"stream_id":1,"name":"One"}]""")
                else -> response("[]")
            }
        }
        start()
        app.load(id)
        val question = "The new list has 1 channel instead of 10."

        awaitText(question)
        rule.onNodeWithText("Keep current list").assertHeightIsAtLeast(48.dp).performClick()
        awaitGone(question)
        rule.onNodeWithText("10 channels").assertExists()

        app.load(id)
        awaitText(question)
        rule.onNodeWithText("Use new list").assertHeightIsAtLeast(48.dp).performClick()
        awaitText("1 channel")
        awaitGone(question)
    }

    // Large screens

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun the_list_stays_readable_on_a_tablet() {
        startWith(channel("1"))

        val bounds = row("Channel 1").getUnclippedBoundsInRoot()

        assertTrue("$bounds", bounds.width in 280.dp..420.dp && bounds.left < 40.dp)
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f) fun large_text_on_a_small_phone_fits() {
        val id = app.playlistWith(many(1..4).map { it.copy(name = "${it.name} with a very long name") })
        favorite(id, "1", "2")
        shelf(id, Shelf.Favorites)
        start()
        awaitText("Channel 1")

        rule.onNodeWithText("Reorder").assertIsDisplayed()
        rule.onNode(titleButton).assertIsDisplayed()
        row("Channel 1 with a very long name").assertIsDisplayed()
    }
}
