package io.github.ensarhamzic.breeze.data.refresh

import android.database.SQLException
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// What importing a list and importing a guide have in common.

/** How many rows are written in one transaction. */
internal const val BATCH = 1_000

/** The playlist has a new source or is gone, so nothing more may be written about the old one. */
internal class SourceChangedException : Exception()

/** Throws [SourceChangedException] unless [secret] is still what is stored. */
internal suspend fun CatalogDao.checkSource(playlistId: Long, secret: ByteArray) {
    if (!hasSecret(playlistId, secret)) throw SourceChangedException()
}

/**
 * Runs [load] and writes the batches it sends at the same time, which takes a third less time than
 * taking turns. Returns once everything is written; if either side fails, both stop.
 */
internal suspend fun <T> writeWhileLoading(
    write: suspend (T) -> Unit,
    load: suspend (SendChannel<T>) -> Unit,
) {
    coroutineScope {
        val batches = Channel<T>(capacity = 1)
        launch { for (batch in batches) write(batch) }
        load(batches)
        batches.close()
    }
}

/** Removes, once, what an app that was killed during an import left behind. */
internal class Leftovers(private val clear: suspend () -> Unit) {
    private val firstUse = Mutex()
    private var cleared = false

    suspend fun clearOnce() = firstUse.withLock {
        if (cleared) return@withLock
        clear()
        cleared = true
    }
}

/** For cleaning up after an import. If it fails, the next import starts by clearing again. */
internal suspend fun clearIfPossible(clear: suspend () -> Unit) {
    try {
        clear()
    } catch (e: SQLException) {
        // The disk can be full.
    }
}
