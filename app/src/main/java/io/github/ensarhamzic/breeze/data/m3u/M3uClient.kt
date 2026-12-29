package io.github.ensarhamzic.breeze.data.m3u

import io.github.ensarhamzic.breeze.data.forLoading
import io.github.ensarhamzic.breeze.data.load
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource

/**
 * Downloads M3U lists. Both calls throw [LoadException] when they cannot load, and pass on
 * cancellation.
 */
class M3uClient(http: OkHttpClient, readTimeout: Duration = 60.seconds) {
    private val http = http.forLoading(readTimeout)

    /** Reads only up to the first media entry, which a usable list must have. */
    suspend fun check(url: String) {
        download(url, thrownByCaller = { null }) { source ->
            if (parseM3u(source).none { it is M3uEntry.Media }) {
                throw LoadException(LoadError.NOT_A_PLAYLIST)
            }
        }
    }

    /**
     * Hands over the entries while the response is still arriving, so the whole list is never in
     * memory. [onEntry] runs on an IO thread, and what it throws is passed on.
     */
    suspend fun read(url: String, onEntry: suspend (M3uEntry) -> Unit) {
        // Kept apart so that a failure of the caller is not taken for one of the download.
        var fromCaller: Throwable? = null
        download(url, thrownByCaller = { fromCaller }) { source ->
            for (entry in parseM3u(source)) {
                currentCoroutineContext().ensureActive()
                try {
                    onEntry(entry)
                } catch (e: Throwable) {
                    fromCaller = e
                    throw e
                }
            }
        }
    }

    private suspend fun download(
        url: String,
        thrownByCaller: () -> Throwable?,
        parse: suspend (BufferedSource) -> Unit,
    ) {
        val address = url.toHttpUrlOrNull() ?: throw LoadException(LoadError.UNREACHABLE)
        val request = Request.Builder().url(address)
        // OkHttp leaves the login in an address unused. It drops the header by itself when a
        // redirect leads to another server.
        if (address.username.isNotEmpty() || address.password.isNotEmpty()) {
            val login = Credentials.basic(address.username, address.password, Charsets.UTF_8)
            request.header("Authorization", login)
        }
        http.load(
            request.build(),
            // Some servers answer a wrong password with 512.
            badLoginCodes = setOf(401, 403, 512),
            thrownByCaller = thrownByCaller,
            formatError = { e, _ -> LoadError.NOT_A_PLAYLIST.takeIf { e is NotAPlaylistException } },
            parse = parse,
        )
    }
}
