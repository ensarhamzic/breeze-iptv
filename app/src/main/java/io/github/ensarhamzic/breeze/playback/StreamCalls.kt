package io.github.ensarhamzic.breeze.playback

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody

private const val SNIFFED = 64L
private const val PLAYLIST_START = "#EXTM3U"
private val firstByte = Regex("""bytes=(\d+)-""")

/**
 * The settings for streams. A server that stops sending is noticed by [PlayerController] first; the
 * read limit is for when nothing plays.
 */
internal fun OkHttpClient.forStreams(): OkHttpClient = newBuilder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS)
    .followRedirects(true)
    .followSslRedirects(true)
    // Apart from the others, so that everything in it can be closed with the stream.
    .connectionPool(ConnectionPool(1, 30, TimeUnit.SECONDS))
    .build()

/** The server sent the whole stream when it was asked for a later part. */
internal class RangeIgnoredException : IOException("Range ignored")

/**
 * All requests of one opening of a stream, so that they can be ended together. Media3 alone would wait
 * for a silent server before it closes the connection.
 *
 * The login in front of the host in [address] is sent only to that server, over http or https.
 *
 * With [inParts] every request asks for a part, the first one for all of it. That shows at once whether
 * the server can begin anywhere else than at the start. One that can't would send a whole movie again for
 * every jump, so then the request fails with [RangeIgnoredException].
 *
 * With [hidesLength] the answers do not say how long they are. Then nobody looks for the length of a movie
 * at the end of its file.
 */
internal class StreamCalls(
    http: OkHttpClient,
    address: String,
    private val inParts: Boolean = false,
    private val hidesLength: Boolean = false,
) : Call.Factory {
    private val server: HttpUrl? = address.toHttpUrlOrNull()
    private val login: String? = server?.takeIf { it.username.isNotEmpty() || it.password.isNotEmpty() }
        ?.let { Credentials.basic(it.username, it.password, Charsets.UTF_8) }

    private val calls = HashSet<Call>()
    private var closed = false
    private var sniffed = false

    /** Whether the first answer began like a playlist. */
    @Volatile var sawPlaylist = false
        private set

    /** The server sends everything, whatever part it is asked for. */
    @Volatile var ignoresRange = false
        private set

    /** A part behind the end was asked for, so something is missing there. */
    @Volatile var askedPastEnd = false
        private set

    /** How long the whole is, once an answer has said so. */
    @Volatile private var length: Long? = null

    val active: Int get() = synchronized(calls) { calls.size }

    private val http = http.newBuilder()
        .addInterceptor(Interceptor(::answer))
        // Sees every request of a chain of redirects, unlike the one above. OkHttp drops the login
        // already when http changes to https.
        .addNetworkInterceptor(Interceptor { chain -> chain.proceed(withLogin(chain.request())) })
        .eventListener(object : EventListener() {
            override fun callEnd(call: Call) = forget(call)

            override fun callFailed(call: Call, ioe: IOException) = forget(call)
        })
        .build()

    override fun newCall(request: Request): Call {
        val call = http.newCall(request)
        synchronized(calls) {
            if (closed) call.cancel() else calls += call
        }
        return call
    }

    /** Closes every connection at once. What is being read fails. */
    fun close() {
        val open = synchronized(calls) {
            closed = true
            calls.toList()
        }
        open.forEach { it.cancel() }
        // Those that wait to be used again. Closing a secure one writes to the network.
        http.dispatcher.executorService.execute { http.connectionPool.evictAll() }
    }

    private fun forget(call: Call) {
        synchronized(calls) { calls -= call }
    }

    private fun withLogin(request: Request): Request {
        val url = request.url
        // The port always changes together with the scheme.
        val isSameServer = server != null && url.host == server.host &&
            (url.port == server.port || url.scheme != server.scheme)
        return if (login != null && isSameServer) request.newBuilder().header("Authorization", login).build() else request
    }

    private fun answer(chain: Interceptor.Chain): Response {
        val asked = chain.request()
        val from = asked.header("Range")
        val request = if (inParts && from == null) asked.newBuilder().header("Range", "bytes=0-").build() else asked
        val response = chain.proceed(request)
        if (inParts && response.code == 200) {
            ignoresRange = true
            if (from != null && !from.startsWith("bytes=0-")) {
                response.close()
                throw RangeIgnoredException()
            }
        }
        if (inParts) {
            val place = from?.let { firstByte.find(it) }?.groupValues?.get(1)?.toLongOrNull() ?: 0
            if (response.code == 416 || length?.let { place >= it } == true) askedPastEnd = true
            if (response.code == 206) length = response.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: length
        }
        if (response.isSuccessful && !sniffed) {
            sniffed = true
            val start = response.peekBody(SNIFFED).string()
            sawPlaylist = start.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith(PLAYLIST_START)
        }
        if (!hidesLength) return response
        return response.newBuilder().body(response.body.source().asResponseBody(response.body.contentType())).build()
    }
}
