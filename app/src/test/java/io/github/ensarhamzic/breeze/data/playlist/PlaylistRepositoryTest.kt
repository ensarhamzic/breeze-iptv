package io.github.ensarhamzic.breeze.data.playlist

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Category
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PlaylistRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val job = Job()
    private val box = FakeSecretBox()
    private lateinit var db: BreezeDb
    private lateinit var preferences: DataStore<Preferences>
    private lateinit var settings: SettingsStore
    private lateinit var repository: PlaylistRepository

    @Before fun open() {
        server.start()
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), BreezeDb::class.java).build()
        preferences = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            File(folder.root, "settings.preferences_pb")
        }
        settings = SettingsStore(preferences)
        repository = repositoryWith(settings)
    }

    @After fun close() {
        runBlocking { job.cancelAndJoin() }
        db.close()
        server.close()
    }

    private fun xtream(password: String = "secret") =
        Source.Xtream(XtreamLogin(server.url("/").toString().trimEnd('/'), "demo", password))

    private fun m3u(path: String = "/get.php?username=demo&password=secret") =
        Source.M3u(server.url(path).toString())

    private fun reply(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).body(body).build())

    private fun replyAccount(formats: String = "\"ts\"", expires: String = "null", connections: Int = 2) =
        reply(
            """{"user_info":{"auth":1,"exp_date":$expires,"max_connections":"$connections",
            "allowed_output_formats":[$formats]}}""",
        )

    private fun replyList() = reply("#EXTM3U\n#EXTINF:-1,One\nhttp://example.test:8080/1.ts\n")

    private suspend fun rows() = repository.playlists.first()

    private suspend fun activeId() = repository.active.first()?.id

    private suspend fun loadError(block: suspend () -> Unit): LoadError {
        try {
            block()
        } catch (e: LoadException) {
            return e.error
        }
        fail("Expected a LoadException")
        throw AssertionError()
    }

    @Test fun adds_xtream_with_its_account() = runBlocking {
        replyAccount(formats = "\"m3u8\"", expires = "4000000000", connections = 3)

        val id = repository.add("Home", xtream())

        val row = rows().single()
        assertEquals(id, row.id)
        assertEquals("Home", row.name)
        assertEquals(PlaylistKind.XTREAM, row.kind)
        assertEquals(4_000_000_000_000, row.expiresAt)
        assertEquals(3, row.maxConnections)
        assertEquals(id, activeId())
        assertEquals(xtream(), repository.source(id))
        assertEquals("m3u8", repository.streamUrls(id).liveExt)
    }

    @Test fun stores_the_server_address_normalized() = runBlocking {
        replyAccount()
        val typed = XtreamLogin(server.url("/player_api.php?username=x").toString(), "demo", "secret")

        val id = repository.add("Home", Source.Xtream(typed))

        assertEquals(xtream(), repository.source(id))
    }

    @Test fun login_is_stored_sealed() = runBlocking {
        replyList()

        repository.add("Home", m3u())

        val secret = String(rows().single().secret, Charsets.ISO_8859_1)
        for (part in listOf("demo", "secret", "get.php")) assertFalse(part in secret)
    }

    @Test fun adds_m3u_and_makes_it_active() = runBlocking {
        replyAccount()
        replyList()
        repository.add("First", xtream())

        val id = repository.add("Second", m3u())

        assertEquals(id, activeId())
        assertEquals(PlaylistKind.M3U, rows().last().kind)
        assertNull(rows().last().expiresAt)
        assertEquals(m3u(), repository.source(id))
    }

    @Test fun a_failed_settings_write_does_not_fail_the_add() = runBlocking {
        replyList()
        val repository = repositoryWith(store { throw IOException("disk full") })

        val id = repository.add("Home", m3u())

        assertEquals(id, rows().single().id)
        assertEquals(id, repository.active.first()?.id)
    }

    @Test fun cancelling_after_the_insert_still_selects() = runBlocking {
        replyList()
        replyList()
        repository.add("First", m3u())
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slow = repositoryWith(
            store {
                writing.complete(Unit)
                release.await()
            },
        )

        val adding = launch(Dispatchers.Default) { slow.add("Second", m3u()) }
        withTimeout(5_000) { writing.await() }
        adding.cancel()
        release.complete(Unit)
        adding.join()

        assertEquals(rows().last().id, settings.settings.first().activePlaylist)
    }

    /** The real settings, with [beforeWrite] run ahead of every write. */
    private fun store(beforeWrite: suspend () -> Unit) = SettingsStore(
        object : DataStore<Preferences> by preferences {
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                beforeWrite()
                return preferences.updateData(transform)
            }
        },
    )

    private fun repositoryWith(settings: SettingsStore): PlaylistRepository {
        val http = OkHttpClient()
        return PlaylistRepository(db.catalogDao(), box, settings, XtreamClient(http), M3uClient(http))
    }

    @Test fun failed_check_saves_nothing() = runBlocking {
        reply("", 512)
        assertEquals(LoadError.BAD_LOGIN, loadError { repository.add("Home", xtream()) })
        reply("#EXTM3U\n")
        assertEquals(LoadError.NOT_A_PLAYLIST, loadError { repository.add("Home", m3u()) })

        assertTrue(rows().isEmpty())
        assertNull(settings.settings.first().activePlaylist)
    }

    @Test fun select_and_fallback_for_a_stored_id_that_is_gone() = runBlocking {
        replyList()
        replyList()
        val first = repository.add("First", m3u())
        val second = repository.add("Second", m3u())

        repository.select(first)
        assertEquals(first, activeId())

        settings.update { it.copy(activePlaylist = second + 100) }
        assertEquals(first, activeId())
    }

    @Test fun removing_the_active_one_selects_another() = runBlocking {
        replyList()
        replyList()
        replyList()
        val first = repository.add("First", m3u())
        val second = repository.add("Second", m3u())
        val third = repository.add("Third", m3u())

        repository.remove(second)
        assertEquals(third, activeId())

        repository.remove(third)
        assertEquals(first, settings.settings.first().activePlaylist)

        repository.remove(first)
        assertNull(settings.settings.first().activePlaylist)
        assertNull(repository.active.first())
    }

    @Test fun remove_deletes_everything() = runBlocking {
        replyList()
        val id = repository.add("Home", m3u())
        db.catalogDao().insertItems(listOf(Item(id, ItemType.LIVE, "1", "One", "one", null, "c", 0, null, null, null)))
        db.catalogDao().insertCategories(listOf(Category(id, ItemType.LIVE, "c", "News", 0)))
        db.catalogDao().insertEpisodes(listOf(Episode(id, "s", "e", 1, 1, "Pilot", null, null)))
        val columns = "playlistId, epgId, start, stop, title"
        db.openHelper.writableDatabase.execSQL("INSERT INTO Programme ($columns) VALUES ($id, 'one.hr', 0, 1, 'News')")
        db.libraryDao().setFavorite(id, ItemType.LIVE, "1", true)
        db.libraryDao().setHidden(id, ItemType.LIVE, "c", true)
        db.libraryDao().recordWatch(Watch(id, ItemType.LIVE, "1", positionMs = 0, durationMs = 0, watchedAt = 1))
        val owned = listOf("Item", "Category", "Episode", "Programme", "Favorite", "HiddenCategory", "Watch")
        for (table in owned) assertEquals(table, 1, count(table))
        settings.setShelf(id, ItemType.LIVE, Shelf.Of("c"))

        repository.remove(id)

        for (table in owned + "Playlist") assertEquals(table, 0, count(table))
        // It names a category, which is nobody's business once the playlist is gone.
        assertEquals(Shelf.All, settings.shelf(id, ItemType.LIVE).first())
    }

    @Test fun renaming_keeps_the_refresh_state_and_asks_no_server() = runBlocking {
        replyList()
        val id = repository.add("Home", m3u())
        markRefreshed()

        repository.edit(id, "Away", m3u())

        val row = rows().single()
        assertEquals("Away", row.name)
        assertEquals(listOf(1L, 2L, "UNREACHABLE"), listOf(row.updatedAt, row.guideUpdatedAt, row.lastError))
        assertEquals(1, server.requestCount)
    }

    @Test fun a_new_source_is_checked_and_clears_the_refresh_state() = runBlocking {
        replyList()
        val id = repository.add("Home", m3u())
        markRefreshed()
        db.catalogDao().insertCategories(listOf(Category(id, ItemType.LIVE, "c", "News", 0)))
        replyAccount(expires = "4000000000", connections = 1)

        repository.edit(id, "Home", xtream())

        val row = rows().single()
        assertEquals(PlaylistKind.XTREAM, row.kind)
        assertEquals(4_000_000_000_000, row.expiresAt)
        assertEquals(1, row.maxConnections)
        assertEquals(listOf(null, null, null), listOf(row.updatedAt, row.guideUpdatedAt, row.lastError))
        assertEquals(xtream(), repository.source(id))
        assertEquals(1, count("Category"))
    }

    @Test fun a_new_login_keeps_favorites_and_what_was_watched() = runBlocking {
        replyAccount()
        val id = repository.add("Home", xtream())
        db.libraryDao().setFavorite(id, ItemType.LIVE, "7", true)
        db.libraryDao().setHidden(id, ItemType.MOVIE, "c", true)
        db.libraryDao().recordWatch(Watch(id, ItemType.LIVE, "7", "", 0, 0, 5))

        replyAccount()
        assertTrue(repository.edit(id, "Home", xtream("changed")))

        assertEquals(listOf("7"), db.libraryDao().favoriteKeys(id, ItemType.LIVE).first())
        assertEquals("7", db.libraryDao().watches(id, ItemType.LIVE, "7").first().single().key)
    }

    @Test fun removing_works_when_the_settings_can_not_be_written() = runBlocking {
        replyAccount()
        val id = repository.add("Home", xtream())
        val full = object : DataStore<Preferences> by preferences {
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = throw IOException("full")
        }

        repositoryWith(SettingsStore(full)).remove(id)

        assertEquals(emptyList<Playlist>(), rows())
        assertNull(activeId())
    }

    @Test fun a_failed_edit_changes_nothing() = runBlocking {
        replyAccount()
        val id = repository.add("Home", xtream())
        markRefreshed()
        val before = rows().single()
        reply("", 401)

        assertEquals(LoadError.BAD_LOGIN, loadError { repository.edit(id, "Away", xtream("wrong")) })

        val after = rows().single()
        assertEquals(before.copy(secret = after.secret), after)
        assertEquals(xtream(), repository.source(id))
    }

    @Test fun a_lost_secret_is_reported_and_can_be_entered_again() = runBlocking {
        replyAccount()
        val id = repository.add("Home", xtream())
        box.lose()

        try {
            repository.source(id)
            fail("Expected SecretLostException")
        } catch (e: SecretLostException) {
            // Expected.
        }

        replyAccount()
        repository.edit(id, "Home", xtream())
        assertEquals(xtream(), repository.source(id))
    }

    private fun markRefreshed() {
        db.openHelper.writableDatabase.execSQL(
            "UPDATE Playlist SET updatedAt = 1, guideUpdatedAt = 2, lastError = 'UNREACHABLE'",
        )
    }

    private fun count(table: String): Int =
        db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM $table").use {
            it.moveToFirst()
            it.getInt(0)
        }

    /** Scrambles instead of encrypting; [lose] makes everything sealed so far unreadable. */
    private class FakeSecretBox : SecretBox {
        private var key = 0x5a

        override fun seal(text: String): ByteArray =
            byteArrayOf(key.toByte()) + text.toByteArray().map { (it.toInt() xor key).toByte() }

        override fun open(data: ByteArray): String {
            if (data[0] != key.toByte()) throw SecretLostException()
            return String(data.drop(1).map { (it.toInt() xor key).toByte() }.toByteArray())
        }

        fun lose() {
            key++
        }
    }
}
