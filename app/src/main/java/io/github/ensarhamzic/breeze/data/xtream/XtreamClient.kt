package io.github.ensarhamzic.breeze.data.xtream

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import com.squareup.moshi.JsonReader
import io.github.ensarhamzic.breeze.data.db.ItemType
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
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import okio.ByteString.Companion.decodeHex
import okio.ForwardingSource
import okio.blackholeSink
import okio.buffer

private val scheme = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://""")
private val scripts = setOf("player_api.php", "get.php")

/**
 * The base address of the server in what the user typed or pasted. Throws [LoadException] with
 * [LoadError.UNREACHABLE] if it is not a web address.
 */
fun normalizeServer(input: String): String = serverUrl(input).toString().trimEnd('/')

private fun serverUrl(input: String): HttpUrl {
    val trimmed = input.trim()
    val url = (if (scheme.containsMatchIn(trimmed)) trimmed else "http://$trimmed").toHttpUrlOrNull()
        ?: throw LoadException(LoadError.UNREACHABLE)
    val path = url.pathSegments.toMutableList()
    fun dropEmptyEnd() {
        while (path.lastOrNull() == "") path.removeAt(path.lastIndex)
    }
    dropEmptyEnd()
    if (path.lastOrNull()?.lowercase() in scripts) path.removeAt(path.lastIndex)
    dropEmptyEnd()
    val builder = url.newBuilder().query(null).fragment(null).encodedPath("/")
    path.forEach(builder::addPathSegment)
    return builder.build()
}

/**
 * The Xtream `player_api.php` calls. Every call throws [LoadException] when it cannot load, and
 * passes on cancellation and what `onItem` throws.
 */
