package io.github.ensarhamzic.breeze.ui.add

import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.ui.Held
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.account
import io.github.ensarhamzic.breeze.ui.list
import io.github.ensarhamzic.breeze.ui.response
import io.github.ensarhamzic.breeze.ui.text
import io.github.ensarhamzic.breeze.ui.waitUntil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AddPlaylistViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var app: TestApp

    @Before fun open() {
        app = TestApp(folder.root)
    }

    @After fun close() = app.close()

    private fun model(editId: Long? = null) =
        AddPlaylistViewModel(app.playlists, { app.loads += it }, editId).also { model ->
            waitUntil("form is read") { !model.state.loading || model.state.result != null }
        }

    private fun filled() = model().apply {
        setServer(app.address)
        setUsername("demo")
        setPassword("secret")
    }

    private fun AddPlaylistViewModel.submitAndWait() {
        submit()
        waitUntil("check ends") { !state.checking || state.result != null }
    }

    private fun login(password: String = "secret") = Source.Xtream(XtreamLogin(app.address, "demo", password))

    private fun addSaved(name: String = "Home"): Long =
        runBlocking { app.playlists.add(name, login()) }.also { app.requests.clear() }

    @Test fun button_needs_all_fields() {
        val model = model()
        assertFalse(model.state.canSubmit)
        model.setServer("example.test")
        model.setUsername("demo")
        assertFalse(model.state.canSubmit)
        model.setPassword(" ")
        assertFalse(model.state.canSubmit)
        model.setPassword("secret")
        assertTrue(model.state.canSubmit)

        model.setKind(PlaylistKind.M3U)
        assertFalse(model.state.canSubmit)
        model.setLink("example.test/list.m3u")
        assertTrue(model.state.canSubmit)
    }

    @Test fun shows_reason() {
        val texts = mapOf(
            LoadError.BAD_LOGIN to "Wrong username or password.",
            LoadError.EXPIRED to "This subscription has expired.",
            LoadError.UNREACHABLE to "The server isn't responding. Check the address and your connection.",
            LoadError.NOT_A_PLAYLIST to "This link isn't a playlist.",
            LoadError.INTERRUPTED to "The connection dropped before the list finished loading.",
            LoadError.STORAGE to "There isn't enough space on this device to save the list.",
        )
        assertEquals(texts, LoadError.entries.associateWith { RuntimeEnvironment.getApplication().getString(it.text) })
    }

    @Test fun every_failed_check_shows_its_error_and_saves_nothing() {
        val replies: List<Pair<LoadError, () -> MockResponse>> = listOf(
            LoadError.BAD_LOGIN to { response("", 512) },
            LoadError.EXPIRED to { account(""","status":"Expired"""") },
            LoadError.UNREACHABLE to { response("", 500) },
            LoadError.NOT_A_PLAYLIST to { response("<html></html>") },
            LoadError.INTERRUPTED to { response("{\"user_info\":{") },
        )
        val model = filled()
        for ((error, reply) in replies) {
            app.reply = reply
            model.submitAndWait()
            assertEquals(error, model.state.error)
            assertEquals(error == LoadError.BAD_LOGIN, model.state.wrongLogin)
        }
        assertEquals(emptyList<Any>(), app.saved())
        assertEquals(emptyList<Long>(), app.loads)
        assertNull(model.state.result)
    }

    @Test fun shows_storage_when_saving_fails() {
        app.box.sealFails = true
        val model = filled()

        model.submitAndWait()

        assertEquals(LoadError.STORAGE, model.state.error)
        assertEquals(emptyList<Any>(), app.saved())
    }

    @Test fun keeps_input_on_error() {
        app.reply = { response("", 401) }
        val model = filled()
        model.setName("Home")
        val before = model.state

        model.submitAndWait()

        assertEquals(before.copy(error = LoadError.BAD_LOGIN), model.state)
    }

    @Test fun the_error_goes_when_a_field_changes() {
        app.reply = { response("", 401) }
        val model = filled()
        model.submitAndWait()

        model.setPassword("secret")
        assertEquals("nothing changed", LoadError.BAD_LOGIN, model.state.error)
        model.setPassword("other")

        assertNull(model.state.error)
    }

    @Test fun saves_makes_active_and_loads() {
        addSaved("First")
        val model = filled()
        model.setName(" Second ")

        model.submitAndWait()

        val added = app.saved().last()
        assertEquals(FormResult.ADDED, model.state.result)
        assertEquals("Second", added.name)
        assertEquals(added.id, app.activeId())
        assertEquals(listOf(added.id), app.loads)
        assertEquals(login(), runBlocking { app.playlists.source(added.id) })
    }

    @Test fun empty_name_uses_host() {
        fun name(kind: PlaylistKind, address: String) =
            FormState(kind = kind, server = address, link = address).nameOrHost()

        assertEquals("example.test", name(PlaylistKind.XTREAM, " http://example.test:8080/path/ "))
        assertEquals("example.test", name(PlaylistKind.XTREAM, "example.test:8080"))
        assertEquals(
            "example.test",
            name(PlaylistKind.M3U, "https://demo:secret@example.test/get.php?username=demo&password=secret"),
        )

        val model = filled()
        model.setName("  ")
        model.submitAndWait()
        assertEquals(app.address.substringAfter("//").substringBefore(':'), app.saved().single().name)
    }

    @Test fun an_impossible_address_is_unreachable() {
        val model = filled()
        model.setServer("http://not an address")

        model.submitAndWait()

        assertEquals(LoadError.UNREACHABLE, model.state.error)
        assertEquals(emptyList<String>(), app.requests)
    }

    @Test fun adds_an_m3u_link_without_a_scheme() {
        app.reply = { list() }
        val model = model()
        model.setKind(PlaylistKind.M3U)
        model.setLink(app.address.removePrefix("http://") + "/list.m3u\n")

        model.submitAndWait()

        val added = app.saved().single()
        assertEquals(PlaylistKind.M3U, added.kind)
        assertEquals(Source.M3u(app.address + "/list.m3u"), runBlocking { app.playlists.source(added.id) })
    }

    @Test fun a_link_without_entries_is_not_a_playlist() {
        app.reply = { response("#EXTM3U\n") }
        val model = model()
        model.setKind(PlaylistKind.M3U)
        model.setLink(app.address + "/list.m3u")

        model.submitAndWait()

        assertEquals(LoadError.NOT_A_PLAYLIST, model.state.error)
        assertEquals(emptyList<Any>(), app.saved())
    }

    @Test fun a_second_tap_makes_no_second_request() {
        val held = Held(account())
        app.reply = held
        val model = filled()

        model.submit()
        model.submit()
        waitUntil("request") { app.requests.isNotEmpty() }
        model.submit()
        held.release()
        waitUntil("result") { model.state.result != null }

        assertEquals(1, app.requests.size)
        assertEquals(1, app.saved().size)
    }

    @Test fun fields_are_locked_during_the_check() {
        val held = Held(account())
        app.reply = held
        val model = filled()
        model.submit()
        val before = model.state

        model.setPassword("other")
        model.setKind(PlaylistKind.M3U)

        assertEquals(before, model.state)
        held.release()
        waitUntil("result") { model.state.result != null }
    }

    @Test fun cancelling_saves_nothing_and_a_new_check_works() {
        val held = Held(account())
        app.reply = held
        val model = filled()
        val before = model.state
        model.submit()
        waitUntil("request") { app.requests.isNotEmpty() }

        model.cancel()

        assertEquals(before, model.state)
        held.release()
        // The second check waits for the first, so by its end the first cannot save any more.
        app.reply = { response("", 401) }
        model.submitAndWait()
        assertEquals(LoadError.BAD_LOGIN, model.state.error)
        assertEquals(emptyList<Any>(), app.saved())
        assertEquals(emptyList<Long>(), app.loads)

        app.reply = { account() }
        model.submitAndWait()
        assertEquals(1, app.saved().size)
    }

    /** Submits, and presses Back when the write has begun. [whileWriting] runs before it goes on. */
    private fun AddPlaylistViewModel.cancelWhileWriting(whileWriting: () -> Unit = {}) {
        val writing = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        app.beforeWrite = {
            writing.complete(Unit)
            goOn.await()
        }
        submit()
        waitUntil("write begins") { writing.isCompleted }
        cancel()
        assertFalse(state.checking)
        whileWriting()
        goOn.complete(Unit)
        waitUntil("form ends") { state.result != null }
    }

    @Test fun back_while_an_added_playlist_is_written_comes_too_late() {
        val model = filled()

        // Trying again at once must not add it twice.
        model.cancelWhileWriting { model.submit() }

        val added = app.saved().single()
        assertEquals(FormResult.ADDED, model.state.result)
        assertEquals(listOf(added.id), app.loads)
        assertEquals(added.id, app.activeId())
        assertEquals(1, app.requests.size)
    }

    @Test fun back_while_an_edit_is_written_comes_too_late() {
        val id = addSaved()
        val model = model(id)
        model.setPassword("new")

        model.cancelWhileWriting()

        assertEquals(FormResult.SAVED, model.state.result)
        assertEquals(login("new"), runBlocking { app.playlists.source(id) })
        assertEquals(listOf(id), app.loads)
    }

    @Test fun a_pasted_xtream_link_fills_the_login() {
        for (script in listOf("get.php", "player_api.php")) {
            val model = model()
            model.setServer("example.test:8080/$script?username=demo&password=p%40ss&type=m3u_plus\n")

            assertEquals(
                listOf("http://example.test:8080", "demo", "p@ss"),
                model.state.run { listOf(server, username, password) },
            )
            assertEquals(PlaylistKind.XTREAM, model.state.kind)
        }
    }

    @Test fun a_typed_xtream_link_is_read_when_the_field_is_left() {
        val link = "http://example.test:8080/get.php?username=demo&password=secret"
        val model = model()
        for (end in 1..link.length) model.setServer(link.take(end))
        assertEquals(link, model.state.server)

        model.serverLeft()

        assertEquals(
            listOf("http://example.test:8080", "demo", "secret"),
            model.state.run { listOf(server, username, password) },
        )
    }

    @Test fun an_xtream_link_stays_whole_in_the_m3u_field() {
        val link = "http://example.test:8080/get.php?username=demo&password=secret"
        val model = model()
        model.setKind(PlaylistKind.M3U)

        model.setLink(link)

        assertEquals(link, model.state.link)
        assertEquals(PlaylistKind.M3U, model.state.kind)
        assertEquals("", model.state.password)
    }

    @Test fun warns_about_http_only() {
        fun warns(address: String) = PlaylistKind.entries
            .map { FormState(kind = it, server = address, link = address).unencrypted }.distinct().single()

        for (address in listOf("http://example.test", "example.test:8080", "HTTP://example.test")) {
            assertTrue(address, warns(address))
        }
        for (address in listOf("", " ", "h", "http", "https", "https:/", "https://", "https://example.test", "http://")) {
            assertFalse(address, warns(address))
        }
    }

    @Test fun editing_starts_with_what_is_stored() {
        val id = addSaved()

        val state = model(id).state

        assertEquals(
            FormState(editing = true, name = "Home", server = app.address, username = "demo", password = "secret"),
            state,
        )
        assertEquals(emptyList<String>(), app.requests)
    }

    @Test fun a_failed_edit_keeps_the_old_login() {
        val id = addSaved()
        app.reply = { response("", 401) }
        val model = model(id)
        model.setName("Away")
        model.setPassword("wrong")

        model.submitAndWait()

        assertEquals(LoadError.BAD_LOGIN, model.state.error)
        assertEquals("Home", app.saved().single().name)
        assertEquals(login(), runBlocking { app.playlists.source(id) })
        assertEquals(emptyList<Long>(), app.loads)
    }

    @Test fun an_edit_is_checked_saved_and_loaded() {
        val id = addSaved()
        val model = model(id)
        model.setPassword("new")

        model.submitAndWait()

        assertEquals(FormResult.SAVED, model.state.result)
        assertEquals(1, app.requests.size)
        assertEquals(login("new"), runBlocking { app.playlists.source(id) })
        assertEquals(listOf(id), app.loads)
    }

    @Test fun a_new_name_alone_makes_no_request() {
        val id = addSaved()
        val model = model(id)
        model.setName("Away")

        model.submitAndWait()

        assertEquals(FormResult.SAVED, model.state.result)
        assertEquals("Away", app.saved().single().name)
        assertEquals(emptyList<String>(), app.requests)
        assertEquals(emptyList<Long>(), app.loads)
    }

    @Test fun a_lost_login_is_asked_for_again() {
        val id = addSaved()
        app.box.lost = true

        val state = model(id).state

        assertEquals(FormState(editing = true, name = "Home", loginLost = true), state)
    }

    @Test fun a_playlist_that_is_gone_ends_the_form() {
        assertEquals(FormResult.GONE, model(editId = 7).state.result)

        val id = addSaved()
        val model = model(id)
        runBlocking { app.playlists.remove(id) }
        model.submitAndWait()
        assertEquals(FormResult.GONE, model.state.result)
    }

    @Test fun to_string_hides_the_login() {
        val link = "http://example.test/get.php?username=demo&password=secret"
        for (kind in PlaylistKind.entries) {
            val text = FormState(kind = kind, server = link, username = "demo", password = "secret", link = link).toString()
            for (part in listOf("demo", "secret", "example.test")) assertFalse(text, part in text)
        }
    }
}
