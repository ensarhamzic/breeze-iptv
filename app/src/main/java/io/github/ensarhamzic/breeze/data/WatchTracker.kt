package io.github.ensarhamzic.breeze.data

import android.database.SQLException
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.LastWatch
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.playback.Playable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Who stops this early has not really begun. */
private const val BEGUN_MS = 60_000L

/** Goes on a little before the place, to find the way back in. */
private const val BACK_MS = 5_000L

private const val FINISHED_PERCENT = 95

/** How many are offered to be continued. */
private const val MAX_STARTED = 10

/** The rest is only the credits. */
val Watch.isFinished: Boolean get() = isFinished(positionMs, durationMs)

/** Where to go on, or 0 for the beginning. */
val Watch.resumeMs: Long get() = if (canResume(positionMs, durationMs)) positionMs - BACK_MS else 0

/** The one rule for it, here and in the player. */
internal fun isFinished(positionMs: Long, durationMs: Long) = durationMs > 0 && positionMs >= durationMs * FINISHED_PERCENT / 100

private fun canResume(positionMs: Long, durationMs: Long) =
    positionMs >= BEGUN_MS && durationMs > 0 && !isFinished(positionMs, durationMs)

/** A movie or series to go on with. */
data class Started(
    val item: Item,
    /** Of a series, the one to play. */
    val episode: Episode?,
    /** These two are null if nothing of it was seen yet, which is so for the next episode. */
    val leftMs: Long?,
    val progress: Float?,
)

/**
 * Remembers how far movies and episodes were watched. The length is stored as 0 where that is of no use,
 * because the stream has none or can't start anywhere but at its beginning.
 *
 * [scope] has to outlive the screens, so that the last place is still written when they are gone.
 */
class WatchTracker(
    private val library: LibraryDao,
    private val catalog: CatalogDao,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** One after another, in the order they came. */
    private val writing = Mutex()

    /**
     * Returns at once. [isOver] says that the stream came to its end. That only counts if nothing says how
     * long it is: far before a known length it was cut off.
     */
    fun record(item: Playable, positionMs: Long, durationMs: Long?, canSeek: Boolean, isOver: Boolean = false) {
        val length = durationMs ?: 0
        val watch = when {
            isFinished(positionMs, length) || (isOver && length <= 0) -> maxOf(positionMs, length, 1).let { it to it }
            positionMs < BEGUN_MS -> return
            else -> positionMs to if (canSeek) length else 0
        }.let { (position, length) -> Watch(item.playlistId, item.type, item.key, item.episodeKey, position, length, clock()) }
        // Begins here and not on another thread, or two of them could change places.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            writing.withLock {
                try {
                    library.recordWatch(watch)
                } catch (e: SQLException) {
                    // The storage is full, or the playlist was just removed.
                }
            }
        }
    }

    /** In milliseconds. 0 if it was not begun or is finished. */
    suspend fun resumeAt(item: Playable): Long =
        writing.withLock { library.watch(item.playlistId, item.type, item.key, item.episodeKey) }?.resumeMs ?: 0

    /** What was started and not finished, the newest first. A series goes on with its next episode. */
    fun continueWatching(playlistId: Long, type: ItemType): Flow<List<Started>> =
        library.db.invalidationTracker.createFlow("Watch", "Item", "Episode")
            .map { started(playlistId, type) }
            .distinctUntilChanged()

    private suspend fun started(playlistId: Long, type: ItemType): List<Started> {
        val found = ArrayList<Started>()
        for (last in library.lastWatches(playlistId, type)) {
            if (found.size == MAX_STARTED) break
            (if (type == ItemType.SERIES) startedSeries(last) else startedMovie(last))?.let(found::add)
        }
        return found
    }

    private fun startedMovie(last: LastWatch): Started? =
        if (canResume(last.positionMs, last.durationMs)) started(last.item, null, last.positionMs, last.durationMs) else null

    private suspend fun startedSeries(last: LastWatch): Started? {
        val (playlistId, _, key) = last.item
        val episodes = catalog.episodes(playlistId, key).first()
        if (!isFinished(last.positionMs, last.durationMs)) {
            val episode = episodes.firstOrNull { it.key == last.episodeKey }
            return started(last.item, episode, last.positionMs, last.durationMs)
        }
        val next = episodeAfter(episodes, last.episodeKey) ?: return null
        val watch = library.watch(playlistId, ItemType.SERIES, key, next.key)
        return started(last.item, next, watch?.positionMs ?: 0, watch?.durationMs ?: 0)
    }

    private fun started(item: Item, episode: Episode?, positionMs: Long, durationMs: Long): Started =
        if (canResume(positionMs, durationMs)) {
            Started(item, episode, durationMs - positionMs, positionMs.toFloat() / durationMs)
        } else {
            Started(item, episode, null, null)
        }
}