class XtreamClient(
    http: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
    readTimeout: Duration = 60.seconds,
) {
    private val http = http.newBuilder()
        .connectTimeout(15.seconds.toJavaDuration())
        .readTimeout(readTimeout.toJavaDuration())
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun account(login: XtreamLogin): Account =
        // Some servers answer a wrong password with 512.
        call(login, action = null, badLoginCodes = setOf(401, 403, 512)) { readAccount(it) }

    suspend fun categories(login: XtreamLogin, type: ItemType): List<XtreamCategory> {
        val action = when (type) {
            ItemType.LIVE -> "get_live_categories"
            ItemType.MOVIE -> "get_vod_categories"
            ItemType.SERIES -> "get_series_categories"
        }
        return call(login, action) { json ->
            buildList {
                json.forEachElement { _ ->
                    val fields = json.scalarFields() ?: return@forEachElement
                    val key = fields["category_id"] ?: return@forEachElement
                    add(XtreamCategory(key, fields["category_name"].orEmpty()))
                }
            }
        }
    }

    /**
     * Hands over the items in the server's order while the response is still arriving, so the whole
     * list is never in memory. [onItem] runs on [Dispatchers.IO].
     */
    suspend fun items(login: XtreamLogin, type: ItemType, onItem: suspend (XtreamItem) -> Unit) {
        val action = when (type) {
            ItemType.LIVE -> "get_live_streams"
            ItemType.MOVIE -> "get_vod_streams"
            ItemType.SERIES -> "get_series"
        }
        val id = if (type == ItemType.SERIES) "series_id" else "stream_id"
        // Kept apart so that a failure of the caller is not taken for one of the download.
        var fromCaller: Throwable? = null
        call(login, action, thrownByCaller = { fromCaller }) { json ->
            json.forEachElement { _ ->
                currentCoroutineContext().ensureActive()
                val fields = json.scalarFields() ?: return@forEachElement
                val item = XtreamItem(
                    key = fields[id] ?: return@forEachElement,
                    name = fields["name"].orEmpty(),
                    logo = fields["stream_icon"] ?: fields["cover"],
                    categoryKey = fields["category_id"],
                    epgId = fields["epg_channel_id"],
                    ext = fields["container_extension"],
                )
                try {
                    onItem(item)
                } catch (e: Throwable) {
                    fromCaller = e
                    throw e
                }
            }
        }
    }

    suspend fun movie(login: XtreamLogin, key: String): MovieInfo =
        call(login, "get_vod_info", "vod_id" to key) { readMovie(it) }

    suspend fun series(login: XtreamLogin, key: String): SeriesInfo =
        call(login, "get_series_info", "series_id" to key) { readSeries(it) }

    private suspend fun <T> call(
        login: XtreamLogin,
        action: String?,
        parameter: Pair<String, String>? = null,
        badLoginCodes: Set<Int> = setOf(401, 403),
        thrownByCaller: () -> Throwable? = { null },
        parse: suspend (JsonReader) -> T,
    ): T {
        val url = serverUrl(login.server).newBuilder()
            .addPathSegment("player_api.php")
            .addQueryParameter("username", login.username)
            .addQueryParameter("password", login.password)
        action?.let { url.addQueryParameter("action", it) }
        parameter?.let { url.addQueryParameter(it.first, it.second) }
        val call = http.newCall(Request.Builder().url(url.build()).build())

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
                        read(it.body.source(), thrownByCaller, parse)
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
        parse: suspend (JsonReader) -> T,
    ): T {
        var ended = false
        val source = object : ForwardingSource(body) {
            override fun read(sink: Buffer, byteCount: Long): Long =
                super.read(sink, byteCount).also { if (it == -1L) ended = true }
        }.buffer()
        try {
            skipToJson(source)
            val result = parse(JsonReader.of(source))
            // A response shorter than announced only shows when read to its end.
            source.readAll(blackholeSink())
            return result
        } catch (e: Exception) {
            if (e === thrownByCaller() || e is CancellationException) throw e
            currentCoroutineContext().ensureActive()
            throw when (e) {
                is LoadException -> e
                // Also how an unfinished string or literal at the end of the body shows.
                is JsonEncodingException ->
                    LoadException(if (ended) LoadError.INTERRUPTED else LoadError.NOT_A_PLAYLIST)
                is IOException -> LoadException(LoadError.INTERRUPTED)
                is JsonDataException -> LoadException(LoadError.NOT_A_PLAYLIST)
                else -> e
            }
        }
    }

    private suspend fun readAccount(json: JsonReader): Account {
        var user: Map<String, String?>? = null
        var formats = emptyList<String>()
        json.forEachField { name ->
            if (name != "user_info" || json.peek() != JsonReader.Token.BEGIN_OBJECT) {
                json.skipValue()
                return@forEachField
            }
            val fields = HashMap<String, String?>()
            json.forEachField { field ->
                if (field == "allowed_output_formats" && json.peek() == JsonReader.Token.BEGIN_ARRAY) {
                    formats = buildList { json.forEachElement { _ -> json.scalar()?.let(::add) } }
                } else {
                    fields[field] = json.scalar()
                }
            }
            user = fields
        }
        val fields = user ?: throw LoadException(LoadError.NOT_A_PLAYLIST)
        val status = fields["status"]?.lowercase()
        if (status == "expired") throw LoadException(LoadError.EXPIRED)
        if (fields["auth"] in setOf("0", "false") || status == "banned" || status == "disabled") {
            throw LoadException(LoadError.BAD_LOGIN)
        }
        val expiresAt = fields["exp_date"]?.toLongOrNull()
            ?.takeIf { it in 1..Long.MAX_VALUE / 1000 }
            ?.times(1000)
        if (expiresAt != null && expiresAt < clock()) throw LoadException(LoadError.EXPIRED)
        return Account(
            expiresAt = expiresAt,
            maxConnections = fields["max_connections"]?.toIntOrNull(),
            liveExt = if ("ts" !in formats && "m3u8" in formats) "m3u8" else "ts",
        )
    }

    private suspend fun readMovie(json: JsonReader): MovieInfo {
        var info = emptyMap<String, String?>()
        var backdrop: String? = null
        json.forEachField { name ->
            if (name != "info" || json.peek() != JsonReader.Token.BEGIN_OBJECT) {
                json.skipValue()
                return@forEachField
            }
            val fields = HashMap<String, String?>()
            json.forEachField { field ->
                if (field == "backdrop_path" && json.peek() == JsonReader.Token.BEGIN_ARRAY) {
                    json.forEachElement { _ ->
                        val path = json.scalar()
                        backdrop = backdrop ?: path
                    }
                } else {
                    fields[field] = json.scalar()
                }
            }
            info = fields
        }
        return MovieInfo(
            plot = info["plot"] ?: info["description"],
            genre = info["genre"],
            year = info["releasedate"]?.let { year.find(it)?.value },
            durationSec = info["duration_secs"]?.toIntOrNull()?.takeIf { it > 0 },
            backdrop = backdrop ?: info["backdrop_path"],
        )
    }

    private suspend fun readSeries(json: JsonReader): SeriesInfo {
        var info = emptyMap<String, String?>()
        val episodes = mutableListOf<XtreamEpisode>()
        json.forEachField { name ->
            when {
                name == "info" -> json.scalarFields()?.let { info = it }
                name == "episodes" && json.peek() != JsonReader.Token.NULL ->
                    // Seasons come as {"1": [...]} or as [[...]].
                    json.forEachElement { season ->
                        json.forEachElement { _ -> readEpisode(json, season)?.let(episodes::add) }
                    }
                else -> json.skipValue()
            }
        }
        return SeriesInfo(info["plot"] ?: info["description"], info["genre"], episodes)
    }

    /** [season] stands in for episodes that do not say which season they are in. */
    private suspend fun readEpisode(json: JsonReader, season: Int): XtreamEpisode? {
        val fields = json.scalarFields() ?: return null
        return XtreamEpisode(
            key = fields["id"] ?: return null,
            season = fields["season"]?.toIntOrNull() ?: season,
            number = fields["episode_num"]?.toIntOrNull() ?: 0,
            name = fields["title"].orEmpty(),
            ext = fields["container_extension"],
        )
    }
}

