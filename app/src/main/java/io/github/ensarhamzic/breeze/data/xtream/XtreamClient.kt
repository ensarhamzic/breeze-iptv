package io.github.ensarhamzic.breeze.data.xtream

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import com.squareup.moshi.JsonReader
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.forLoading
import io.github.ensarhamzic.breeze.data.load
import io.github.ensarhamzic.breeze.data.pictureAddress
import io.github.ensarhamzic.breeze.data.skipToContent
import io.github.ensarhamzic.breeze.data.skipWhitespace
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.DateTimeException
import java.time.Duration as JavaDuration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import okio.blackholeSink

private val scheme = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://""")
private val scripts = setOf("player_api.php", "get.php")

/**
 * The base address of the server in what the user typed or pasted. Throws [LoadException] with
 * [LoadError.UNREACHABLE] if it is not a web address.
 */
fun normalizeServer(input: String): String = serverUrl(input).toString().trimEnd('/')

/** What the user typed as an address without spaces around it, with http:// if it names no scheme. */
fun withScheme(input: String): String {
    val trimmed = input.trim()
    return if (scheme.containsMatchIn(trimmed)) trimmed else "http://$trimmed"
}

/** The typed or pasted [input] as an address, or null if it is not one. */
fun webAddress(input: String): HttpUrl? = withScheme(input).toHttpUrlOrNull()

/** The server and login in a link to one of the scripts of an Xtream server, or null without them. */
fun loginInLink(input: String): XtreamLogin? {
    val url = webAddress(input) ?: return null
    if (url.pathSegments.last().lowercase() !in scripts) return null
    val username = url.queryParameter("username")
    val password = url.queryParameter("password")
    if (username.isNullOrEmpty() || password.isNullOrEmpty()) return null
    return XtreamLogin(normalizeServer(input), username, password)
}

