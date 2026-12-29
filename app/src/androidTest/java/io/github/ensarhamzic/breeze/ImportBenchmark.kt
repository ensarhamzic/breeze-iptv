package io.github.ensarhamzic.breeze

import android.os.Bundle
import android.os.Debug
import android.util.Log
import androidx.room.RoomRawQuery
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.openBreezeDb
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.KeystoreSecretBox
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.refresh.CatalogImporter
import io.github.ensarhamzic.breeze.data.refresh.CatalogLabels
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.data.settingsStore
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import java.io.File
import java.security.KeyStore
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.BufferedSink
import okio.utf8Size
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private const val CHANNELS = 28_000
private const val MOVIES = 20_000
private const val EPISODES = 102_000
private const val EPISODES_PER_SERIES = 24
private const val ENTRIES = CHANNELS + MOVIES + EPISODES
private const val NAME = "import-benchmark.db"
private const val KEY_ALIAS = "breeze.benchmark"
private const val HEADER =
    "#EXTM3U url-tvg=\"http://example.test:8080/xmltv.php?username=demo&password=secret\"\n"
private const val MEGABYTE = 1024.0 * 1024.0
private val TIME_LIMIT = 30.seconds
private const val MEMORY_LIMIT_MB = 100.0

/** Times loading an M3U list the size of a large real one, first into nothing, then over itself. */
@RunWith(AndroidJUnit4::class)
class ImportBenchmark {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val settingsFile = File(context.cacheDir, "import-benchmark.preferences_pb")
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Part of every name, so that a read shows which list it saw. */
    @Volatile private var version = 0

    @Volatile private lateinit var list: GeneratedList

