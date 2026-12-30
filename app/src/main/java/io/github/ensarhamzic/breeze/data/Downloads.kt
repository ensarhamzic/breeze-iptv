package io.github.ensarhamzic.breeze.data

import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import okio.Sink
import okio.buffer
import okio.sink
import okio.source

/** How much of one file is loaded. The largest guide seen has 74 MB. */
private const val MAX_SIZE = 512L * 1024 * 1024

/** What stays free on the device, because the rest of it needs room too. A list matters more than a guide. */
private const val FREE_FOR_GUIDE = 200L * 1024 * 1024
internal const val FREE_FOR_LIST = 50L * 1024 * 1024

/** How much is read at once, and after how much the free space is looked at again. */
private const val PIECE = 64L * 1024
private const val CHECK_EVERY = 1024L * 1024

/** Enough to tell what something is. */
private const val BEGINNING = 8L * 1024

/**
 * Downloads to a file in [folder] first, as fast as it comes, because some servers end the answer after a few
 * seconds, whatever has arrived. The files can hold logins, so none of them stays.
 *
 * Nothing else may be in [folder]. [minFree] is how much space must stay free, and [maxSize] is how much of one file is loaded.
 */
class Downloads(
    private val folder: File,
    private val minFree: Long = FREE_FOR_GUIDE,
    private val freeSpace: () -> Long = folder::getUsableSpace,
    private val maxSize: Long = MAX_SIZE,
) {
    /** For what an app that was killed left behind. Not while something loads. */
    fun clear() {
        folder.listFiles()?.forEach { it.delete() }
    }

    /**
     * Hands what [request] brings to [read] and deletes it afterwards. [name] is that of the file: it must not
     * hold a login, and only one download at a time can have it. Throws [LoadException] when it cannot load,
     * and passes on cancellation and what [read] throws.
     *
     * [checkBeginning] throws if this is something else, which could be a stream that never ends. [onPiece]
     * gets everything, in pieces, as it arrives. With [takesCut] a download that breaks off or gets too large
     * is read like a complete one.
     */
    suspend fun <T> load(
        http: OkHttpClient,
        request: Request,
        name: String,
        badLoginCodes: Set<Int> = emptySet(),
        takesCut: Boolean = false,
        checkBeginning: (Buffer) -> Unit,
        onPiece: (Buffer) -> Unit = {},
        read: suspend (BufferedSource) -> T,
    ): T {
        val file = File(folder, name)
        try {
            folder.mkdirs()
            if (freeSpace() < minFree) throw LoadException(LoadError.STORAGE)
            http.load(
                request,
                badLoginCodes,
                thrownByCaller = { null },
                // Anything else is from checkBeginning.
                formatError = { e, _ -> LoadError.NOT_A_PLAYLIST.takeIf { e !is IOException } },
            ) { body ->
                try {
                    file.sink().use { save(body, it, checkBeginning, onPiece) }
                } catch (e: IOException) {
                    // Cancelling ends the reading like this too.
                    currentCoroutineContext().ensureActive()
                    if (!takesCut) throw e
                }
            }
            // As in load(), so that what is thrown is not replaced by a copy.
            return withContext(Dispatchers.IO) {
                runCatching { open(file).use { read(it) } }
            }.getOrThrow()
        } finally {
            file.delete()
        }
    }

    private fun open(file: File): BufferedSource = try {
        file.source().buffer()
    } catch (e: IOException) {
        // The system has cleared the cache.
        throw LoadException(LoadError.INTERRUPTED)
    }

    private suspend fun save(body: BufferedSource, file: Sink, checkBeginning: (Buffer) -> Unit, onPiece: (Buffer) -> Unit) {
        val piece = Buffer()
        val beginning = Buffer()
        var size = 0L
        var unchecked = 0L
        while (size < maxSize) {
            currentCoroutineContext().ensureActive()
            val count = body.read(piece, PIECE)
            if (count < 0) return
            if (beginning.size < BEGINNING) {
                piece.copyTo(beginning)
                if (beginning.size >= BEGINNING) checkBeginning(beginning.copy())
            }
            onPiece(piece)
            try {
                file.write(piece, count)
            } catch (e: IOException) {
                throw LoadException(LoadError.STORAGE)
            }
            size += count
            unchecked += count
            if (unchecked >= CHECK_EVERY) {
                unchecked = 0
                if (freeSpace() < minFree) throw LoadException(LoadError.STORAGE)
            }
        }
        throw LoadException(LoadError.INTERRUPTED)
    }
}