private fun serverUrl(input: String): HttpUrl {
    val url = webAddress(input) ?: throw LoadException(LoadError.UNREACHABLE)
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
    private val http = http.forLoading(readTimeout)

    suspend fun account(login: XtreamLogin): Account =
        // Some servers answer a wrong password with 512.
        call(login, action = null, badLoginCodes = setOf(401, 403, 512), onRead = AnswerLimit()::check) {
            readAccount(it)
        }

    suspend fun categories(login: XtreamLogin, type: ItemType): List<XtreamCategory> {
        val action = when (type) {
            ItemType.LIVE -> "get_live_categories"
            ItemType.MOVIE -> "get_vod_categories"
            ItemType.SERIES -> "get_series_categories"
        }
        return call(login, action, whenNull = { emptyList() }) { json ->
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
        call(login, action, thrownByCaller = { fromCaller }, whenNull = {}) { json ->
            json.forEachElement { _ ->
                currentCoroutineContext().ensureActive()
                val fields = json.scalarFields() ?: return@forEachElement
                val item = XtreamItem(
                    key = fields[id] ?: return@forEachElement,
                    name = fields["name"].orEmpty(),
                    logo = pictureAddress(fields["stream_icon"]) ?: pictureAddress(fields["cover"]),
                    categoryKey = fields["category_id"],
                    epgId = fields["epg_channel_id"],
                    ext = fields["container_extension"],
                    archiveDays = archiveDays(fields["tv_archive"], fields["tv_archive_duration"]),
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
        call(login, "get_vod_info", listOf("vod_id" to key)) { readMovie(it) }

    suspend fun series(login: XtreamLogin, key: String): SeriesInfo =
        call(login, "get_series_info", listOf("series_id" to key)) { readSeries(it) }

    /** What is on now and next on the channel with [key], in the order of time. Often there is nothing. */
    suspend fun shortGuide(login: XtreamLogin, key: String): List<ShortProgramme> =
        call(
            login, "get_short_epg", listOf("stream_id" to key, "limit" to "4"),
            badLoginCodes = setOf(401, 403, 512), whenNull = { emptyList() }, onRead = AnswerLimit()::check,
        ) { readShortGuide(it) }

    /** All programs that the server knows of the channel with [key], those that are over too. */
    suspend fun wholeGuide(login: XtreamLogin, key: String): List<ShortProgramme> =
        call(
            login, "get_simple_data_table", listOf("stream_id" to key),
            badLoginCodes = setOf(401, 403, 512), whenNull = { emptyList() }, onRead = AnswerLimit(MAX_GUIDE)::check,
        ) { readShortGuide(it) }

    /** [whenNull] gives the result for a response that is just `null`, which is otherwise an error. */
    private suspend fun <T> call(
        login: XtreamLogin,
        action: String?,
        parameters: List<Pair<String, String>> = emptyList(),
        badLoginCodes: Set<Int> = setOf(401, 403),
        thrownByCaller: () -> Throwable? = { null },
        whenNull: (() -> T)? = null,
        onRead: (Buffer, Long) -> Unit = TokenLimit()::check,
        parse: suspend (JsonReader) -> T,
    ): T {
        val url = serverUrl(login.server).newBuilder()
            .addPathSegment("player_api.php")
            .addQueryParameter("username", login.username)
            .addQueryParameter("password", login.password)
        action?.let { url.addQueryParameter("action", it) }
        for ((name, value) in parameters) url.addQueryParameter(name, value)
        return http.load(
            Request.Builder().url(url.build()).build(),
            badLoginCodes,
            thrownByCaller,
            ::formatError,
            onRead,
        ) { source ->
            skipToContent(source)
            if (whenNull != null && readNull(source)) return@load whenNull()
            checkOpeningBracket(source)
            val result = parse(JsonReader.of(source))
            // A response shorter than announced only shows when read to its end.
            source.readAll(blackholeSink())
            result
        }
    }

    private fun formatError(e: Exception, ended: Boolean): LoadError? = when (e) {
        // Also how an unfinished string or literal at the end of the body shows.
        is JsonEncodingException -> if (ended) LoadError.INTERRUPTED else LoadError.NOT_A_PLAYLIST
        is JsonDataException -> LoadError.NOT_A_PLAYLIST
        else -> null
    }

    private suspend fun readAccount(json: JsonReader): Account {
        var user: Map<String, String?>? = null
        var formats = emptyList<String>()
        var server = emptyMap<String, String?>()
        json.forEachField { name ->
            if (name == "server_info") {
                json.scalarFields()?.let { server = it }
                return@forEachField
            }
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
        refusal(fields)?.let { throw LoadException(it) }
        val expiresAt = fields["exp_date"]?.toLongOrNull()
            ?.takeIf { it in 1..Long.MAX_VALUE / 1000 }
            ?.times(1000)
        if (expiresAt != null && expiresAt < clock()) throw LoadException(LoadError.EXPIRED)
        return Account(
            expiresAt = expiresAt,
            maxConnections = fields["max_connections"]?.toIntOrNull(),
            liveExt = if ("ts" !in formats && "m3u8" in formats) "m3u8" else "ts",
            timeZone = timeZone(server["timezone"], server["timestamp_now"], server["time_now"]),
        )
    }

    /** Why the server turns this account down, or null if it does not. */
    private fun refusal(user: Map<String, String?>): LoadError? {
        val status = user["status"]?.lowercase()
        return when {
            status == "expired" -> LoadError.EXPIRED
            user["auth"] in setOf("0", "false") || status == "banned" || status == "disabled" -> LoadError.BAD_LOGIN
            else -> null
        }
    }

    private suspend fun readShortGuide(json: JsonReader): List<ShortProgramme> {
        if (json.peek() == JsonReader.Token.BEGIN_ARRAY) return readListings(json)
        var listings: List<ShortProgramme>? = null
        var user: Map<String, String?>? = null
        json.forEachField { name ->
            when (name) {
                // Instead of the guide, which a refused login does not get.
                "user_info" -> user = json.scalarFields()
                "epg_listings" -> listings = when (json.peek()) {
                    JsonReader.Token.BEGIN_ARRAY, JsonReader.Token.BEGIN_OBJECT -> readListings(json)
                    else -> {
                        json.skipValue()
                        emptyList()
                    }
                }
                else -> json.skipValue()
            }
        }
        if (user?.let(::refusal) != null) throw LoadException(LoadError.BAD_LOGIN)
        return listings ?: throw LoadException(LoadError.NOT_A_PLAYLIST)
    }

    private suspend fun readListings(json: JsonReader): List<ShortProgramme> {
        val listings = buildList {
            json.forEachElement { _ -> json.scalarFields(listingFields)?.let(::add) }
        }.filter { it["title"] != null && seconds(it["start_timestamp"]) != null }.sortedBy { seconds(it["start_timestamp"]) }
        val titles = decoded(listings.map { it["title"].orEmpty().trim() })
        return listings.mapIndexedNotNull { i, fields ->
            val start = seconds(fields["start_timestamp"]) ?: return@mapIndexedNotNull null
            val stop = sequence {
                yield(seconds(fields["stop_timestamp"]))
                yield(seconds(fields["end_timestamp"]))
                yield(lengthInTexts(fields)?.let { start + it })
                yield(seconds(listings.getOrNull(i + 1)?.get("start_timestamp")))
            }.firstOrNull { it != null && it > start }
            val title = titles[i].take(MAX_TITLE).trim()
            if (stop == null || title.isEmpty()) null else ShortProgramme(start * 1_000, stop * 1_000, title)
        }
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
                        val path = pictureAddress(json.scalar())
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
            year = yearOf(info),
            durationSec = lengthOf(info),
            backdrop = backdrop ?: pictureAddress(info["backdrop_path"]),
            cast = info["cast"] ?: info["actors"],
            rating = ratingOf(info),
        )
    }

    private suspend fun readSeries(json: JsonReader): SeriesInfo {
        var info = emptyMap<String, String?>()
        val episodes = mutableListOf<XtreamEpisode>()
        json.forEachField { name ->
            when {
                name == "info" -> json.scalarFields()?.let { info = it }
                name == "episodes" && json.peek() in containers ->
                    // Seasons come as {"1": [...]} or as [[...]].
                    json.forEachElement { season ->
                        if (json.peek() in containers) {
                            json.forEachElement { _ -> readEpisode(json, season)?.let(episodes::add) }
                        } else {
                            json.skipValue()
                        }
                    }
                else -> json.skipValue()
            }
        }
        return SeriesInfo(
            info["plot"] ?: info["description"], info["genre"], episodes,
            year = yearOf(info),
            cast = info["cast"] ?: info["actors"],
            rating = ratingOf(info),
        )
    }

    /** [season] stands in for episodes that do not say which season they are in. */
    private suspend fun readEpisode(json: JsonReader, season: Int): XtreamEpisode? {
        if (json.peek() != JsonReader.Token.BEGIN_OBJECT) {
            json.skipValue()
            return null
        }
        val fields = HashMap<String, String?>()
        var info = emptyMap<String, String?>()
        json.forEachField { name ->
            if (name == "info") json.scalarFields()?.let { info = it } else fields[name] = json.scalar()
        }
        return XtreamEpisode(
            key = fields["id"] ?: return null,
            season = fields["season"]?.toIntOrNull() ?: season,
            number = fields["episode_num"]?.toIntOrNull() ?: 0,
            name = fields["title"].orEmpty(),
            ext = fields["container_extension"],
            durationSec = lengthOf(info),
            picture = pictureAddress(info["movie_image"]) ?: pictureAddress(info["cover_big"]),
        )
    }
}

private val containers = setOf(JsonReader.Token.BEGIN_ARRAY, JsonReader.Token.BEGIN_OBJECT)

private val year = Regex("""(?<!\d)(19|20)\d{2}(?!\d)""")

/** Where servers put the date, the most usual one first. */
private val dateFields = listOf("releasedate", "release_date", "releaseDate", "year", "air_date", "first_air_date")

private fun yearOf(info: Map<String, String?>): String? =
    dateFields.firstNotNullOfOrNull { field -> info[field]?.let { year.find(it)?.value } }

private val clockTime = Regex("""(?:(\d{1,2}):)?(\d{1,3}):(\d{2})""")

/** In seconds. Also from a text such as 01:45:00. */
private fun lengthOf(info: Map<String, String?>): Int? {
    info["duration_secs"]?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
    val (hours, minutes, seconds) = info["duration"]?.let { clockTime.matchEntire(it.trim()) }?.destructured ?: return null
    return ((hours.toIntOrNull() ?: 0) * 3_600 + minutes.toInt() * 60 + seconds.toInt()).takeIf { it > 0 }
}

/** Servers send 0 where there is none. */
private fun ratingOf(info: Map<String, String?>): String? =
    info["rating"]?.toDoubleOrNull()?.takeIf { it >= 0.1 && it <= 10 }?.let { String.format(Locale.ROOT, "%.1f", it) }

private const val MAX_TITLE = 1_000

/** Many days of one channel, with all the descriptions. */
private const val MAX_GUIDE = 8L * 1024 * 1024

/** What is needed of a program. The descriptions can be long. */
private val listingFields = setOf("title", "start_timestamp", "stop_timestamp", "end_timestamp", "start", "end", "stop")

/** More is a mistake, and would keep the guide of a month and more. */
const val MAX_ARCHIVE_DAYS = 31

/** Some servers say that there is an archive, but not for how long. */
private fun archiveDays(archive: String?, days: String?): Int? {
    val hasOne = archive.equals("true", ignoreCase = true) || (archive?.toDoubleOrNull() ?: 0.0) > 0
    return if (hasOne) (days?.toDoubleOrNull()?.toInt() ?: 1).coerceIn(1, MAX_ARCHIVE_DAYS) else null
}

/**
 * The name of the time zone of a server: the one it says, or else what its clock is ahead of UTC. That has
 * no summer time, but it is asked for again with every refresh.
 */
private fun timeZone(name: String?, timestampNow: String?, timeNow: String?): String? {
    try {
        if (name != null) return ZoneId.of(name.trim()).id
    } catch (e: DateTimeException) {
        // Not one that is known here.
    }
    val now = seconds(timestampNow) ?: return null
    return try {
        val ahead = LocalDateTime.parse(timeNow.orEmpty().trim(), listingTime).toEpochSecond(ZoneOffset.UTC) - now
        // Every time zone is some quarters of an hour away. The two clocks were read one after the other.
        val quarters = (ahead / QUARTER_SECONDS.toDouble()).roundToInt()
        if (abs(ahead - quarters * QUARTER_SECONDS) > 60) null else ZoneOffset.ofTotalSeconds(quarters * QUARTER_SECONDS).id
    } catch (e: DateTimeException) {
        null
    }
}

private const val QUARTER_SECONDS = 900

/** A time in seconds that also fits in milliseconds. */
private fun seconds(text: String?): Long? = text?.toLongOrNull()?.takeIf { it in 1..Long.MAX_VALUE / 1_000 }

private val listingTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

/**
 * How many seconds a program takes by its times as text. Those are in the time zone of the server, which
 * is not known here, so they are good for nothing else.
 */
private fun lengthInTexts(fields: Map<String, String?>): Long? = try {
    val start = LocalDateTime.parse(fields["start"].orEmpty(), listingTime)
    val end = LocalDateTime.parse((fields["end"] ?: fields["stop"]).orEmpty(), listingTime)
    JavaDuration.between(start, end).seconds
} catch (e: DateTimeException) {
    null
}

/**
 * Most servers send titles in Base64, but not all. A short plain title can look like it by chance, so
 * they are decoded only if every one of them can be.
 */
private fun decoded(titles: List<String>): List<String> =
    titles.mapNotNull(::fromBase64).takeIf { it.size == titles.size } ?: titles

/** The text in [text], or null if there is none that a person could read. */
private fun fromBase64(text: String): String? {
    if (text.length % 4 != 0) return null
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Base64.getDecoder().decode(text))).toString()
            .takeIf { title -> title.none { it.isISOControl() && !it.isWhitespace() } }
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: CharacterCodingException) {
        null
    }
}

private val nullLiteral = "null".encodeUtf8()

/**
 * Anything but an object or a list is turned down before it is parsed, so that a large page of
 * another kind is never held in memory.
 */
private fun checkOpeningBracket(source: BufferedSource) {
    if (source.request(1) && source.buffer[0].toInt().toChar() in "{[") return
    throw LoadException(LoadError.NOT_A_PLAYLIST)
}

/** Whether the whole rest is `null`, which some servers send for a list without entries. */
private fun readNull(source: BufferedSource): Boolean {
    if (!source.rangeEquals(0, nullLiteral)) return false
    source.skip(nullLiteral.size.toLong())
    skipWhitespace(source)
    if (!source.exhausted()) throw LoadException(LoadError.NOT_A_PLAYLIST)
    return true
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

/** The plain fields of an object, or only the [wanted] ones. Null for any other value, which is skipped. */
private suspend fun JsonReader.scalarFields(wanted: Set<String>? = null): Map<String, String?>? {
    if (peek() != JsonReader.Token.BEGIN_OBJECT) {
        skipValue()
        return null
    }
    val fields = HashMap<String, String?>()
    forEachField { if (wanted == null || it in wanted) fields[it] = scalar() else skipValue() }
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