    @Before
    fun start() {
        clean()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse.Builder().body(list).build()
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
    fun large_m3u_is_imported_within_limits() = runBlocking {
        val bytes = GeneratedList(1).contentLength
        report("entries=$ENTRIES bytes=$bytes averageEntry=${format(bytes.toDouble() / ENTRIES)}")

        var db = openBreezeDb(context, NAME)
        val http = OkHttpClient()
        val xtream = XtreamClient(http)
        val m3u = M3uClient(http)
        val settings = settingsStore(scope) { settingsFile }
        val playlists = PlaylistRepository(db.catalogDao(), KeystoreSecretBox(KEY_ALIAS), settings, xtream, m3u)
        val service = RefreshService(
            CatalogImporter(db, playlists, xtream, m3u, CatalogLabels("Other", "Untitled")),
            scope,
        )
        list = GeneratedList(version)
        val source = Source.M3u(server.url("/get.php?username=demo&password=secret").toString())
        val id = playlists.add("Demo", source)

        val results = listOf("first", "again").map { run ->
            version++
            list = GeneratedList(version)
            measure(run, db, service, id)
        }

        assertEquals(CHANNELS, count(db, "Item WHERE type = 'LIVE'"))
        assertEquals(MOVIES, count(db, "Item WHERE type = 'MOVIE'"))
        assertEquals(EPISODES / EPISODES_PER_SERIES, count(db, "Item WHERE type = 'SERIES'"))
        assertEquals(EPISODES, count(db, "Episode"))

        db.close()
        val opening = measureTime {
            db = openBreezeDb(context, NAME)
            assertEquals(60, firstChannels(db, id).size)
        }
        report("openAndReadFirst60=${format(opening.ms)} ms")
        report("databaseFile=${format(context.getDatabasePath(NAME).length() / MEGABYTE)} MB")
        db.close()

        for (result in results) {
            assertTrue("took ${result.time}", result.time < TIME_LIMIT)
            assertTrue("used ${result.memoryMb} MB", result.memoryMb < MEMORY_LIMIT_MB)
        }
    }

    private class Result(val time: Duration, val memoryMb: Double)

    private suspend fun measure(run: String, db: BreezeDb, service: RefreshService, id: Long): Result {
        val clock = TimeSource.Monotonic.markNow()
        var loaded = Duration.ZERO
        val watching = scope.launch(Dispatchers.Unconfined) {
            service.state(id).collect {
                if (it == RefreshState.Loading(ENTRIES)) loaded = clock.elapsedNow()
            }
        }
        var swapped = Duration.ZERO
        var longest = Duration.ZERO
        var reads = 0
        val expected = "v$version "
        val reading = scope.launch(Dispatchers.IO) {
            while (isActive) {
                var channels: List<Item>
                val read = measureTime { channels = firstChannels(db, id) }
                reads++
                longest = maxOf(longest, read)
                if (swapped == Duration.ZERO && channels.firstOrNull()?.name?.startsWith(expected) == true) {
                    swapped = clock.elapsedNow()
                }
                delay(5.milliseconds)
            }
        }
        val memory = MemoryPeak()
        val state: RefreshState
        val time = measureTime { state = service.refresh(id) }
        val memoryMb = memory.stop()
        reading.cancelAndJoin()
        watching.cancelAndJoin()

        assertEquals(RefreshState.Idle, state)
        assertTrue("the swap was not seen", swapped > loaded && loaded > Duration.ZERO)
        report(
            "$run: total=${format(time.ms)} ms swap=${format((swapped - loaded).ms)} ms " +
                "extraMemory=${format(memoryMb)} MB longestRead=${format(longest.ms)} ms reads=$reads",
        )
        return Result(time, memoryMb)
    }

    /**
     * Samples the used Java heap plus the allocated native heap, where SQLite keeps its pages, every
     * 20 ms, and compares the highest sum with the one before. Garbage that has not been collected
     * yet and the local server count too, so the real need is lower.
     */
    private class MemoryPeak {
        private val before: Long
        private val peak = AtomicLong()
        @Volatile private var running = true
        private val sampling: Thread

        init {
            repeat(2) {
                Runtime.getRuntime().gc()
                Thread.sleep(200)
            }
            before = used()
            sampling = thread {
                while (running) {
                    peak.set(maxOf(peak.get(), used()))
                    Thread.sleep(20)
                }
            }
        }

        fun stop(): Double {
            running = false
            sampling.join()
            return (peak.get() - before) / MEGABYTE
        }

        private fun used() = Runtime.getRuntime().run { totalMemory() - freeMemory() } +
            Debug.getNativeHeapAllocatedSize()
    }

    private suspend fun firstChannels(db: BreezeDb, id: Long): List<Item> = db.catalogDao().items(
        RoomRawQuery("SELECT * FROM Item WHERE playlistId = ? AND type = ? ORDER BY position LIMIT 60") {
            it.bindLong(1, id)
            it.bindText(2, ItemType.LIVE.name)
        },
    )

    private fun count(db: BreezeDb, from: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $from").use {
            it.moveToFirst()
            it.getInt(0)
        }

    private val Duration.ms get() = toDouble(DurationUnit.MILLISECONDS)

    private fun format(value: Double) = String.format(Locale.ROOT, "%.1f", value)

    private fun report(line: String) {
        Log.i("ImportBenchmark", line)
        InstrumentationRegistry.getInstrumentation()
            .sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
    }

    /** Written entry by entry while it is sent, and never whole in memory. */
    private class GeneratedList(private val version: Int) : MockResponseBody {
        override val contentLength =
            HEADER.length + (0 until ENTRIES).sumOf { entry(it, version).utf8Size() }

        override fun writeTo(sink: BufferedSink) {
            sink.writeUtf8(HEADER)
            for (index in 0 until ENTRIES) sink.writeUtf8(entry(index, version))
        }
    }
}

/** Shaped like a provider's list: channels, then movies, then the episodes of one series after another. */
private fun entry(index: Int, version: Int): String {
    val name: String
    val group: String
    val path: String
    var guideId = ""
    when {
        index < CHANNELS -> {
            name = "v$version HR: Šport Klub $index FHD"
            group = "EX YU | Channels ${index / 95}"
            guideId = "channel$index.test"
            path = "$index.ts"
        }
        index < CHANNELS + MOVIES -> {
            name = "v$version A Long Way Home $index (2024) MULTI-SUB"
            group = "VOD | Movies ${index / 300}"
            path = "movie/demo/secret/$index.mkv"
        }
        else -> {
            val episode = index - CHANNELS - MOVIES
            val number = episode % EPISODES_PER_SERIES
            name = "v$version The Quiet Harbour ${episode / EPISODES_PER_SERIES} " +
                "S%02d E%02d".format(Locale.ROOT, number / 12 + 1, number % 12 + 1)
            group = "SERIES | Shows ${episode / 2_400}"
            path = "series/demo/secret/$index.mp4"
        }
    }
    val link = if (index < CHANNELS) "demo/secret/$path" else path
    return "#EXTINF:-1 tvg-id=\"$guideId\" tvg-name=\"$name\" " +
        "tvg-logo=\"http://example.test:8080/images/covers/w600_and_h900_bestv2/$index.jpg\" " +
        "group-title=\"$group\",$name\nhttp://example.test:8080/$link\n"
}
