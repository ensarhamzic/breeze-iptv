package io.github.ensarhamzic.breeze.data

import androidx.room.Room
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.ItemType.MOVIE
import io.github.ensarhamzic.breeze.data.db.ItemType.SERIES
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.db.recentKeys
import io.github.ensarhamzic.breeze.playback.Playable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private const val ID = 7L
private const val SECOND = 1_000L

@RunWith(RobolectricTestRunner::class)
class WatchTrackerTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), BreezeDb::class.java).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var now = 0L
    private val tracker = WatchTracker(db.libraryDao(), db.catalogDao(), scope) { ++now }

    @Before fun open(): Unit = runBlocking {
        db.catalogDao().insertPlaylist(Playlist(ID, "Home", PlaylistKind.XTREAM, byteArrayOf(1), null, null, null, null, null))
        db.catalogDao().insertItems(
            listOf("a", "b", "c").mapIndexed { i, key -> item(MOVIE, key, i) } + listOf(item(SERIES, "s", 0), item(SERIES, "t", 1)),
        )
        db.catalogDao().insertEpisodes(
            listOf(episode("s", 1, 1), episode("s", 1, 2), episode("s", 2, 1), episode("t", 1, 1), episode("t", 0, 1)),
        )
    }

    @After fun close() {
        scope.cancel()
        db.close()
    }

    private fun item(type: ItemType, key: String, position: Int) =
        Item(ID, type, key, key, key, null, "", position, null, null, null)

    private fun episode(series: String, season: Int, number: Int) =
        Episode(ID, series, "$series$season$number", season, number, "Episode", null, null)

    private fun movie(key: String) = Playable(ID, MOVIE, key, title = key, url = "http://example.test:8080/$key")

    private fun episode(series: String, key: String) = Playable(ID, SERIES, series, key, "Episode", "http://example.test:8080/$key")

    private fun stop(item: Playable, seconds: Long, of: Long? = 6_000, canSeek: Boolean = true) =
        tracker.record(item, seconds * SECOND, of?.times(SECOND), canSeek)

    private fun resumeAt(item: Playable) = runBlocking { tracker.resumeAt(item) } / SECOND

    /** Asks for the place first, because that waits for what is being written. */
    private fun started(type: ItemType): List<Started> = runBlocking {
        tracker.resumeAt(movie("a"))
        tracker.continueWatching(ID, type).first()
    }

    private fun continued(type: ItemType = MOVIE) = started(type).map { it.item.key }

    @Test fun resumes_five_seconds_earlier() {
        stop(movie("a"), 600)

        assertEquals(595, resumeAt(movie("a")))
        assertEquals(0, resumeAt(movie("b")))
        val started = started(MOVIE).single()
        assertEquals(5_400 * SECOND, started.leftMs)
        assertEquals(0.1f, started.progress!!, 0.001f)
    }

    @Test fun ignores_first_minute() {
        stop(movie("a"), 40)
        assertEquals(0, resumeAt(movie("a")))
        assertEquals(emptyList<String>(), continued())

        // A short look at the beginning does not cost the place either.
        stop(movie("b"), 600)
        stop(movie("b"), 40)
        assertEquals(595, resumeAt(movie("b")))
    }

    @Test fun finished_after_95_percent() {
        stop(movie("a"), 5_699)
        stop(movie("b"), 5_700)

        assertEquals(5_694, resumeAt(movie("a")))
        assertEquals(0, resumeAt(movie("b")))
        assertEquals(listOf("a"), continued())
    }

    @Test fun the_end_of_a_stream_without_a_length_finishes_it() {
        tracker.record(episode("s", "s11"), 0, null, canSeek = false, isOver = true)

        assertEquals("s12", started(SERIES).single().episode?.key)
    }

    @Test fun an_end_far_before_the_known_length_does_not_finish_it() {
        tracker.record(movie("a"), 600 * SECOND, 6_000 * SECOND, canSeek = true, isOver = true)
        tracker.record(movie("b"), 5_700 * SECOND, 6_000 * SECOND, canSeek = true, isOver = true)

        assertEquals(595, resumeAt(movie("a")))
        assertEquals(listOf("a"), continued())
    }

    @Test fun an_episode_of_two_series_belongs_to_both() {
        fun shared(series: String) = Episode(ID, series, "both", 3, 1, "Shared in $series", null, null)
        runBlocking {
            for (series in listOf("s", "t")) {
                val own = db.catalogDao().episodes(ID, series).first()
                db.catalogDao().replaceEpisodes(ID, byteArrayOf(1), series, own + shared(series))
            }
        }
        for (series in listOf("s", "t")) {
            assertEquals("Shared in $series", runBlocking { db.catalogDao().episodes(ID, series).first() }.single { it.key == "both" }.name)
        }

        stop(episode("s", "both"), 600)
        assertEquals(listOf("s" to "Shared in s"), started(SERIES).map { it.item.key to it.episode?.name })
        assertEquals("Seen only as part of the other one", 0, resumeAt(episode("t", "both")))

        stop(episode("t", "t11"), 5_900)
        assertEquals(listOf("t" to "both", "s" to "both"), started(SERIES).map { it.item.key to it.episode?.key })
        assertEquals("Nothing of it was seen there", null, started(SERIES).first().progress)
        assertEquals(595, resumeAt(episode("s", "both")))
    }

    @Test fun a_stream_that_cannot_seek_starts_over() {
        stop(movie("a"), 600, canSeek = false)
        stop(movie("b"), 600, of = null)

        assertEquals(0, resumeAt(movie("a")))
        assertEquals(emptyList<String>(), continued())
    }

    @Test fun the_newest_comes_first_and_can_be_removed_and_put_back() {
        for (key in listOf("a", "b", "c", "a")) stop(movie(key), 600)
        assertEquals(listOf("a", "c", "b"), continued())

        val removed = runBlocking { db.libraryDao().removeFromContinue(ID, MOVIE, "c") }
        assertEquals(listOf("a", "b"), continued())
        assertEquals("Its place is still known", 595, resumeAt(movie("c")))
        assertEquals("It is still recent", 3, runBlocking { db.libraryDao().recentKeys(ID, MOVIE) }.size)

        runBlocking { db.libraryDao().restoreContinue(removed) }
        assertEquals(listOf("a", "c", "b"), continued())
        runBlocking { db.libraryDao().removeFromContinue(ID, MOVIE, "b") }
        stop(movie("b"), 700)
        assertEquals("Watched again", listOf("b", "a", "c"), continued())
    }

    @Test fun series_continues_with_next_episode() {
        stop(episode("s", "s11"), 600)
        assertEquals("s11" to 5_400 * SECOND, started(SERIES).single().let { it.episode?.key to it.leftMs })

        stop(episode("s", "s11"), 5_900)
        assertEquals("s12", started(SERIES).single().episode?.key)
        assertNull("Nothing of that one was seen", started(SERIES).single().progress)

        stop(episode("s", "s12"), 5_900)
        assertEquals("Over the end of a season", "s21", started(SERIES).single().episode?.key)
        stop(episode("s", "s21"), 5_900)
        assertEquals("Everything was seen", emptyList<String>(), continued(SERIES))
    }

    @Test fun the_next_episode_can_be_one_that_was_started_before() {
        stop(episode("s", "s12"), 600)
        stop(episode("s", "s11"), 5_900)

        val next = started(SERIES).single()
        assertEquals("s12", next.episode?.key)
        assertEquals(0.1f, next.progress!!, 0.001f)
    }

    @Test fun a_removed_series_stays_away_until_it_is_watched() {
        stop(episode("s", "s11"), 600)
        stop(episode("t", "t11"), 600)
        runBlocking { db.libraryDao().removeFromContinue(ID, SERIES, "s") }
        assertEquals(listOf("t"), continued(SERIES))
        assertEquals(595, resumeAt(episode("s", "s11")))

        stop(episode("s", "s12"), 600)
        assertEquals(listOf("s", "t"), continued(SERIES))
    }
}
