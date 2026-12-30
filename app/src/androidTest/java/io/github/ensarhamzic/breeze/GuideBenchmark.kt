package io.github.ensarhamzic.breeze

import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.NowNext
import io.github.ensarhamzic.breeze.data.db.nowNext
import io.github.ensarhamzic.breeze.data.db.openBreezeDb
import io.github.ensarhamzic.breeze.data.guide.GuideImporter
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.KeystoreSecretBox
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.settingsStore
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.measureTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private const val PROGRAMMES = 211_000
private const val GUIDE_CHANNELS = 3_600
private const val LISTED_CHANNELS = 3_000
private const val NAME = "guide-benchmark.db"
private const val KEY_ALIAS = "breeze.benchmark"
private const val LIST = "#EXTM3U\n#EXTINF:-1,One\nhttp://example.test:8080/demo/secret/1.ts\n"
private const val START = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE tv SYSTEM \"xmltv.dtd\">\n<tv>\n"
private const val END = "</tv>\n"
private const val DESCRIPTION =
    "A family returns to the coast after many years, and finds that the house by the harbour is no longer " +
        "empty. While the storm keeps everyone inside, old letters tell another story. (S2 E4)"
private val TIME_LIMIT = 60.seconds
private const val MEMORY_LIMIT_MB = 100.0
private val QUERY_LIMIT = 50.milliseconds

/** Times loading a TV guide the size of a large real one, first into nothing, then over itself. */
@RunWith(AndroidJUnit4::class)
class GuideBenchmark {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val settingsFile = File(context.cacheDir, "guide-benchmark.preferences_pb")
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val now = System.currentTimeMillis()
    private val guide = GeneratedGuide(now)

    @Before
    fun start() {
        clean()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse.Builder().run {
                if (request.url.encodedPath == "/xmltv.php") body(guide) else body(LIST)
            }.build()
        }
        server.start()
    }

    @After
    fun stop() {
        scope.cancel()
        server.close()
        clean()
    }

    private fun clean() {
        context.deleteDatabase(NAME)
        settingsFile.delete()
        KeyStore.getInstance("AndroidKeyStore").run {
            load(null)
            deleteEntry(KEY_ALIAS)
        }
    }

    @Test
    fun large_guide_is_imported_within_limits() = runBlocking {
        report("programs=$PROGRAMMES channels=$GUIDE_CHANNELS listed=$LISTED_CHANNELS bytes=${guide.contentLength}")
        val db = openBreezeDb(context, NAME)
        val http = OkHttpClient()
        val playlists = PlaylistRepository(
            db.catalogDao(), KeystoreSecretBox(KEY_ALIAS), settingsStore(scope) { settingsFile },
            XtreamClient(http), M3uClient(http),
        )
        val importer = GuideImporter(db, playlists, http, File(context.cacheDir, "guide-benchmark"), clock = { now })
        val id = playlists.add("Demo", Source.M3u(server.url("/get.php?username=demo&password=secret").toString()))
        db.catalogDao().insertItems(
            List(LISTED_CHANNELS) {
                Item(id, ItemType.LIVE, "$it", "One", "one", null, "", it, "channel$it.test", "ts", null)
            },
        )

        val imports = listOf("first", "again").map { run ->
            val memory = MemoryPeak()
            val succeeded: Boolean
            val time = measureTime { succeeded = importer.refresh(id) }
            val memoryMb = memory.stop()
            assertTrue(succeeded)
            report("$run: total=${format(time.ms)} ms extraMemory=${format(memoryMb)} MB")
            time to memoryMb
        }

        val queries = List(50) { run ->
            // Other channels every time, spread over the guide.
            val ids = List(20) { "channel${(run * 61 + it * 149) % LISTED_CHANNELS}.test" }
            val found: Map<String, NowNext>
            val time = measureTime { found = db.guideDao().nowNext(id, ids, now).first() }
            assertEquals(20, found.size)
            assertTrue(found.values.all { it.now != null && it.next != null })
            time
        }
        val kept = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM Programme").use {
            it.moveToFirst()
            it.getInt(0)
        }
        report(
            "nowNext20: first=${format(queries.first().ms)} ms median=${format(queries.sorted()[25].ms)} ms " +
                "longest=${format(queries.max().ms)} ms storedPrograms=$kept",
        )
        db.close()
        report("databaseFile=${format(context.getDatabasePath(NAME).length() / MEGABYTE)} MB")

        for ((time, memoryMb) in imports) {
            assertTrue("took $time", time < TIME_LIMIT)
            assertTrue("used $memoryMb MB", memoryMb < MEMORY_LIMIT_MB)
        }
        assertTrue("took ${queries.max()}", queries.max() < QUERY_LIMIT)
    }

    private val Duration.ms get() = toDouble(DurationUnit.MILLISECONDS)

    private fun format(value: Double) = String.format(Locale.ROOT, "%.1f", value)

    private fun report(line: String) {
        Log.i("GuideBenchmark", line)
        InstrumentationRegistry.getInstrumentation()
            .sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
    }

    /** Written entry by entry while it is sent, and never whole in memory. All of it is ASCII. */
    private class GeneratedGuide(now: Long) : MockResponseBody {
        private val time = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC)

        /** One hour each, from six hours ago, so that most of them are within the kept time. */
        private val hours = List(PROGRAMMES / GUIDE_CHANNELS + 2) {
            time.format(Instant.ofEpochMilli(now + (it - 6).hours.inWholeMilliseconds)) + " +0000"
        }

        override val contentLength = entries().sumOf { it.length.toLong() }

        override fun writeTo(sink: BufferedSink) {
            for (entry in entries()) sink.writeUtf8(entry)
        }

        private fun entries() = sequence {
            yield(START)
            for (channel in 0 until GUIDE_CHANNELS) {
                yield("<channel id=\"Channel$channel.test\"><display-name>Channel $channel</display-name></channel>\n")
            }
            for (index in 0 until PROGRAMMES) yield(programme(index))
            yield(END)
        }

        private fun programme(index: Int): String {
            // One channel after another; the first ones get the remainder.
            val perChannel = PROGRAMMES / GUIDE_CHANNELS
            val longer = PROGRAMMES % GUIDE_CHANNELS
            val inLonger = longer * (perChannel + 1)
            val channel: Int
            val number: Int
            if (index < inLonger) {
                channel = index / (perChannel + 1)
                number = index % (perChannel + 1)
            } else {
                channel = longer + (index - inLonger) / perChannel
                number = (index - inLonger) % perChannel
            }
            return "<programme start=\"${hours[number]}\" stop=\"${hours[number + 1]}\" channel=\"Channel$channel.test\" >" +
                "<title>The Quiet Harbour $index</title><desc>$DESCRIPTION</desc></programme>\n"
        }
    }
}
