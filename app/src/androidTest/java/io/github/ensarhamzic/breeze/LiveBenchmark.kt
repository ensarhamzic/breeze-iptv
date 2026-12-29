package io.github.ensarhamzic.breeze

import android.os.Bundle
import android.util.Log
import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingSource.LoadResult
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Category
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.items
import io.github.ensarhamzic.breeze.data.db.nowNext
import io.github.ensarhamzic.breeze.data.db.openBreezeDb
import java.util.Locale
import kotlin.time.DurationUnit
import kotlin.time.measureTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private const val NAME = "live-benchmark.db"
private const val CHANNELS = 100_000
private const val CATEGORIES = 300
private const val WITH_GUIDE = 5_000
private const val PAGE = 60
private const val RUNS = 15
private const val HOUR = 3_600_000L
private const val NOW = 1_800_000_000_000L
private const val ID = FakeCatalog.PLAYLIST_ID

private const val FIRST_PAGE_MS = 200.0
private const val PAGE_MS = 50.0
private const val COUNTS_MS = 300.0

/** Times what the Live tab reads from a database with 100,000 channels. */
@RunWith(AndroidJUnit4::class)
class LiveBenchmark {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    @After
    fun delete() {
        context.deleteDatabase(NAME)
    }

    private suspend fun fill(db: BreezeDb) = db.withTransaction {
        val dao = db.catalogDao()
        dao.insertPlaylist(Playlist(ID, "Demo", PlaylistKind.XTREAM, byteArrayOf(), null, null, null, null, null))
        FakeCatalog.items(CHANNELS).chunked(1_000).forEach { dao.insertItems(it) }
        dao.insertCategories((0 until CATEGORIES).map { Category(ID, LIVE, "$it", "Category $it", it) })
        for (channel in 0 until WITH_GUIDE) for (hour in -3L until 24L) {
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO Programme (playlistId, epgId, start, stop, title) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any>(ID, "channel$channel.test", NOW + hour * HOUR, NOW + (hour + 1) * HOUR, "Program $hour"),
            )
        }
    }

    private suspend fun BreezeDb.page(shelf: Shelf, at: Int): List<Item> {
        val source = libraryDao().items(ID, LIVE, shelf)
        return (source.load(LoadParams.Refresh(at, PAGE, true)) as LoadResult.Page<Int, Item>).data
    }

    @Test
    fun lists_of_100_000_channels_are_within_the_limits() = runBlocking {
        openBreezeDb(context, NAME).run {
            fill(this)
            close()
        }

        val opening = List(5) {
            var db: BreezeDb? = null
            val time = ms {
                db = openBreezeDb(context, NAME)
                assertEquals(PAGE, db!!.page(Shelf.All, 0).size)
            }
            db!!.close()
            time
        }
        val slowest = LinkedHashMap<String, Double>()
        slowest["open to first $PAGE rows"] = report("open to first $PAGE rows", opening)

        val db = openBreezeDb(context, NAME)
        try {
            val library = db.libraryDao()
            suspend fun pages(what: String) {
                for ((where, at) in listOf("start" to 0, "middle" to CHANNELS / 2, "end" to CHANNELS - 1)) {
                    val name = "all, $where$what"
                    // As when scrolling: the next page of a list whose length is known.
                    val times = List(RUNS) {
                        val source = library.items(ID, LIVE, Shelf.All)
                        val key = at.coerceAtMost(CHANNELS - 2 * PAGE - CHANNELS / CATEGORIES * 20)
                        val first = source.load(LoadParams.Refresh(key, PAGE, true)) as LoadResult.Page
                        ms { assertEquals(PAGE, source.load(LoadParams.Append(first.nextKey!!, PAGE, true)).size()) }
                    }
                    slowest[name] = report(name, times)
                    val jump = "$name, after a jump"
                    slowest[jump] = report(jump, List(RUNS) { ms { assertEquals(PAGE, db.page(Shelf.All, at).size) } })
                }
            }
            val category = "category, first page"
            slowest[category] = report(category, List(RUNS) { ms { assertEquals(PAGE, db.page(Shelf.Of("$it"), 0).size) } })
            pages("")
            val counts = "category counts"
            slowest[counts] = report(counts, List(RUNS) { ms { assertEquals(CHANNELS, library.shelves(ID, LIVE).first().all) } })
            val guide = "nowNext for 12 ids"
            slowest[guide] = report(guide, List(RUNS) { run ->
                val ids = (0 until 12).map { "channel${run * 12 + it}.test" }
                ms { assertEquals(12, db.guideDao().nowNext(ID, ids, NOW).first().values.count { it.now != null }) }
            })
            repeat(20) { library.setHidden(ID, LIVE, "${it * 7}", true) }
            pages(", 20 hidden categories")

            assertTrue("$slowest", slowest.remove("open to first $PAGE rows")!! < FIRST_PAGE_MS)
            assertTrue("$slowest", slowest.remove(category)!! < FIRST_PAGE_MS)
            assertTrue("$slowest", slowest.remove(counts)!! < COUNTS_MS)
            assertTrue("$slowest", slowest.values.all { it < PAGE_MS })
        } finally {
            db.close()
        }
    }

    private fun LoadResult<Int, Item>.size() = (this as LoadResult.Page).data.size

    private suspend fun ms(work: suspend () -> Unit) = measureTime { work() }.toDouble(DurationUnit.MILLISECONDS)

    /** Returns the median. */
    private fun report(what: String, times: List<Double>): Double {
        val median = times.sorted()[times.size / 2]
        val line = "$what: median=${format(median)} ms first=${format(times.first())} max=${format(times.max())} " +
            "raw=${times.joinToString(" ", transform = ::format)}"
        Log.i("LiveBenchmark", line)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
        return median
    }

    private fun format(value: Double) = String.format(Locale.ROOT, "%.1f", value)
}