private val year = Regex("""(?<!\d)(19|20)\d{2}(?!\d)""")
private val byteOrderMark = "efbbbf".decodeHex()

/**
 * Stops at the opening bracket. Anything else is turned down before it is parsed, so that a large
 * page of another kind is never held in memory.
 */
private fun skipToJson(source: BufferedSource) {
    if (source.rangeEquals(0, byteOrderMark)) source.skip(byteOrderMark.size.toLong())
    while (source.request(1)) {
        val next = source.buffer[0].toInt().toChar()
        if (next == '{' || next == '[') return
        if (!next.isWhitespace()) break
        source.skip(1)
    }
    throw LoadException(LoadError.NOT_A_PLAYLIST)
}

/**
 * A text, number or boolean as text. Null for null, blank text and anything else, which is
 * skipped.
 */
private fun JsonReader.scalar(): String? = when (peek()) {
    JsonReader.Token.STRING, JsonReader.Token.NUMBER -> nextString().takeUnless { it.isBlank() }
    JsonReader.Token.BOOLEAN -> nextBoolean().toString()
    else -> {
        skipValue()
        null
    }
}

/** The plain fields of an object, or null for any other value, which is skipped. */
private suspend fun JsonReader.scalarFields(): Map<String, String?>? {
    if (peek() != JsonReader.Token.BEGIN_OBJECT) {
        skipValue()
        return null
    }
    val fields = HashMap<String, String?>()
    forEachField { fields[it] = scalar() }
    return fields
}

/** [action] must consume the value of each field. */
private inline fun JsonReader.forEachField(action: (name: String) -> Unit) {
    beginObject()
    while (hasNext()) action(nextName())
    endObject()
}

/**
 * Goes through a list, which some servers send as an object with numbers for keys. [action] gets
 * the key, or in an array the position counted from 1, and must consume the value.
 */
private inline fun JsonReader.forEachElement(action: (number: Int) -> Unit) {
    if (peek() == JsonReader.Token.BEGIN_OBJECT) {
        forEachField { name ->
            action(name.toIntOrNull() ?: throw JsonDataException("Not a list"))
        }
    } else {
        beginArray()
        var number = 1
        while (hasNext()) action(number++)
        endArray()
    }
}
