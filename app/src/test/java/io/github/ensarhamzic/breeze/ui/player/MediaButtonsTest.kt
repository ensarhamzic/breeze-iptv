package io.github.ensarhamzic.breeze.ui.player

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.playback.PlayState
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.movie
import io.github.ensarhamzic.breeze.ui.series
import io.github.ensarhamzic.breeze.ui.waitUntil
import java.util.concurrent.TimeUnit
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** What headsets and the system can do with the player. */
@RunWith(RobolectricTestRunner::class)
class MediaButtonsTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var app: TestApp
    /** Made at its first use, after the playlist: a late "no playlist is active" would close what plays. */
    private val model by lazy { app.player() }
    private val context = RuntimeEnvironment.getApplication()

    @Before fun open() {
        app = TestApp(folder.root)
    }

    @After fun close() = app.close()

    private fun items(vararg items: Item): List<Item> {
        val id = app.playlistWith(items.toList())
        return items.map { it.copy(playlistId = id) }
    }

    private fun waitFor(what: String, condition: () -> Boolean) = waitUntil(what) {
        shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
        condition()
    }

    private fun await(key: String) = waitFor("$key plays") {
        app.stream.isOpen && app.controller.current.value.let { it?.key == key || it?.episodeKey == key }
    }

    /** As the session would do it, and with what it sees. */
    private val remote by lazy { RemotePlayer(context, model) }

    private fun can(command: Int) = remote.run { changed(); isCommandAvailable(command) }

    /** Two sessions of one app may not have the same name. */
    private fun hasSession() = try {
        MediaSession.Builder(context, RemotePlayer(context, model)).build().release()
        false
    } catch (e: IllegalStateException) {
        true
    }

    @Test fun next_and_previous_change_the_channel() {
        val (one, two, three) = items(channel("1"), channel("2"), channel("3"))
        model.followMediaButtons(context)
        model.open(two, Shelf.All)
        await("2")
        waitFor("next") { can(Player.COMMAND_SEEK_TO_NEXT) && can(Player.COMMAND_SEEK_TO_PREVIOUS) }

        remote.seekToNext()
        await(three.key)
        remote.seekToPrevious()
        await("2")
        remote.seekToPrevious()
        await(one.key)
        assertEquals(1, app.stream.mostOpen)
    }

    @Test fun play_and_pause_do_what_the_button_on_the_screen_does() {
        val (one) = items(channel("1"))
        model.open(one, Shelf.All)
        await("1")
        remote.pause()
        waitFor("the pause") { app.controller.state.value == PlayState.Paused }
        // A second time it must not begin to play.
        remote.pause()
        assertEquals(PlayState.Paused, app.controller.state.value)
        remote.play()
        waitFor("it to go on") { app.controller.state.value != PlayState.Paused }
    }

    @Test fun next_and_previous_change_the_episode_and_a_movie_has_none() {
        val (show, film) = items(series("s"), movie("m"))
        val episodes = (1..3).map { Episode(show.playlistId, "s", "e$it", 1, it, "Part $it", "mkv", null) }
        runBlocking { app.db.catalogDao().insertEpisodes(episodes) }
        model.followMediaButtons(context)
        model.watch(show, episodes[1])
        await("e2")
        waitFor("next") { can(Player.COMMAND_SEEK_TO_NEXT) && can(Player.COMMAND_SEEK_TO_PREVIOUS) }
        remote.seekToPrevious()
        await("e1")
        waitFor("no previous") { !can(Player.COMMAND_SEEK_TO_PREVIOUS) && can(Player.COMMAND_SEEK_TO_NEXT) }
        remote.seekToNext()
        await("e2")
        assertEquals("Series s · S1 E2", remote.run { changed(); mediaMetadata.title.toString() })

        model.watch(film)
        await("m")
        waitFor("neither") { !can(Player.COMMAND_SEEK_TO_PREVIOUS) && !can(Player.COMMAND_SEEK_TO_NEXT) }
    }

    @Test fun it_tells_the_name_and_nothing_of_the_login() {
        val (one, _) = items(channel("1", name = "News").copy(logo = "${app.address}/demo/secret/logo.png"), channel("2"))
        model.followMediaButtons(context)
        model.open(one, Shelf.All)
        await("1")
        remote.changed()
        assertEquals("News", remote.mediaMetadata.title)
        val all = (0 until remote.mediaItemCount).joinToString { i ->
            val item = remote.getMediaItemAt(i)
            listOf(item.mediaId, item.localConfiguration, item.requestMetadata.mediaUri, item.mediaMetadata.artworkUri, item.mediaMetadata.title).toString()
        }
        for (private in listOf("demo", "secret", "http", app.address)) assertFalse(all, private in all)
    }

    @Test fun a_lost_login_is_not_told_as_playing() {
        val (one) = items(channel("1"))
        app.box.lost = true
        model.open(one, Shelf.All)
        waitFor("the lost login") { model.isLoginLost.value }
        remote.changed()
        assertFalse(remote.playWhenReady)
        assertEquals(Player.STATE_IDLE, remote.playbackState)
    }

    @Test fun it_is_there_only_while_the_player_is_open_and_seen() {
        val (one) = items(channel("1"))
        model.followMediaButtons(context)
        assertFalse(hasSession())
        model.open(one, Shelf.All)
        waitFor("the session") { hasSession() }

        app.controller.appLeft()
        waitFor("its end") { !hasSession() }
        app.controller.appReturned()
        waitFor("the session again") { hasSession() }

        // The small window is not leaving.
        app.controller.setPictureInPicture(true)
        app.controller.appLeft()
        waitFor("the stream") { app.stream.isOpen }
        assertTrue(hasSession())

        model.close()
        waitFor("its end") { !hasSession() }
    }
}
