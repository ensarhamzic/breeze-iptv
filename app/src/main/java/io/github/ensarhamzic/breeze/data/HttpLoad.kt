package io.github.ensarhamzic.breeze.data

import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import okio.ByteString.Companion.decodeHex
import okio.ForwardingSource
import okio.buffer

/** The settings for downloading lists, on the same connections as [this]. */
internal fun OkHttpClient.forLoading(readTimeout: Duration): OkHttpClient = newBuilder()
    .connectTimeout(15.seconds.toJavaDuration())
    .readTimeout(readTimeout.toJavaDuration())
    .followRedirects(true)
    .followSslRedirects(true)
    .build()

/**
 * Asks for [address] with the login it carries in front of the host, if any. Throws [LoadException]
 * if it is not an address.
 */
internal fun loadingRequest(address: String): Request {
    val url = address.toHttpUrlOrNull() ?: throw LoadException(LoadError.UNREACHABLE)
    val request = Request.Builder().url(url)
    // OkHttp leaves the login in an address unused. It drops the header by itself when a redirect
    // leads to another server.
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
        request.header("Authorization", Credentials.basic(url.username, url.password, Charsets.UTF_8))
    }
    return request.build()
}

/**
 * Downloads [request] and hands the body to [parse] while it arrives. Throws [LoadException] when
 * it cannot load, and passes on cancellation and whatever [thrownByCaller] returns. The transfer
 * stops as soon as [parse] returns, throws or is cancelled.
 *
 * [formatError] names the reason for an exception that says the content is wrong; [ended] tells it
 * whether the body had been read to its end.
 *
 * [onRead] is called with each piece as it arrives: the buffer it is in, at the end of what has not
 * been parsed yet, and its size. It can throw a [LoadException] to stop.
 */
internal suspend fun <T> OkHttpClient.load(
    request: Request,
    badLoginCodes: Set<Int>,
    thrownByCaller: () -> Throwable?,
    formatError: (e: Exception, ended: Boolean) -> LoadError?,
    onRead: (buffer: Buffer, added: Long) -> Unit = { _, _ -> },
    parse: suspend (BufferedSource) -> T,
): T {
    val call = newCall(request)

    // The result is carried out of withContext, which could otherwise hand on a copy of an
    // exception instead of the one that was thrown.
    return withContext(Dispatchers.IO) {
        // Reading blocks its thread, so only closing the connection ends it early.
        val canceller = launch(Dispatchers.Unconfined) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            runCatching {
                val response = try {
                    call.execute()
                } catch (e: IOException) {
                    ensureActive()
                    throw LoadException(LoadError.UNREACHABLE)
                }
                response.use {
                    if (!it.isSuccessful) {
                        throw LoadException(
                            if (it.code in badLoginCodes) LoadError.BAD_LOGIN
                            else LoadError.UNREACHABLE,
                        )
                    }
                    try {
                        read(it.body.source(), thrownByCaller, formatError, onRead, parse)
                    } finally {
                        // Before the body is closed, which would first try to read the rest.
                        call.cancel()
                    }
                }
            }
        } finally {
            canceller.cancel()
        }
    }.getOrThrow()
}

private suspend fun <T> read(
    body: BufferedSource,
    thrownByCaller: () -> Throwable?,
    formatError: (Exception, Boolean) -> LoadError?,
    onRead: (Buffer, Long) -> Unit,
    parse: suspend (BufferedSource) -> T,
): T {
    var ended = false
    val source = object : ForwardingSource(body) {
        override fun read(sink: Buffer, byteCount: Long): Long =
            super.read(sink, byteCount).also { if (it == -1L) ended = true else onRead(sink, it) }
    }.buffer()
    try {
        return parse(source)
    } catch (e: Exception) {
        if (e === thrownByCaller() || e is CancellationException) throw e
        currentCoroutineContext().ensureActive()
        if (e is LoadException) throw e
        val error = formatError(e, ended)
            ?: if (e is IOException) LoadError.INTERRUPTED else throw e
        throw LoadException(error)
    }
}

private val byteOrderMark = "efbbbf".decodeHex()

internal fun skipToContent(source: BufferedSource) {
    if (source.rangeEquals(0, byteOrderMark)) source.skip(byteOrderMark.size.toLong())
    skipWhitespace(source)
}

internal fun skipWhitespace(source: BufferedSource) {
    while (source.request(1) && source.buffer[0].toInt().toChar().isWhitespace()) source.skip(1)
}
