package io.github.ensarhamzic.breeze.data.guide

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.github.ensarhamzic.breeze.data.Downloads
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.NowNext
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.data.db.later
import io.github.ensarhamzic.breeze.data.db.nowNext
import io.github.ensarhamzic.breeze.data.db.openBreezeDb
import io.github.ensarhamzic.breeze.data.db.streamGuideId
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretBox
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import kotlin.math.roundToLong
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okio.Buffer
import okio.BufferedSink
import okio.GzipSink
import okio.Timeout
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
class GuideTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val box = FakeSecretBox()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val replies = HashMap<String, () -> MockResponse>()

    private lateinit var db: BreezeDb
    private lateinit var playlists: PlaylistRepository
    private lateinit var importer: GuideImporter
    private val downloads by lazy { File(folder.root, "guide") }

    @Before fun open() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return replies[request.url.encodedPath]?.invoke() ?: MockResponse.Builder().code(404).build()
            }
        }
        server.start()
        db = openBreezeDb(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
        val settings = SettingsStore(
            PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "settings.preferences_pb") },
        )
        val http = OkHttpClient()
        playlists = PlaylistRepository(db.catalogDao(), box, settings, XtreamClient(http), M3uClient(http))
        importer = importer()
    }

    private fun importer(maxSize: Long = 512_000_000, freeSpace: () -> Long = { 10_000_000_000 }) =
        GuideImporter(db, playlists, OkHttpClient(), Downloads(downloads, freeSpace = freeSpace, maxSize = maxSize), clock = { NOW })

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
        server.close()
    }

    // Guides

    private fun programme(
        channel: String,
        start: String,
        stop: String?,
        title: String = "Name",
    ): String {
        val end = if (stop == null) "" else " stop=\"$stop\""
        return "<programme start=\"$start\"$end channel=\"$channel\" ><title>$title</title><desc>Text</desc></programme>\n"
    }

    /** From and to in hours after [NOW]. */
    private fun programme(channel: String, from: Double, to: Double?, title: String = "Name") =
        programme(channel, time(from), to?.let(::time), title)

    private fun time(hours: Double) = xmltvTime.format(Instant.ofEpochMilli(at(hours))) + " +0000"

    private fun at(hours: Double) = NOW + (hours * HOUR).roundToLong()

    private fun guide(vararg programmes: String) = START + programmes.joinToString("") + "</tv>\n"

    private fun reply(body: String, path: String = "/xmltv.php") {
        replies[path] = { MockResponse.Builder().body(body).build() }
    }

    private fun reply(body: MockResponseBody, path: String = "/xmltv.php") {
        replies[path] = { MockResponse.Builder().body(body).build() }
    }

    private fun gzip(text: String) = Buffer().also { target ->
        GzipSink(target).buffer().use { it.writeUtf8(text) }
    }

    private fun parse(text: String) = parseXmltv(Buffer().writeUtf8(text)).toList()

    private fun startOf(text: String): Long? =
        parse(guide(programme("a", text, null))).singleOrNull()?.start

    private fun millis(text: String) = Instant.parse(text).toEpochMilli()

    // Playlists

    private fun login(password: String = "secret") =
        Source.Xtream(XtreamLogin(server.url("/").toString().trimEnd('/'), "demo", password))

    private suspend fun add(source: Source, vararg channels: String, guideUrl: String? = null): Long {
        val fields = when (source) {
            is Source.Xtream -> source.login.run {
                """{"server":"$server","username":"$username","password":"$password"}"""
            }
            is Source.M3u -> """{"url":"${source.url}"}"""
        }
        val kind = if (source is Source.Xtream) PlaylistKind.XTREAM else PlaylistKind.M3U
        val id = db.catalogDao().insertPlaylist(
            Playlist(0, "Demo", kind, box.seal(fields), null, null, null, null, "UNREACHABLE", guideUrl),
        )
        db.catalogDao().insertItems(
            channels.mapIndexed { index, epgId ->
                Item(id, ItemType.LIVE, "$index", "One", "one", null, "", index, epgId, null, null)
            },
        )
        return id
    }

    private suspend fun addXtream(vararg channels: String) = add(login(), *channels)

    private suspend fun addM3u(vararg channels: String, guideUrls: List<String>, path: String = "/list"): Long {
        val source = Source.M3u(server.url("$path?username=demo&password=secret").toString())
        val hidden = guideUrls.joinToString("\n") { StreamUrls(source).hide(it) }.ifEmpty { null }
        return add(source, *channels, guideUrl = hidden)
    }

    private suspend fun row(id: Long) = db.catalogDao().playlist(id)!!

    private fun titles(table: String = "Programme"): List<String> =
        db.openHelper.readableDatabase.query("SELECT epgId || ' ' || title FROM $table ORDER BY epgId, start").use {
            buildList { while (it.moveToNext()) add(it.getString(0)) }
        }

    private fun stops(): List<Double> =
        db.openHelper.readableDatabase.query("SELECT stop FROM Programme ORDER BY epgId, start").use {
            buildList { while (it.moveToNext()) add((it.getLong(0) - NOW) / HOUR) }
        }

    private suspend fun nowNext(id: Long, vararg epgIds: String, hours: Double = 0.0) =
        db.guideDao().nowNext(id, epgIds.toList(), at(hours)).first()

    private suspend fun assertOldKept(id: Long) {
        assertEquals(listOf("a Old"), titles())
        assertNull(row(id).guideUpdatedAt)
        assertEquals("UNREACHABLE", row(id).lastError)
        assertEquals(emptyList<String>(), titles("StagedProgramme"))
    }

    private fun insertOld(id: Long) = insert(Programme(id, "a", at(-1.0), at(1.0), "Old"))

    private fun insert(vararg programmes: Programme) = programmes.forEach {
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO Programme (playlistId, epgId, start, stop, title) VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any>(it.playlistId, it.epgId, it.start, it.stop, it.title),
        )
    }

    // From the plan

    @Test fun channels_without_guide_ids_ask_no_server() = runBlocking {
        val id = addXtream()
        db.catalogDao().insertItems(
            listOf(Item(id, ItemType.LIVE, "1", "One", "one", null, "", 0, null, null, null)),
        )
        reply(guide(programme("a", 0.0, 1.0)))

        assertFalse(importer.refresh(id))

        assertEquals(0, requests.size)
    }

    @Test fun respects_time_offset() {
        assertEquals(millis("2026-12-29T14:00:00Z"), startOf("20261229150000 +0100"))
        assertEquals(millis("2026-12-29T14:00:00Z"), startOf("20261229150000 +01:00"))
        assertEquals(millis("2026-12-29T14:00:00Z"), startOf("20261229150000+0100"))
        assertEquals(millis("2026-12-29T18:30:00Z"), startOf("202612291500 -0330"))
        assertEquals(millis("2026-12-29T15:00:00Z"), startOf("20261229150000 Z"))
    }

    @Test fun no_offset_means_utc() {
        assertEquals(millis("2026-12-29T15:00:10Z"), startOf("20261229150010"))
        assertEquals(millis("2026-12-29T15:00:00Z"), startOf("202612291500"))
    }

    @Test fun imports_only_known_channels() = runBlocking {
        val id = addXtream("a")
        reply(guide(programme("a", 0.0, 1.0, "Mine"), programme("b", 0.0, 1.0, "Other")))

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a Mine"), titles())
        assertEquals(NOW, row(id).guideUpdatedAt)
        assertEquals("UNREACHABLE", row(id).lastError)
        assertEquals(emptyList<String>(), titles("StagedProgramme"))
        assertEquals("/xmltv.php?username=demo&password=secret", requests.single().target)
    }

    @Test fun keeps_two_days() = runBlocking {
        val id = addXtream("a")
        reply(
            guide(
                programme("a", -5.0, -3.0, "ended at the edge"),
                programme("a", -4.0, -2.9, "still in"),
                programme("a", 47.9, 50.0, "last"),
                programme("a", 48.0, 49.0, "starts at the edge"),
            ),
        )

        importer.refresh(id)

        assertEquals(listOf("a still in", "a last"), titles())
    }

    @Test fun ids_ignore_case() = runBlocking {
        val id = addXtream("hrt1.hr")
        reply(guide(programme(" HRT1.hr ", 0.0, 1.0)))

        importer.refresh(id)

        val found = nowNext(id, "HRT1.hr", "hrt1.hr")
        assertEquals("Name", found.getValue("HRT1.hr").now?.title)
        assertEquals("Name", found.getValue("hrt1.hr").now?.title)
    }

    @Test fun what_comes_later_is_in_order_and_limited() = runBlocking {
        val id = addXtream("a")
        insert(
            Programme(id, "a", at(3.0), at(4.0), "Third"), Programme(id, "a", at(-1.0), at(1.0), "Now"),
            Programme(id, "a", at(1.0), at(2.0), "First"), Programme(id, "a", at(2.0), at(3.0), "Second"),
            Programme(id, "b", at(1.0), at(2.0), "Other"),
        )

        assertEquals(listOf("First", "Second"), db.guideDao().later(id, " A ", at(0.0), 2).first().map { it.title })
    }

    @Test fun reads_gzip() = runBlocking {
        val id = addM3u("a", guideUrls = listOf(server.url("/guide").toString()))
        val body = gzip(guide(programme("a", 0.0, 1.0)))
        replies["/guide"] = { MockResponse.Builder().body(body.copy()).build() }

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a Name"), titles())
    }

    @Test fun gap_has_no_now() = runBlocking {
        val id = addXtream("a")
        reply(guide(programme("a", -2.0, -1.0, "before"), programme("a", 1.0, 2.0, "after"), programme("a", 2.0, 3.0)))

        importer.refresh(id)

        val found = nowNext(id, "a").getValue("a")
        assertNull(found.now)
        assertEquals("after", found.next?.title)
    }

    // Channels with an archive

    /** "a" can be watched for three days, "b" for one and "c" not at all. */
    private suspend fun addWithArchives(): Long {
        val id = add(login())
        db.catalogDao().insertItems(
            listOf("a" to 3, "b" to 1, "c" to null).mapIndexed { index, (epgId, days) ->
                Item(id, ItemType.LIVE, "$index", "One", "one", null, "", index, epgId, null, null, days)
            },
        )
        return id
    }

    private fun days(vararg days: Double, channel: String) =
        days.map { programme(channel, -24 * it, -24 * it + 1, "$it") }.toTypedArray()

    @Test fun past_programs_are_kept_for_as_long_as_the_archive_of_their_channel() = runBlocking {
        val id = addWithArchives()
        val old = doubleArrayOf(3.2, 2.9, 1.2, 0.9, 0.0)
        reply(guide(*days(*old, channel = "a"), *days(*old, channel = "b"), *days(*old, channel = "c")))

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a 2.9", "a 1.2", "a 0.9", "a 0.0", "b 0.9", "b 0.0", "c 0.0"), titles())
        assertEquals(NOW, row(id).guideUpdatedAt)
    }

    @Test fun two_channels_with_one_guide_id_keep_the_longer_archive() = runBlocking {
        val id = addWithArchives()
        db.catalogDao().insertItems(
            listOf(Item(id, ItemType.LIVE, "9", "One HD", "one hd", null, "", 9, "c", null, null, 2)),
        )
        reply(guide(*days(2.1, 1.9, 0.0, channel = "c")))
        importer.refresh(id)
        assertEquals(listOf("c 1.9", "c 0.0"), titles())
    }

    @Test fun a_program_without_an_end_is_kept_in_the_archive_too() = runBlocking {
        val id = addWithArchives()
        reply(
            guide(
                programme("a", -73.0, null, "over"), programme("a", -71.9, null, "first"), programme("a", -48.0, null, "second"),
                programme("a", 0.0, null, "now"), programme("a", 1.0, null, "last"),
            ),
        )
        importer.refresh(id)
        assertEquals(listOf("a over", "a first", "a second", "a now"), titles())
        assertEquals(listOf(-71.9, -48.0, 0.0, 1.0), stops())
    }

    @Test fun a_new_guide_that_begins_today_does_not_take_the_past_away() = runBlocking {
        val id = addWithArchives()
        insert(
            Programme(id, "a", at(-80.0), at(-79.0), "Too old"), Programme(id, "a", at(-50.0), at(-49.0), "Old"),
            Programme(id, "a", at(-2.0), at(0.5), "Replaced"), Programme(id, "a", at(30.0), at(31.0), "Old later"),
            Programme(id, "b", at(-20.0), at(-19.0), "Old"), Programme(id, "b", at(-1.0), at(1.0), "Not in the new one"),
            Programme(id, "c", at(-2.0), at(-1.0), "Old"),
        )
        reply(guide(programme("a", -1.0, 1.0, "New"), programme("c", 0.0, 1.0, "New")))

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a Old", "a New", "b Old", "c New"), titles())
        assertEquals(NOW, row(id).guideUpdatedAt)
    }

    @Test fun a_guide_about_the_past_alone_changes_nothing() = runBlocking {
        val id = addWithArchives()
        insertOld(id)
        reply(guide(*days(2.0, 1.0, channel = "a")))
        assertFalse(importer.refresh(id))
        assertOldKept(id)
    }

    @Test fun a_cut_guide_keeps_the_past_and_cleans_it_by_channel() = runBlocking {
        val id = addWithArchives()
        insert(
            Programme(id, "a", at(-80.0), at(-79.0), "Too old"), Programme(id, "a", at(-50.0), at(-49.0), "Old"),
            Programme(id, "b", at(-50.0), at(-49.0), "Too old"), Programme(id, "b", at(-20.0), at(-19.0), "Old"),
            Programme(id, "c", at(-5.0), at(-4.0), "Too old"),
        )
        reply(guide(programme("a", -1.0, 1.0, "New")).substringBefore("</tv>"))
        assertTrue(importer.refresh(id))
        assertEquals(listOf("a Old", "a New", "b Old"), titles())
        assertNull(row(id).guideUpdatedAt)
    }

    // A guide that is cut off

    /** What there is before a guide is cut: "a" and "b" are in it, "c" is not. */
    private suspend fun addWithOld(): Long {
        val id = addXtream("a", "b", "c")
        insert(
            Programme(id, "a", at(-1.0), at(1.5), "Old"), Programme(id, "a", at(5.0), at(6.0), "Old later"),
            Programme(id, "b", at(-5.0), at(-4.0), "Old over"), Programme(id, "b", at(-1.0), at(0.5), "Old"),
            Programme(id, "b", at(2.0), at(3.0), "Old later"),
            Programme(id, "c", at(-5.0), at(-4.0), "Old over"), Programme(id, "c", at(0.0), at(1.0), "Old"),
        )
        return id
    }

    private val whole = guide(
        "<channel id=\"a\"><display-name>A</display-name></channel>\n",
        programme("a", 0.0, 1.0, "New 1"), programme("a", 1.0, 2.0, "New 2"),
        programme("b", 0.0, 1.0, "New 1"), programme("b", 1.0, 2.0, "The second title"),
    )

    private suspend fun assertCutUsed(reply: MockResponse.Builder, vararg b: String) {
        val id = addWithOld()
        replies["/xmltv.php"] = { reply.build() }

        assertTrue(importer.refresh(id))

        val expected = listOf("a New 1", "a New 2", "a Old later") + b.map { "b $it" } + "c Old"
        assertEquals(expected, titles())
        assertNull("It is not complete", row(id).guideUpdatedAt)
        assertEquals(emptyList<String>(), titles("StagedProgramme"))
        db.catalogDao().deletePlaylist(id)
    }

    @Test fun a_cut_guide_is_used_as_far_as_it_goes() = runBlocking {
        val inTitle = whole.substringBefore("second title")
        assertCutUsed(MockResponse.Builder().body(inTitle), "New 1", "Old later")
        assertCutUsed(MockResponse.Builder().body(whole.substringBeforeLast("ramme start=")), "New 1", "Old later")
        assertCutUsed(MockResponse.Builder().body(whole.substringBefore("</tv>")), "New 1", "The second title", "Old later")
        // Between two channels: nothing new about the second one.
        val first = whole.substring(0, whole.indexOf("</programme>", whole.indexOf("New 2")) + 13)
        assertCutUsed(MockResponse.Builder().body(first), "Old", "Old later")
        assertCutUsed(
            MockResponse.Builder().body(inTitle).setHeader("Content-Length", inTitle.length + 10)
                .onResponseEnd(SocketEffect.ShutdownConnection),
            "New 1", "Old later",
        )
        assertCutUsed(MockResponse.Builder().body(whole.replace("The second title", "</wrong>")), "New 1", "Old later")
    }

    @Test fun a_cut_gzip_guide_is_used_as_far_as_it_goes() = runBlocking {
        val random = Random(3)
        // Long and different, so that not all of it is in the last few bytes.
        val many = guide(*Array(400) { programme("a", it / 60.0, (it + 1) / 60.0, "$it ${random.nextLong()}") })
        val zipped = gzip(many)
        val id = addXtream("a")
        replies["/xmltv.php"] = { MockResponse.Builder().body(Buffer().apply { write(zipped.copy(), zipped.size / 2) }).build() }

        assertTrue(importer.refresh(id))

        assertTrue("${titles().size}", titles().size in 150..250)
        assertNull(row(id).guideUpdatedAt)
    }

    /** Some guides go by the time and not by the channel, and then a cut one ends early on every channel. */
    @Test fun a_cut_guide_in_order_of_time_keeps_what_comes_later() = runBlocking {
        val id = addWithOld()
        reply(
            guide(programme("a", 0.0, 1.0, "New"), programme("b", 0.0, 1.0, "New"), programme("a", 1.0, 2.0, "New 2"))
                .substringBefore("</tv>"),
        )

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a New", "a New 2", "a Old later", "b New", "b Old later", "c Old"), titles())
    }

    @Test fun a_complete_guide_replaces_everything_but_what_was_asked_for_one_channel() = runBlocking {
        val id = addWithOld()
        insert(Programme(id, streamGuideId("7"), at(0.0), at(1.0), "Asked"))
        reply(whole)

        assertTrue(importer.refresh(id))

        assertEquals(listOf("Stream:7 Asked", "a New 1", "a New 2", "b New 1", "b The second title"), titles())
        assertEquals(NOW, row(id).guideUpdatedAt)
    }

    @Test fun a_cut_guide_without_a_usable_program_keeps_old() = runBlocking {
        val id = addXtream("a")
        insertOld(id)
        val guides = listOf(
            whole.substringBefore("<programme"),
            whole.substringBefore("New 1"),
            guide(programme("a", -9.0, -8.0), programme("b", 0.0, 1.0)).substringBefore("</tv>"),
            // Nothing says when it ends.
            guide(programme("a", 0.0, null)).substringBefore("</tv>"),
        )
        for (guide in guides) {
            reply(guide)

            assertFalse(guide, importer.refresh(id))

            assertOldKept(id)
        }
    }

    @Test fun the_channels_of_an_address_that_fails_keep_what_they_have() = runBlocking {
        val id = addM3u("a", "b", guideUrls = listOf("/good", "/gone").map { server.url(it).toString() })
        insert(Programme(id, "a", at(-1.0), at(1.0), "Old"), Programme(id, "b", at(-1.0), at(1.0), "Old"))
        reply(guide(programme("a", 0.0, 1.0, "New")), "/good")

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a New", "b Old"), titles())
    }

    @Test fun a_complete_address_counts_more_than_a_cut_one_before_it() = runBlocking {
        val id = addM3u("a", "b", guideUrls = listOf("/cut", "/good").map { server.url(it).toString() })
        insert(Programme(id, "a", at(5.0), at(6.0), "Old later"))
        reply(guide(programme("a", 0.0, 1.0, "Cut"), programme("a", 1.5, 2.0, "Cut")).substringBefore("</tv>"), "/cut")
        reply(guide(programme("a", 0.0, 2.0, "Good"), programme("b", 0.0, 1.0, "Good")), "/good")

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a Good", "b Good"), titles())
        assertEquals("Nothing is missing", NOW, row(id).guideUpdatedAt)
        assertEquals(emptyList<String>(), titles("StagedProgramme"))
    }

    @Test fun what_only_cut_addresses_have_comes_from_the_first_of_them() = runBlocking {
        val urls = listOf("/cut1", "/cut2", "/good", "/cut3").map { server.url(it).toString() }
        val id = addM3u("a", "b", "c", "d", guideUrls = urls)
        fun cut(path: String, vararg channels: String) =
            reply(guide(*Array(channels.size) { programme(channels[it], 0.0, 1.0, path) }).substringBefore("</tv>"), path)
        cut("/cut1", "a", "b")
        cut("/cut2", "b", "c", "a")
        reply(guide(programme("a", 0.0, 1.0, "/good")), "/good")
        cut("/cut3", "a", "c", "d")

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a /good", "b /cut1", "c /cut2", "d /cut3"), titles())
        assertNull(row(id).guideUpdatedAt)
        assertEquals(emptyList<String>(), titles("StagedProgramme"))
    }

    @Test fun nothing_more_is_downloaded_once_every_channel_has_a_guide() = runBlocking {
        val id = addM3u("a", "b", guideUrls = listOf("/one", "/two", "/three").map { server.url(it).toString() })
        reply(guide(programme("a", 0.0, 1.0, "One")), "/one")
        reply(guide(programme("b", 0.0, 1.0, "Two")), "/two")

        assertTrue(importer.refresh(id))

        assertEquals(listOf("/one", "/two"), requests.map { it.url.encodedPath })
        assertEquals(listOf("a One", "b Two"), titles())
        assertEquals(NOW, row(id).guideUpdatedAt)
    }

    @Test fun an_old_program_that_goes_on_after_a_cut_guide_stays_for_the_rest_of_it() = runBlocking {
        val id = addXtream("a")
        insert(
            Programme(id, "a", at(-2.0), at(-1.0), "Old over"), Programme(id, "a", at(-1.0), at(1.0), "Old"),
            Programme(id, "a", at(1.0), at(2.0), "Old later"),
        )
        reply(guide(programme("a", -2.0, -1.0, "New"), programme("a", -1.0, -0.5, "New")).substringBefore("</tv>"))

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a New", "a New", "a Old", "a Old later"), titles())
        assertEquals(listOf(-1.0, -0.5, 1.0, 2.0), stops())
        val now = nowNext(id, "a").getValue("a").now
        assertEquals(Programme(id, "a", at(-0.5), at(1.0), "Old"), now)
    }

    /** The server gives up after a while, whatever has arrived, like the one this was found with. */
    @Test fun a_slow_database_does_not_make_the_server_cut_the_guide() = runBlocking {
        val id = addXtream("0", "1", "2", "3", "4")
        val text = "x".repeat(4_000)
        val programmes = (0 until 8_000).map {
            programme("${it % 5}", it / 5 / 60.0, (it / 5 + 1) / 60.0, "$it").replace("Text", text)
        }
        val sent = CountDownLatch(1)
        val wasCut = AtomicInteger()
        replies["/xmltv.php"] = {
            val writing = CountDownLatch(1)
            Thread {
                db.runInTransaction {
                    writing.countDown()
                    sent.await(6, TimeUnit.SECONDS)
                }
            }.start()
            writing.await()
            MockResponse.Builder().setHeader("Connection", "close").body(object : MockResponseBody {
                override val contentLength = -1L

                override fun writeTo(sink: BufferedSink) {
                    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
                    sink.writeUtf8(START)
                    for (programme in programmes) {
                        if (System.nanoTime() > end) {
                            wasCut.incrementAndGet()
                            break
                        }
                        sink.writeUtf8(programme)
                    }
                    if (wasCut.get() == 0) sink.writeUtf8("</tv>")
                    sink.flush()
                    sent.countDown()
                }
            }).onResponseEnd(SocketEffect.ShutdownConnection).build()
        }

        assertTrue(importer.refresh(id))

        assertEquals(0, wasCut.get())
        assertEquals(8_000, titles().size)
        assertEquals(NOW, row(id).guideUpdatedAt)
    }

    // The file it is loaded into

    private fun files(): List<File> = downloads.walk().filter { it.isFile }.toList()

    @Test fun the_file_is_gone_whatever_happens() = runBlocking {
        val id = addXtream("a")
        for (reply in listOf(
            MockResponse.Builder().body(guide(programme("a", 0.0, 1.0))),
            MockResponse.Builder().body(whole.substringBefore("</tv>")),
            MockResponse.Builder().body("<html>"),
            MockResponse.Builder().code(500),
        )) {
            replies["/xmltv.php"] = { reply.build() }
            importer.refresh(id)
            assertEquals(emptyList<File>(), files())
        }
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail BEFORE INSERT ON StagedProgramme BEGIN SELECT RAISE(ABORT, 'full'); END",
        )
        reply(guide(programme("a", 0.0, 1.0)))
        assertFalse(importer.refresh(id))
        assertEquals(emptyList<File>(), files())
    }

    @Test fun the_file_is_gone_after_cancelling_and_its_name_holds_no_login() = runBlocking {
        val id = addXtream("a")
        // More than what may wait in a buffer.
        val body = Stalling(guide(programme("a", 0.0, 1.0, "x".repeat(400_000))))
        reply(body)
        val running = async(Dispatchers.Default) { importer.refresh(id) }
        body.started.await()
        withTimeout(5_000) { while (files().none { it.length() > 0 }) delay(10) }
        val path = files().single().relativeTo(folder.root).path
        assertFalse(path, "demo" in path || "secret" in path)

        running.cancelAndJoin()
        body.release.countDown()

        assertEquals(emptyList<File>(), files())
    }

    @Test fun files_of_a_killed_import_are_deleted_by_the_next_one() = runBlocking {
        val id = addXtream("a")
        downloads.mkdirs()
        File(downloads, "99").writeText("left by another playlist")
        replies["/xmltv.php"] = { MockResponse.Builder().code(500).build() }

        importer.refresh(id)

        assertEquals(emptyList<File>(), files())
    }

    @Test fun a_guide_without_end_is_used_up_to_the_limit() = runBlocking {
        val id = addXtream("a")
        val programmes = Array(1_000) { programme("a", it / 60.0, (it + 1) / 60.0).replace("Text", "x".repeat(1_000)) }
        reply(guide(*programmes))

        assertTrue(importer(maxSize = 500_000).refresh(id))

        assertTrue("${titles().size}", titles().size in 300..500)
        assertNull(row(id).guideUpdatedAt)
        assertEquals(emptyList<File>(), files())
    }

    @Test fun full_storage_stops_the_download() = runBlocking {
        val id = addXtream("a")
        insertOld(id)
        reply(guide(programme("a", 0.0, 1.0)))

        assertFalse(importer(freeSpace = { 199L * 1024 * 1024 }).refresh(id))
        assertOldKept(id)
        assertEquals("Nothing is asked for that has no room", 0, requests.size)

        val left = AtomicInteger(4)
        val programmes = Array(8_000) { programme("a", it / 200.0, (it + 1) / 200.0).replace("Text", "x".repeat(1_000)) }
        reply(guide(*programmes))
        val filling = importer(freeSpace = { if (left.decrementAndGet() > 0) 1_000_000_000 else 0 })
        assertTrue(filling.refresh(id))
        assertTrue("${titles().size}", titles().size in 1_000..6_000)
        assertNull(row(id).guideUpdatedAt)
    }

    @Test fun something_else_is_not_downloaded_to_its_end() = runBlocking {
        val id = addXtream("a")
        val written = AtomicLong()
        replies["/xmltv.php"] = {
            MockResponse.Builder().body(object : MockResponseBody {
                override val contentLength = -1L

                override fun writeTo(sink: BufferedSink) {
                    // A stream, which never ends.
                    while (written.addAndGet(8_192) < 200_000_000) sink.write(ByteArray(8_192) { 'G'.code.toByte() })
                }
            }).onResponseEnd(SocketEffect.ShutdownConnection).build()
        }

        assertFalse(importer.refresh(id))

        assertTrue("${written.get()}", written.get() < 100_000_000)
    }

    // Reading

    @Test fun a_cut_gzip_file_gives_all_that_can_be_read() {
        val text = guide(programme("a", 0.0, 1.0, "First"), programme("a", 1.0, 2.0, "Second"))
            .replace("Text", "Long text. ".repeat(200))
        // Everything but the end and the checksum.
        val cut = Buffer().apply { gzip(text.substringBefore("</tv>")).let { write(it, it.size - 8) } }
        val titles = ArrayList<String?>()

        assertThrows(IOException::class.java) { parseXmltv(cut).forEach { titles += it.title } }

        assertEquals(listOf("First", "Second"), titles)
    }

    @Test fun reads_gzip_in_several_parts() {
        val text = guide(programme("a", 0.0, 1.0, "First"), programme("a", 1.0, 2.0, "Second"))
        val half = text.length / 2
        fun parts() = gzip(text.take(half)).apply { writeAll(gzip(text.drop(half))) }
        fun titles(body: Buffer): List<String?> = parseXmltv(body).map { it.title }.toList()

        assertEquals(listOf("First", "Second"), titles(parts()))
        for (end in listOf(ByteArray(1_000), "\n".toByteArray(), byteArrayOf(0x1f), "more".toByteArray())) {
            assertEquals(listOf("First", "Second"), titles(gzip(text).write(end)))
            assertEquals(listOf("First", "Second"), titles(parts().write(end)))
        }
        val whole = parts()
        for (missing in listOf(1L, 9L, 40L, gzip(text.drop(half)).size - 5)) {
            val cut = Buffer().apply { write(whole.copy(), whole.size - missing) }
            assertThrows("$missing", IOException::class.java) { parseXmltv(cut).forEach { } }
        }
        val damaged = gzip(text).readByteArray().also { it[it.size - 6] = (it[it.size - 6] + 1).toByte() }
        assertThrows(IOException::class.java) { parseXmltv(Buffer().write(damaged)).forEach { } }
    }

    @Test fun reads_every_optional_part_of_a_gzip_header() {
        val plain = gzip(guide(programme("a", 0.0, 1.0))).readByteArray()
        val header = plain.copyOf(10).also { it[3] = 0x1e }
        val extra = byteArrayOf(3, 0, 1, 2, 3) + "guide.xml".toByteArray() + 0 + "note".toByteArray() + 0
        val check = CRC32().apply { update(header + extra) }.value.toInt()

        val body = Buffer().write(header).write(extra).writeShortLe(check).write(plain, 10, plain.size - 10)

        assertEquals(listOf("Name"), parseXmltv(body).map { it.title }.toList())
    }

    /** Each is larger than the memory of the test, which would run out if one was kept. */
    @Test fun one_huge_part_is_not_kept_in_memory() {
        val before = guide().removeSuffix("</tv>\n")
        val huge = listOf(
            before + "<programme start=\"20261229150000\" channel=\"b\"><title>Long</title><desc>" to "</desc></programme>",
            before + "<programme start=\"20261229150000\" channel=\"b\"><title>Long</title><desc><![CDATA[" to "]]></desc></programme>",
            before + "<channel id=\"" to "\"/>",
            before + "<!-- " to " -->",
            before + "<?note " to "?>",
            before.replace("\"xmltv.dtd\"", "\"xmltv.dtd\" [<!ENTITY a \"") to "\"> <!-- it's ]> --> ]><tv>",
        )
        for ((start, end) in huge) {
            val open = if ("ENTITY" in start) start.substringBeforeLast("><tv>") else start
            val rest = end + programme("a", 0.0, 1.0, "After") + "</tv>"

            val entries = parseXmltv(repeating(open, HUGE, rest)).toList()

            assertEquals(open.takeLast(20), "After", entries.last().title)
            assertEquals(if ("Long" in open) 2 else 1, entries.size)
        }
    }

    @Test fun long_values_end_with_a_whole_character() {
        for (first in listOf("", "x")) {
            val long = first + "č".repeat(100_000)
            val entry = parse(guide(programme(long, 0.0, 1.0, "$long<![CDATA[$long]]>"), programme("a", 0.0, 1.0))).first()
            assertTrue(entry.channel.length in 32_000..33_000)
            assertEquals("", entry.channel.removePrefix(first).trim('č'))
            assertEquals("", entry.title!!.removePrefix(first).trim('č'))
        }
    }

    @Test fun endless_nesting_and_tags_are_turned_down() {
        val before = guide().removeSuffix("</tv>\n")
        assertThrows(NotAGuideException::class.java) { parse(before + "<a>".repeat(10_000) + "</a>".repeat(10_000) + "</tv>") }
        assertThrows(NotAGuideException::class.java) { parse(before + "<a " + "b=\"\" ".repeat(300_000) + "/></tv>") }
    }

    @Test fun unusual_times_are_skipped() {
        for (time in listOf("", "x", "2026", "20261329150000", "20260230150000", "20261229250000", "20261229150000 +99", "20261229150000 CET")) {
            assertNull(time, startOf(time))
        }
    }

    @Test fun takes_the_first_title_with_text() {
        val entries = parse(
            guide(
                "<programme start=\"20261229150000\" channel=\"a\"><desc>No</desc><title> </title>" +
                    "<title lang=\"en\">\n <![CDATA[Fish & ]]>Chips<!-- no --> &amp; Peas </title><title>Second</title></programme>",
                "<programme start=\"20261229150000\" channel=\"a\"><title/></programme>",
                "<programme start=\"20261229150000\" channel=\" \"><title>A</title></programme>",
                "<programme start=\"20261229150000\"><title>A</title></programme>",
                "<programme channel=\"a\"><title>A</title></programme>",
                "<programme start=\"20261229150000\" channel=\"a\" />",
            ),
        )

        // Without a title it only says when the program before it ends.
        assertEquals(listOf("Fish & Chips & Peas", null, null), entries.map { it.title })
    }

    @Test fun unknown_entities_do_not_fail_the_file() {
        val entries = parse(
            guide(
                "<channel id=\"a\"><icon src=\"http://example.test:8080/?a=1&b=2&copy;\"/></channel>",
                programme("a", 0.0, 1.0, "A&nbsp;B"),
                programme("a", 1.0, 2.0, "A &foo; B & C"),
                programme("a", 2.0, 3.0, "&#268;a&#x10D;ak &lt;3 &#xZZ; &#99999999;"),
                programme("a", 3.0, 4.0, "<![CDATA[A &nbsp; ]] B]]>"),
            ),
        )

        assertEquals(
            listOf("A\u00a0B", "A &foo; B & C", "Čačak <3 &#xZZ; &#99999999;", "A &nbsp; ]] B"),
            entries.map { it.title },
        )
    }

    @Test fun declared_entities_are_never_expanded() {
        val secret = File(folder.root, "file.txt").apply { writeText("content") }
        val bomb = (1..9).joinToString("") { "<!ENTITY l$it \"${"&l${it - 1};".repeat(10)}\">" }
        val text = guide(programme("a", 0.0, 1.0, "&l9;|&file;")).replace(
            "<!DOCTYPE tv SYSTEM \"xmltv.dtd\">",
            "<!DOCTYPE tv SYSTEM \"${server.url("/xmltv.dtd")}\" [<!ENTITY l0 \"lol\">$bomb" +
                "<!ENTITY file SYSTEM \"${secret.toURI()}\">]>",
        )
        assertTrue("ENTITY" in text)

        assertEquals(listOf("&l9;|&file;"), parse(text).map { it.title })
        val wide = Buffer().write(text.replace("UTF-8", "UTF-16").toByteArray(Charsets.UTF_16))
        assertEquals(listOf("&l9;|&file;"), parseXmltv(wide).map { it.title }.toList())
        assertEquals(0, requests.size)
    }

    @Test fun reads_other_encodings() {
        val text = guide(programme("a", 0.0, 1.0, "Čačak &amp; Šabac"))
        val latin2 = text.replace("UTF-8", "ISO-8859-2").toByteArray(charset("ISO-8859-2"))
        val utf16 = text.replace("UTF-8", "UTF-16").toByteArray(Charsets.UTF_16)
        val marked = "\uFEFF$text".toByteArray()
        val late = "\n\n$text".toByteArray()

        for (bytes in listOf(latin2, utf16, marked, late)) {
            assertEquals("Čačak & Šabac", parseXmltv(Buffer().write(bytes)).single().title)
        }
    }

    @Test fun anything_else_is_not_a_guide() {
        val others = listOf(
            "",
            "Not found",
            "<!DOCTYPE html><html><body><p>demo secret</p></body></html>",
            guide(programme("a", 0.0, 1.0)).replace("<tv>", "<guide>").replace("</tv>", "</guide>"),
            guide(programme("a", 0.0, 1.0), "</programme>"),
            guide("<programme start=\"20261229150000\" channel=\"a\"><title>A</programme>"),
        )
        for (text in others) assertThrows(text, NotAGuideException::class.java) { parse(text) }
    }

    // Importing

    @Test fun a_missing_stop_is_the_next_start() = runBlocking {
        val id = addXtream("a", "b", "c")
        reply(
            guide(
                // Not in order, and channels mixed.
                programme("a", 2.0, null, "second"),
                programme("b", 1.0, 2.0),
                programme("a", 0.0, null, "first"),
                programme("a", 3.5, null, "last"),
                // Neighbors outside of the two days count too.
                programme("b", -9.0, null, "long over"),
                programme("b", -8.0, -7.0, "over"),
                programme("c", -9.0, null, "still on"),
                programme("c", 47.0, null, "late"),
                programme("c", 60.0, 61.0),
                programme("c", 50.0, 51.0),
            ),
        )

        importer.refresh(id)

        assertEquals(listOf("a first", "a second", "b Name", "c still on", "c late"), titles())
        assertEquals(listOf(2.0, 3.5, 2.0, 47.0, 50.0), stops())
    }

    @Test fun missing_stops_are_found_across_batches() = runBlocking {
        val id = addXtream("a", "b")
        // One a minute on each channel, in no order and with the channels mixed.
        val programmes = (0 until 1_500).flatMap { minute ->
            listOf("a", "b").map { programme(it, minute / 60.0, null, "$it$minute") }
        }.shuffled(Random(7))
        reply(guide(*programmes.toTypedArray()))

        assertTrue(importer.refresh(id))

        val expected = listOf("a", "b").flatMap { channel -> (0 until 1_499).map { "$channel $channel$it" } }
        assertEquals(expected, titles())
        val lengths = db.openHelper.readableDatabase.query("SELECT DISTINCT stop - start FROM Programme").use {
            buildList { while (it.moveToNext()) add(it.getLong(0)) }
        }
        assertEquals(listOf(60_000L), lengths)
    }

    @Test fun a_program_without_a_title_only_ends_the_one_before() = runBlocking {
        val id = addXtream("a", "b", "c")
        reply(
            guide(
                programme("a", 0.0, null, "first"),
                programme("a", 1.0, 2.0, " "),
                programme("a", 3.0, 4.0, "second"),
                // The same start with a title: that one counts, whichever comes first.
                programme("b", 1.0, 1.0, ""),
                programme("b", 1.0, 2.0, "titled"),
                programme("b", 0.0, null, "before"),
                programme("c", -9.0, null, "long over"),
                programme("c", -8.0, null, ""),
                programme("c", 47.0, null, "late"),
                programme("c", 50.0, null, ""),
            ),
        )

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a first", "a second", "b before", "b titled", "c late"), titles())
        assertEquals(listOf(1.0, 4.0, 1.0, 2.0, 50.0), stops())
        assertEquals(emptyList<String>(), titles("StagedProgramme"))
    }

    @Test fun a_guide_without_a_usable_program_keeps_old() = runBlocking {
        val id = addXtream("a")
        insertOld(id)
        val guides = listOf(
            guide(),
            guide(programme("a", -9.0, -8.0), programme("a", 50.0, 51.0)),
            guide(programme("b", 0.0, 1.0)),
            guide(programme("a", 0.0, null)),
            guide(programme("a", -9.0, null), programme("a", -8.0, null)),
            guide(programme("a", 0.0, 1.0, " ")),
        )
        for (guide in guides) {
            reply(guide)

            assertFalse(guide, importer.refresh(id))

            assertOldKept(id)
        }
    }

    @Test fun an_empty_address_and_a_failed_one_keep_old() = runBlocking {
        val id = addM3u("a", guideUrls = listOf("/empty", "/cut").map { server.url(it).toString() })
        insertOld(id)
        reply(guide(), "/empty")
        reply(guide().substringBefore("</tv>"), "/cut")

        assertFalse(importer.refresh(id))

        assertOldKept(id)
        assertEquals(2, requests.size)
    }

    @Test fun impossible_and_repeated_programs_are_skipped() = runBlocking {
        val id = addXtream("a")
        reply(
            guide(
                programme("a", 1.0, 1.0, "empty"),
                programme("a", 1.0, 0.5, "backwards"),
                programme("a", 1.0, 2.0, "first"),
                programme("a", 1.0, 3.0, "repeated"),
            ),
        )

        importer.refresh(id)

        assertEquals(listOf("a first"), titles())
        assertEquals(listOf(2.0), stops())
    }

    @Test fun a_new_guide_replaces_only_its_own_playlist() = runBlocking {
        val other = addXtream("a")
        val id = addXtream("a")
        insertOld(other)
        insertOld(id)
        reply(guide(programme("a", 0.0, 1.0, "New")))

        assertTrue(importer.refresh(id))

        assertEquals("Old", nowNext(other, "a").getValue("a").now?.title)
        assertEquals("New", nowNext(id, "a").getValue("a").now?.title)
        assertEquals(2, titles().size)
        assertNull(row(other).guideUpdatedAt)
    }

    @Test fun errors_keep_old() = runBlocking {
        val id = addXtream("a")
        insertOld(id)
        val html = "<!DOCTYPE html><html><body>demo secret</body></html>"
        val broken = guide("</programme>", programme("a", 0.0, 1.0))
        for (reply in listOf(
            MockResponse.Builder().code(500),
            MockResponse.Builder().code(403),
            MockResponse.Builder().body(html),
            MockResponse.Builder().body(broken),
            MockResponse.Builder(),
        )) {
            replies["/xmltv.php"] = { reply.build() }

            assertFalse(importer.refresh(id))

            assertOldKept(id)
        }
        box.lost = true
        assertFalse(importer.refresh(id))
        assertOldKept(id)
    }

    @Test fun storage_errors_keep_old() = runBlocking {
        val id = addXtream("a")
        insertOld(id)
        reply(guide(programme("a", 0.0, 1.0)))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail BEFORE INSERT ON Programme BEGIN SELECT RAISE(ABORT, 'full'); END",
        )

        assertFalse(importer.refresh(id))

        assertOldKept(id)
    }

    @Test fun leftover_staging_is_cleared() = runBlocking {
        val other = addXtream("a")
        val id = addXtream("a")
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO StagedProgramme (playlistId, source, epgId, start, endOnly, stop, title) " +
                "SELECT id, 0, 'a', ${at(0.5)}, 0, ${at(1.0)}, 'Leftover' FROM Playlist",
        )
        reply(guide(programme("a", 0.0, 0.5)))

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a Name"), titles())
        assertEquals(emptyList<String>(), titles("StagedProgramme"))
        assertNull(row(other).guideUpdatedAt)
    }

    // Addresses

    @Test fun a_list_without_an_address_does_nothing() = runBlocking {
        val id = addM3u("a", guideUrls = emptyList())
        insertOld(id)

        assertFalse(importer.refresh(id))

        assertOldKept(id)
        assertEquals(0, requests.size)
        assertFalse(importer.refresh(id + 1))
    }

    @Test fun a_get_php_link_has_a_guide_on_the_same_server() = runBlocking {
        val url = server.url("/panel/get.php?username=demo&password=a%26b%20c&type=m3u_plus&output=ts")
            .newBuilder().username("web").password("site").build().toString()
        val id = add(Source.M3u(url), "a")
        reply(guide(programme("a", 0.0, 1.0)), "/panel/xmltv.php")

        assertTrue(importer.refresh(id))

        val request = requests.single()
        assertEquals("demo", request.url.queryParameter("username"))
        assertEquals("a&b c", request.url.queryParameter("password"))
        assertEquals(2, request.url.querySize)
        assertEquals(Credentials.basic("web", "site"), request.headers["Authorization"])
    }

    @Test fun the_address_in_the_header_goes_before_get_php() = runBlocking {
        val named = server.url("/epg?u=demo&p=secret").toString()
        val id = addM3u("a", guideUrls = listOf(named), path = "/get.php")
        reply(guide(programme("a", 0.0, 1.0)), "/epg")

        assertTrue(importer.refresh(id))

        assertEquals(listOf("/epg?u=demo&p=secret"), requests.map { it.target })
    }

    @Test fun the_first_address_wins_a_shared_channel() = runBlocking {
        val id = addM3u("a", "b", guideUrls = listOf("/1", "/2").map { server.url(it).toString() })
        reply(guide(programme("a", 0.0, 1.0, "First")), "/1")
        reply(guide(programme("a", 1.0, 2.0, "Second"), programme("b", 0.0, 1.0, "Second")), "/2")

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a First", "b Second"), titles())
    }

    @Test fun one_complete_address_is_enough() = runBlocking {
        val urls = listOf("/good", "/gone").map { server.url(it).toString() }
        val id = addM3u("a", "b", guideUrls = urls + "not an address")
        insertOld(id)
        reply(guide(programme("a", 0.0, 1.0, "Good")), "/good")

        assertTrue(importer.refresh(id))

        assertEquals(listOf("a Good"), titles())
        assertNull("Nothing is known about b", row(id).guideUpdatedAt)
        assertEquals(2, requests.size)

        reply(guide(programme("a", 0.0, 1.0, "Good"), programme("b", 0.0, 1.0, "Good")), "/good")
        assertTrue(importer.refresh(id))
        assertEquals("Nothing is missing, so the dead address does not matter", NOW, row(id).guideUpdatedAt)
    }

    // At the same time

    @Test fun two_calls_do_the_work_once() = runBlocking {
        val id = addXtream("a")
        val body = Stalling(guide(programme("a", 0.0, 1.0)))
        reply(body)
        val first = async(Dispatchers.Default) { importer.refresh(id) }
        body.started.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { importer.refresh(id) }
        body.release.countDown()

        assertTrue(first.await())
        assertTrue(second.await())
        assertEquals(1, requests.size)
        assertTrue(importer.refresh(id))
        assertEquals(2, requests.size)
    }

    @Test fun a_cancelled_call_leaves_the_work_to_the_waiting_one() = runBlocking {
        val id = addXtream("a")
        val body = Stalling(guide(programme("a", 0.0, 1.0)))
        reply(body)
        val first = async(Dispatchers.Default) { importer.refresh(id) }
        body.started.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { importer.refresh(id) }
        reply(guide(programme("a", 0.0, 1.0)))

        withTimeout(5_000) { first.cancelAndJoin() }
        body.release.countDown()

        assertTrue(first.isCancelled)
        assertTrue(second.await())
        assertEquals(listOf("a Name"), titles())
        assertEquals(emptyList<String>(), titles("StagedProgramme"))
    }

    @Test fun an_edited_source_drops_the_result() = runBlocking {
        val id = addXtream("a")
        insertOld(id)
        val body = Stalling(guide(programme("a", 0.0, 1.0, "From the old source")))
        reply(body)
        val running = async(Dispatchers.Default) { importer.refresh(id) }
        body.started.await()
        val other = login("changed").login
        db.catalogDao().updatePlaylist(
            row(id).copy(
                secret = box.seal(
                    """{"server":"${other.server}","username":"${other.username}","password":"${other.password}"}""",
                ),
            ),
        )
        // Called after the edit, so it has to bring the guide of the new source.
        val later = async(start = CoroutineStart.UNDISPATCHED) { importer.refresh(id) }
        reply(guide(programme("a", 0.0, 1.0, "From the new source")))
        body.release.countDown()

        assertFalse(running.await())
        assertTrue(later.await())
        assertEquals(listOf("a From the new source"), titles())
        assertEquals("changed", requests.last().url.queryParameter("password"))
    }

    @Test fun a_removed_playlist_leaves_nothing() = runBlocking {
        val id = addXtream("a")
        val body = Stalling(guide(programme("a", 0.0, 1.0)))
        reply(body)
        val running = async(Dispatchers.Default) { importer.refresh(id) }
        body.started.await()
        playlists.remove(id)
        body.release.countDown()

        assertFalse(running.await())
        assertEquals(emptyList<String>(), titles())
        assertEquals(emptyList<String>(), titles("StagedProgramme"))
    }

    // Now and next

    @Test fun a_program_is_on_from_its_start_until_its_stop() = runBlocking {
        val id = addXtream()
        val one = Programme(id, "a", at(0.0), at(1.0), "One")
        val two = Programme(id, "a", at(1.0), at(2.0), "Two")
        insert(one, two)

        assertEquals(NowNext(null, one), nowNext(id, "a", hours = -0.1)["a"])
        assertEquals(NowNext(one, two), nowNext(id, "a", hours = 0.0)["a"])
        assertEquals(NowNext(two, null), nowNext(id, "a", hours = 1.0)["a"])
        assertEquals(NowNext(null, null), nowNext(id, "a", hours = 2.0)["a"])
    }

    @Test fun of_two_programs_at_once_the_later_one_is_on() = runBlocking {
        val id = addXtream()
        insert(Programme(id, "a", at(-2.0), at(3.0), "Long"), Programme(id, "a", at(-1.0), at(1.0), "Short"))

        assertEquals("Short", nowNext(id, "a").getValue("a").now?.title)
    }

    @Test fun every_requested_id_is_there() = runBlocking {
        val id = addXtream()
        val other = addXtream()
        insert(Programme(id, "c1999", at(0.0), at(1.0), "Last"), Programme(other, "c5", at(0.0), at(1.0), "Not mine"))
        val ids = (0 until 2_000).map { "C$it" }

        val found = db.guideDao().nowNext(id, ids, NOW).first()

        assertEquals(ids.toSet(), found.keys)
        assertEquals(NowNext(null, null), found["C5"])
        assertEquals("Last", found.getValue("C1999").now?.title)
        assertEquals(emptyMap<String, NowNext>(), db.guideDao().nowNext(id, emptyList(), NOW).first())
    }

    @Test fun a_new_guide_is_seen_at_once() = runBlocking {
        val id = addXtream("a")
        reply(guide(programme("a", 0.0, 1.0)))
        val seen = Channel<String?>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.Default) {
            db.guideDao().nowNext(id, listOf("a"), NOW).collect { seen.send(it.getValue("a").now?.title) }
        }
        assertNull(withTimeout(5_000) { seen.receive() })

        importer.refresh(id)

        assertEquals("Name", withTimeout(5_000) { seen.receive() })
        watching.cancelAndJoin()
    }

    @Test fun errors_hold_no_content() {
        val error = assertThrows(NotAGuideException::class.java) { parse("<html>demo secret</html>") }
        assertFalse("secret" in error.stackTraceToString())
    }

    /** [start], then [count] times the letter x, then [end]. */
    private fun repeating(start: String, count: Long, end: String) = object : okio.Source {
        private val first = Buffer().writeUtf8(start)
        private val last = Buffer().writeUtf8(end)
        private val letters = ByteArray(8_192) { 'x'.code.toByte() }
        private var left = count

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (!first.exhausted()) return first.read(sink, byteCount)
            if (left == 0L) return last.read(sink, byteCount)
            val size = minOf(byteCount, left, letters.size.toLong())
            sink.write(letters, 0, size.toInt())
            left -= size
            return size
        }

        override fun timeout() = Timeout.NONE

        override fun close() = Unit
    }.buffer()

    /** Sends the first half, then holds the rest back until [release]. */
    private class Stalling(private val text: String) : MockResponseBody {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        override val contentLength = text.length.toLong()

        override fun writeTo(sink: BufferedSink) {
            sink.writeUtf8(text.take(text.length / 2)).flush()
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
            sink.writeUtf8(text.drop(text.length / 2)).flush()
        }
    }

    /** Like the real one, it never seals the same text to the same bytes. */
    private class FakeSecretBox : SecretBox {
        private val sealed = AtomicInteger()
        @Volatile var lost = false

        override fun seal(text: String): ByteArray =
            byteArrayOf(sealed.incrementAndGet().toByte()) + text.reversed().toByteArray()

        override fun open(data: ByteArray): String {
            if (lost) throw SecretLostException()
            return String(data, 1, data.size - 1).reversed()
        }
    }

    private companion object {
        const val NOW = 1_798_554_600_000
        const val HUGE = 600_000_000L
        const val HOUR = 3_600_000.0
        const val START = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><!DOCTYPE tv SYSTEM \"xmltv.dtd\"><tv>\n"
        val xmltvTime: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC)
    }
}
