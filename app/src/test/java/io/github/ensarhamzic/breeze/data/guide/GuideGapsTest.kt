package io.github.ensarhamzic.breeze.data.guide

import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.NowLater
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.data.db.nowLaterOn
import io.github.ensarhamzic.breeze.data.db.nowNextOn
import io.github.ensarhamzic.breeze.data.db.openBreezeDb
import io.github.ensarhamzic.breeze.data.db.streamGuideId
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.settingsStore
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.ui.FakeSecretBox
import io.github.ensarhamzic.breeze.ui.channel
import android.database.SQLException
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private const val START = 1_800_000_000_000
private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE

@RunWith(RobolectricTestRunner::class)
class GuideGapsTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The channels that the server was asked about. */
    private val asked = CopyOnWriteArrayList<String>()

    @Volatile private var now = START
    @Volatile private var online = true
    @Volatile private var reply: (String) -> MockResponse = { listings("On $it") }

    private lateinit var db: BreezeDb
    private lateinit var playlists: PlaylistRepository
    private lateinit var gaps: GuideGaps
    private var id = 0L

    @Before fun open() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.url.queryParameter("action") == null) return body("""{"user_info":{"auth":1}}""")
                val key = request.url.queryParameter("stream_id")!!
                asked += key
                return reply(key)
            }
        }
        server.start()
        db = openBreezeDb(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
        val http = OkHttpClient()
        val xtream = XtreamClient(http)
        val settings = settingsStore(scope) { File(folder.root, "settings.preferences_pb") }
        playlists = PlaylistRepository(db.catalogDao(), FakeSecretBox(), settings, xtream, M3uClient(http))
        gaps = GuideGaps(db, playlists, xtream, online = { online }, clock = { now })
        id = playlists.add("Demo", login("secret"))
    }

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
        server.close()
    }

    private fun login(password: String) = Source.Xtream(XtreamLogin(server.url("/").toString(), "demo", password))

    private fun body(text: String, code: Int = 200) = MockResponse.Builder().code(code).body(text).build()

    /** An hour each, the first one since half an hour. */
    private fun listings(vararg titles: String): MockResponse {
        val entries = titles.withIndex().joinToString(",") { (i, title) ->
            val start = (now - 30 * MINUTE + i * HOUR) / 1_000
            """{"title":"$title","start_timestamp":"$start","stop_timestamp":"${start + 3_600}"}"""
        }
        return body("""{"epg_listings":[$entries]}""")
    }

    private val empty = { _: String -> body("""{"epg_listings":[]}""") }

    private fun on(vararg keys: String, epgId: String? = null): List<Item> =
        keys.map { channel(it, epgId = epgId).copy(playlistId = id) }

    private fun insert(epgId: String, from: Long, to: Long, title: String) = db.openHelper.writableDatabase.execSQL(
        "INSERT INTO Programme (playlistId, epgId, start, stop, title) VALUES (?, ?, ?, ?, ?)",
        arrayOf<Any>(id, epgId, START + from * MINUTE, START + to * MINUTE, title),
    )

    private suspend fun shown(channel: Item, count: Int = 2): NowLater = db.guideDao().nowLaterOn(channel, now, count).first()

    private suspend fun title(channel: Item) = db.guideDao().nowNextOn(listOf(channel), now).first().getValue(channel.key).now?.title

    // What is asked and kept

    @Test fun a_channel_without_a_program_gets_one_with_or_without_a_guide_id() = runBlocking {
        val (without) = on("1")
        val (with) = on("2", epgId = "two")
        reply = { listings("Now $it", "Next $it", "Later $it") }

        gaps.fill(listOf(without, with))

        assertEquals("Now 1", title(without))
        assertEquals("Now 2", title(with))
        assertEquals(listOf("Next 1", "Later 1"), shown(without).later.map { it.title })
        assertEquals(setOf("1", "2"), asked.toSet())
    }

    @Test fun a_channel_with_a_program_is_not_asked_about() = runBlocking {
        val channels = on("1", epgId = "one")
        insert("one", -10, 10, "Full")

        gaps.fill(channels)
        assertEquals(emptyList<String>(), asked)

        // The one that plays also shows what comes next.
        gaps.fillPlaying(channels.single())
        assertEquals(listOf("1"), asked)
    }

    @Test fun the_full_guide_is_never_lost_and_counts_more() = runBlocking {
        val (channel) = on("1", epgId = "one")
        reply = { listings("Short now", "Short next", "Short later") }
        gaps.fill(listOf(channel))
        assertEquals("Short now", title(channel))

        insert("one", -10, 10, "Full now")
        insert("one", 100, 160, "Full later")

        assertEquals("Full now", title(channel))
        // From 30 to 90 is free in the full guide, from 90 to 150 is not.
        assertEquals(listOf("Short next", "Full later"), shown(channel).later.map { it.title })
        val kept = db.openHelper.readableDatabase.query("SELECT title FROM Programme WHERE epgId = 'one' ORDER BY start").use {
            buildList { while (it.moveToNext()) add(it.getString(0)) }
        }
        assertEquals(listOf("Full now", "Full later"), kept)
    }

    @Test fun a_real_guide_id_never_finds_what_belongs_to_a_channel() = runBlocking {
        val (channel) = on("1")
        gaps.fill(listOf(channel))

        assertNull(title(channel("x", epgId = "stream:1").copy(playlistId = id)))
        assertNull(title(channel("x", epgId = streamGuideId("1").lowercase()).copy(playlistId = id)))
        assertEquals("On 1", title(channel))
    }

    @Test fun new_programs_take_the_place_of_the_ones_asked_for_before() = runBlocking {
        val (channel) = on("1")
        reply = { listings("First", "Second") }
        gaps.fill(listOf(channel))
        now += 5 * HOUR
        reply = { listings("Third") }
        gaps.fill(listOf(channel))

        val left = db.openHelper.readableDatabase.query("SELECT title FROM Programme").use {
            buildList { while (it.moveToNext()) add(it.getString(0)) }
        }
        assertEquals(listOf("Third"), left)
    }

    @Test fun m3u_lists_ask_nothing() = runBlocking {
        val m3u = db.catalogDao().insertPlaylist(
            Playlist(0, "M3U", PlaylistKind.M3U, FakeSecretBox().seal("""{"url":"${server.url("/list")}"}"""), null, null, null, null, null),
        )
        val item = channel("1").copy(playlistId = m3u)

        gaps.fill(listOf(item, item.copy(url = "http://example.test:8080/1.ts")))
        gaps.fillPlaying(item)

        assertEquals(emptyList<String>(), asked)
    }

    @Test fun a_new_source_that_cannot_be_saved_forgets_nothing() = runBlocking {
        val (channel) = on("1")
        gaps.fill(listOf(channel))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail BEFORE UPDATE ON Playlist BEGIN SELECT RAISE(ABORT, 'full'); END",
        )

        assertThrows(SQLException::class.java) { runBlocking { playlists.edit(id, "Demo", login("changed")) } }

        assertEquals("On 1", title(channel))
    }

    // How often

    @Test fun a_channel_is_asked_about_once_in_half_an_hour_also_if_there_was_nothing() = runBlocking {
        val channels = on("1")
        reply = empty

        repeat(3) { gaps.fill(channels) }
        gaps.fillPlaying(channels.single())
        now += 30 * MINUTE - 1
        gaps.fill(channels)
        assertEquals(listOf("1"), asked)

        now += 1
        gaps.fill(channels)
        assertEquals(listOf("1", "1"), asked)
    }

    @Test fun three_failures_in_a_row_end_it() = runBlocking {
        val failing = { _: String -> body("", 500) }
        reply = failing
        gaps.watching(true)
        gaps.fill(on("1", "2"))
        reply = empty
        gaps.fill(on("3"))
        reply = failing
        gaps.fill(on("4", "5"))
        assertEquals("The good one in between counts", 5, asked.size)

        gaps.fill(on("6", "7", "8"))
        now += 10 * HOUR
        reply = empty
        gaps.fill(on("1", "9"))

        assertEquals(listOf("1", "2", "3", "4", "5", "6"), asked)
    }

    @Test fun a_refused_login_ends_it_at_once_until_there_is_another() = runBlocking {
        gaps.watching(true)
        reply = { body("""{"user_info":{"auth":0}}""") }
        gaps.fill(on("1", "2", "3"))
        assertEquals(listOf("1"), asked)

        reply = { listings("On $it") }
        playlists.edit(id, "Demo", login("changed"))
        gaps.fill(on("1"))

        assertEquals(listOf("1", "1"), asked)
        assertEquals("On 1", title(on("1").single()))
    }

    @Test fun without_a_network_nothing_is_asked_and_nothing_counts() = runBlocking {
        online = false
        repeat(5) { gaps.fill(on("$it")) }
        assertEquals(emptyList<String>(), asked)

        online = true
        gaps.fill(on("0"))
        assertEquals(listOf("0"), asked)
    }

    @Test fun a_new_source_forgets_what_the_old_one_said() = runBlocking {
        val (channel) = on("1")
        gaps.fill(listOf(channel))
        assertEquals("On 1", title(channel))

        playlists.edit(id, "Other name", login("secret"))
        assertEquals("On 1", title(channel))
        playlists.edit(id, "Demo", login("changed"))

        assertNull(title(channel))
    }

    // How many at once

    /** Answers one request for each permit. */
    private val answers = Semaphore(0)

    private fun holdAnswers() {
        reply = { key ->
            answers.tryAcquire(10, TimeUnit.SECONDS)
            listings("On $key")
        }
    }

    private suspend fun awaitAsked(count: Int) {
        withTimeout(5_000) { while (asked.size < count) delay(5) }
        // Long enough for one more to show up.
        delay(150)
        assertEquals("$asked", count, asked.size)
    }

    @Test fun two_at_a_time_and_from_the_top() = runBlocking {
        holdAnswers()
        val filling = launch(Dispatchers.Default) { gaps.fill(on("1", "2", "3", "4")) }
        awaitAsked(2)
        assertEquals(setOf("1", "2"), asked.toSet())
        answers.release()
        awaitAsked(3)
        answers.release(3)
        filling.join()
        assertEquals(4, asked.size)
    }

    @Test fun one_at_a_time_while_something_plays_and_that_one_first() = runBlocking {
        holdAnswers()
        gaps.watching(true)
        val filling = launch(Dispatchers.Default) { gaps.fill(on("1", "2", "3")) }
        awaitAsked(1)
        val playing = launch(Dispatchers.Default) { gaps.fillPlaying(on("9").single()) }
        awaitAsked(1)
        answers.release()
        awaitAsked(2)
        assertEquals(listOf("1", "9"), asked)
        gaps.watching(false)
        awaitAsked(3)
        answers.release(4)
        filling.join()
        playing.join()
        assertEquals(listOf("1", "9", "2", "3"), asked)
    }

    @Test fun what_waits_is_dropped_when_the_list_moves_and_what_was_asked_is_kept() = runBlocking {
        holdAnswers()
        gaps.watching(true)
        val channels = on("1", "2")
        val filling = launch(Dispatchers.Default) { gaps.fill(channels) }
        awaitAsked(1)

        filling.cancel()
        answers.release(2)
        filling.join()

        assertEquals(listOf("1"), asked)
        assertEquals("On 1", title(channels[0]))
        gaps.fill(channels)
        assertEquals(listOf("1", "2"), asked)
    }

    @Test fun a_removed_playlist_gets_nothing() = runBlocking {
        val channels = on("1")
        reply = {
            runBlocking { playlists.remove(id) }
            listings("On $it")
        }

        gaps.fill(channels)

        assertTrue(asked.isNotEmpty())
        assertNull(title(channels.single()))
    }
}
