package io.github.ensarhamzic.breeze.data.m3u

import io.github.ensarhamzic.breeze.data.Downloads
import io.github.ensarhamzic.breeze.data.forLoading
import io.github.ensarhamzic.breeze.data.load
import io.github.ensarhamzic.breeze.data.loadingRequest
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import okio.ForwardingSource
import okio.Source
import okio.buffer

private const val CHECK_LIMIT = 1024L * 1024

/** Throws [NotAPlaylistException] when more than [left] bytes are asked for. */
private class AtMost(private var left: Long, source: Source) : ForwardingSource(source) {
    override fun read(sink: Buffer, byteCount: Long): Long {
        if (left == 0L) throw NotAPlaylistException()
        return super.read(sink, minOf(byteCount, left)).also { if (it > 0) left -= it }
    }
}

/**
 * Downloads M3U lists. Both calls throw [LoadException] when they cannot load, and pass on
 * cancellation.
 */
class M3uClient(http: OkHttpClient, readTimeout: Duration = 60.seconds) {
    private val http = http.forLoading(readTimeout)

    /**
     * Reads only up to the first media entry, which a usable list must have within its first
     * [CHECK_LIMIT] bytes.
     */
    suspend fun check(url: String) {
        http.load(
            loadingRequest(url),
            badLoginCodes,
            thrownByCaller = { null },
            formatError = { e, _ -> LoadError.NOT_A_PLAYLIST.takeIf { e is NotAPlaylistException || e is CutOffException } },
        ) { source ->
            if (parseM3u(AtMost(CHECK_LIMIT, source).buffer()).none { it is M3uEntry.Media }) {
                throw LoadException(LoadError.NOT_A_PLAYLIST)
            }
        }
    }

    /**
     * Hands over the entries one at a time once all of the list is in a file called [name], so it is never in
     * memory. [onArriving] gets about how many entries each piece of the download has. [onEntry] runs on
     * an IO thread, and what it throws is passed on.
     */
    suspend fun read(
        url: String,
        downloads: Downloads,
        name: String,
        onArriving: (Int) -> Unit = {},
        onEntry: suspend (M3uEntry) -> Unit,
    ) = downloads.load(
        http, loadingRequest(url), name, badLoginCodes,
        checkBeginning = ::skipToContent,
        onPiece = { onArriving(countEntries(it)) },
    ) { source ->
        val entries = parseM3u(source).iterator()
        while (hasNext(entries)) {
            currentCoroutineContext().ensureActive()
            onEntry(entries.next())
        }
    }

    private fun hasNext(entries: Iterator<M3uEntry>): Boolean = try {
        entries.hasNext()
    } catch (e: NotAPlaylistException) {
        throw LoadException(LoadError.NOT_A_PLAYLIST)
    } catch (e: IOException) {
        throw LoadException(LoadError.INTERRUPTED)
    }
}

/** Some servers answer a wrong password with 512. */
private val badLoginCodes = setOf(401, 403, 512)

private val infoStart = INFO.encodeUtf8()

/** Without those that go across the border of two pieces, which is good enough to show that it moves. */
private fun countEntries(piece: Buffer): Int =
    generateSequence(piece.indexOf(infoStart)) { piece.indexOf(infoStart, it + 1) }.takeWhile { it >= 0 }.count()
