package io.github.ensarhamzic.breeze

import android.os.Bundle
import android.util.Log
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.db.search
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.measureTime

private const val ITEMS = 100_000
private const val RUNS = 20
private const val NAME = "search-benchmark.db"
private const val LIMIT_MS = 100.0
private const val PHONE_LIMIT_MS = 30.0
private val QUERIES = listOf("a", "hr", "sport", "the", "hrt 1", "zzzqqq")

/** Times search over a database file the size of a large playlist. */
@RunWith(AndroidJUnit4::class)
class SearchBenchmark {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun open() = Room.databaseBuilder(context, BreezeDb::class.java, NAME).build()

    @Before
    @After
    fun delete() {
        context.deleteDatabase(NAME)
    }

    @Test
    fun slowest_median_search_is_within_limit() = runBlocking {
        val items = FakeCatalog.items(ITEMS).toList()
        val averageLength = items.sumOf { it.name.length }.toDouble() / items.size
        assertTrue("average name length $averageLength", averageLength in 20.0..30.0)
        assertTrue("no long names", items.any { it.name.length > 100 })
        report("items=$ITEMS averageNameLength=${format(averageLength)}")

        var db = open()
        val insertion = measureTime {
            db.withTransaction {
                val dao = db.catalogDao()
                dao.insertPlaylist(
                    Playlist(FakeCatalog.PLAYLIST_ID, "Demo", PlaylistKind.XTREAM, byteArrayOf(), null, null, null, null, null),
                )
                items.chunked(1_000).forEach { dao.insertItems(it) }
            }
        }
        report("insertion=${format(insertion.ms)} ms")
        // Reopened so that a first run does not reuse the connection that inserted the rows.
        db.close()
        db = open()

        try {
            val medians = QUERIES.map { query ->
                var found = 0
                val times = List(RUNS) {
                    measureTime {
                        found = db.catalogDao().search(FakeCatalog.PLAYLIST_ID, ItemType.LIVE, query).size
                    }
                }
                assertEquals("results for $query", if (query == "zzzqqq") 0 else 200, found)
                val median = times.sorted().let { (it[RUNS / 2 - 1] + it[RUNS / 2]) / 2 }
                report("query=\"$query\" results=$found first=${format(times.first().ms)} ms median=${format(median.ms)} ms")
                median.ms
            }
            val slowest = medians.max()
            report(
                "slowestMedian=${format(slowest)} ms limit=$LIMIT_MS ms " +
                    "withinPhoneLimitOf${PHONE_LIMIT_MS.toInt()}ms=${slowest < PHONE_LIMIT_MS}",
            )
            assertTrue("slowest median $slowest ms", slowest < LIMIT_MS)
        } finally {
            db.close()
        }
    }

    private val Duration.ms get() = toDouble(DurationUnit.MILLISECONDS)

    private fun format(value: Double) = String.format(Locale.ROOT, "%.1f", value)

    private fun report(line: String) {
        Log.i("SearchBenchmark", line)
        InstrumentationRegistry.getInstrumentation()
            .sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
    }
}
