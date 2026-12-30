package io.github.ensarhamzic.breeze.ui.playlist

import io.github.ensarhamzic.breeze.data.RefreshEvery
import io.github.ensarhamzic.breeze.data.ThemeMode
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.refresh.GuideState
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.ui.HOUR
import io.github.ensarhamzic.breeze.ui.Held
import io.github.ensarhamzic.breeze.ui.NOW
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.account
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.live.Notice
import io.github.ensarhamzic.breeze.ui.movie
import io.github.ensarhamzic.breeze.ui.response
import io.github.ensarhamzic.breeze.ui.waitUntil
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val DAY = 24 * HOUR

@RunWith(RobolectricTestRunner::class)
class PlaylistViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var app: TestApp

    /** Stands for the screen, which is what the state is read for. */
    private val watcher = Job()

    @Before fun open() {
        app = TestApp(folder.root)
    }

    @After fun close() {
        watcher.cancel()
        app.close()
    }

    private fun model(): PlaylistViewModel {
        val model = app.settingsScreen()
        CoroutineScope(Dispatchers.Main + watcher).launch { model.state.collect {} }
        waitUntil("the state") { model.state.value != null }
        return model
    }

    private fun PlaylistViewModel.await(what: String, condition: (PlaylistState) -> Boolean) =
        waitUntil(what) { state.value?.let(condition) == true }

    private fun expiry(expiresAt: Long?, now: Long = NOW, zone: ZoneId = ZoneOffset.UTC) = expiryOf(expiresAt, now, zone)

    @Test fun warns_seven_days_before_expiry() {
        assertEquals(7, (expiry(NOW + 7 * DAY) as Expiry.Soon).days)
        assertTrue(expiry(NOW + 8 * DAY) is Expiry.On)
        assertEquals(1, (expiry(NOW + DAY) as Expiry.Soon).days)
        assertEquals(0, (expiry(NOW + 1) as Expiry.Soon).days)
        assertTrue(expiry(NOW) is Expiry.Over)
        assertTrue(expiry(NOW - 400 * DAY) is Expiry.Over)
    }

    @Test fun a_missing_or_odd_date_says_nothing() {
        assertNull(expiry(null))
        assertNull("The beginning of the count", expiry(1_000))
        assertNull("Milliseconds taken for seconds", expiry((NOW + DAY) * 1_000))
        assertNull(expiry(Long.MAX_VALUE))
        assertNull(expiry(-5))
    }

    @Test fun the_date_is_that_of_the_phone() {
        // 08:00 in UTC, and there already the next day at 23:00.
        val end = LocalDate.of(2027, 3, 14).atTime(23, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(LocalDate.of(2027, 3, 14), expiry(end)?.date)
        assertEquals(LocalDate.of(2027, 3, 15), expiry(end, zone = ZoneOffset.ofHours(2))?.date)
    }

    @Test fun removing_active_selects_another() {
        val first = app.playlistWith(listOf(channel("1")))
        val second = app.playlistWith(listOf(channel("2")))
        val model = model()
        model.await("both") { it.playlists.map { p -> p.id } == listOf(first, second) && it.active.id == second }

        model.remove(second)

        model.await("the other one") { it.playlists.map { p -> p.id } == listOf(first) && it.active.id == first }
        assertEquals(first, app.activeId())

        model.remove(first)

        // The shell opens the form then.
        waitUntil("nothing left") { app.saved().isEmpty() }
        waitUntil("no state") { model.state.value == null }
    }

    @Test fun one_tap_makes_another_one_active() {
        val first = app.playlistWith(listOf(channel("1")))
        app.playlistWith(listOf(channel("2")))
        val model = model()

        model.select(first)

        model.await("the change") { it.active.id == first }
        waitUntil("the memory") { app.activeId() == first }
    }

    @Test fun hidden_categories_of_all_types_can_be_shown_again() {
        val id = app.playlistWith(listOf(channel("1"), movie("m"), movie("n", "Action")))
        runBlocking {
            app.db.libraryDao().setHidden(id, ItemType.LIVE, "News", true)
            app.db.libraryDao().setHidden(id, ItemType.MOVIE, "Action", true)
        }
        val model = model()
        model.await("both") { it.hiddenCount == 2 }
        assertEquals(listOf(ItemType.LIVE, ItemType.MOVIE), model.state.value!!.hidden.keys.toList())

        model.show(ItemType.MOVIE, "Action")

        model.await("one") { it.hiddenCount == 1 && it.hidden.keys.single() == ItemType.LIVE }
        assertEquals(emptyList<Any>(), runBlocking { app.db.libraryDao().shelves(id, ItemType.MOVIE).first().hidden })
    }

    @Test fun the_list_and_the_guide_show_their_own_progress() {
        val id = app.playlistWith(listOf(channel("1")))
        val model = model()
        assertEquals(false, model.state.value!!.isBusy)
        val held = Held(account())
        app.reply = held

        model.refreshNow()

        model.await("the list") { it.list is RefreshState.Loading && it.guide == GuideState.IDLE && it.isBusy }
        held.release()
        app.reply = { response("[]") }
        model.await("the end of the list") { it.list !is RefreshState.Loading }
        app.guide.value = GuideState.LOADING
        model.await("the guide") { it.guide == GuideState.LOADING && it.isBusy }
        app.guide.value = GuideState.FAILED
        model.await("the end") { it.guide == GuideState.FAILED && !it.isBusy }
        assertEquals(listOf(id), app.loads)
    }

    @Test fun what_went_wrong_with_the_list_is_said() {
        app.playlistWith(listOf(channel("1")), lastError = LoadError.BAD_LOGIN.name)
        val model = model()

        assertEquals(LoadError.BAD_LOGIN, (model.state.value?.notice as Notice.Failed).error)
    }

    @Test fun choices_are_kept() {
        app.playlistWith(listOf(channel("1")))
        val model = model()
        assertEquals(RefreshEvery.H24 to ThemeMode.SYSTEM, model.state.value!!.let { it.refreshEvery to it.theme })

        model.setRefreshEvery(RefreshEvery.MANUAL)
        model.setTheme(ThemeMode.DARK)

        model.await("both") { it.refreshEvery == RefreshEvery.MANUAL && it.theme == ThemeMode.DARK }
        val saved = runBlocking { app.settings.settings.first() }
        assertEquals(RefreshEvery.MANUAL to ThemeMode.DARK, saved.refreshEvery to saved.theme)
    }

    @Test fun a_choice_that_can_not_be_kept_is_told() {
        app.playlistWith(listOf(channel("1")))
        val model = model()
        app.settingsFull = true

        model.setTheme(ThemeMode.DARK)

        waitUntil("the message") { model.notSaved.value }
        model.notSavedShown()
        assertEquals(false, model.notSaved.value)
    }
}
