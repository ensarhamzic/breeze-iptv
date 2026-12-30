package io.github.ensarhamzic.breeze.playback

import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Catch-up: programs that are over, from the archive of the provider. A template is the address of an
// archive with places such as {utc} for the time. The names of the places and of the kinds of archives
// are those that lists are written for: see the page of pvr.iptvsimple, the list player of Kodi.

/** A program from the archive of a channel. Two are the same if they are about the same time. */
class Past(val start: Long, val stop: Long, val title: String, val links: CatchUpLinks) {
    val lengthMs: Long get() = stop - start

    override fun equals(other: Any?) = other is Past && other.start == start && other.stop == stop

    override fun hashCode() = 31 * start.hashCode() + stop.hashCode()

    override fun toString() = "Past($start, $stop)"
}

/** What is to be opened, and the time that its beginning is from. [url] holds the login. */
class CatchUpLink(val url: String, val from: Long) {
    override fun toString() = "CatchUpLink(hidden)"
}

/**
 * The links into the archive of one channel. [hidden] are the templates, one per line and the best one first,
 * with the login hidden by [urls]. [zone] is that of the times in the links.
 */
class CatchUpLinks(hidden: String, private val urls: StreamUrls, private val zone: ZoneId) {
    private val templates = hidden.lines().filter { it.isNotEmpty() && it != XTREAM_ARCHIVE }

    /** How many ways there are to ask for the same. */
    val forms: Int get() = templates.size

    /** Asks for the time from [from] until [to]. A server that knows only minutes begins up to one earlier. */
    fun link(form: Int, from: Long, to: Long, now: Long): CatchUpLink {
        val template = templates[form]
        val start = if (exactStart.containsMatchIn(template)) from else Math.floorDiv(from, MINUTE_MS) * MINUTE_MS
        // The login comes after the times, because it can look like a place for one.
        return CatchUpLink(urls.reveal(filled(template, start, to, now, zone)), start)
    }

    override fun toString() = "CatchUpLinks(hidden)"
}

/** For a channel of an Xtream server. */
fun xtreamCatchUp(urls: StreamUrls, key: String, zone: ZoneId): CatchUpLinks =
    CatchUpLinks(xtreamTemplates(urls.xtream(ItemType.LIVE, key, "ts")).joinToString("\n", transform = urls::hide), urls, zone)

/** The time zone with the name [stored], or [other] if there is none like that. */
fun catchUpZone(stored: String?, other: ZoneId): ZoneId = try {
    if (stored == null) other else ZoneId.of(stored)
} catch (e: DateTimeException) {
    other
}

/** Whether the times in [templates] are those of a clock on some wall, so that its time zone matters. */
fun needsZone(templates: String): Boolean = wallTime.containsMatchIn(templates)

/**
 * How [templates] for an archive of the kind [type] are stored, once their login is hidden. For `xc` a line
 * says so, because the times in its links are not those of the phone.
 */
fun storedCatchUp(type: String?, templates: List<String>): String =
    (if (kindOf(type) == "xc") templates + XTREAM_ARCHIVE else templates).joinToString("\n")

/** Whether what [storedCatchUp] gave is of the kind `xc`. */
fun isXtreamArchive(stored: String): Boolean = XTREAM_ARCHIVE in stored.lines()

/**
 * The templates for a channel of a list, from what the list says: [type] is `catchup`, [source] is
 * `catchup-source` and [channel] is the address of the channel. Empty if that is no archive that can be used.
 * They can hold the login.
 */
fun catchUpTemplates(type: String?, source: String?, channel: String): List<String> {
    val kind = kindOf(type)
    val named = source?.let { if (kind != "append" && address.containsMatchIn(it)) it else joined(channel, it) }
    val templates = when (kind) {
        "default", "append" -> listOfNotNull(named)
        "shift", "timeshift" -> listOf(named ?: joined(channel, "?utc={utc}&lutc={lutc}"))
        "flussonic", "flussonic-hls", "flussonic-ts", "fs" -> listOfNotNull(named ?: flussonicTemplate(channel, kind))
        "xc" -> named?.let(::listOf) ?: xtreamTemplates(channel)
        else -> emptyList()
    }
    // Without a time it would always be the same, and an id of a program is not known here.
    return templates.filter { anyStart.containsMatchIn(it) && "{catchup-id}" !in it && '\n' !in it }
}

private fun kindOf(type: String?) = type?.trim()?.lowercase() ?: "default"

private const val MINUTE_MS = 60_000L

/** No address looks like this. */
private const val XTREAM_ARCHIVE = "#xc"

private val address = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://""")
private val place = Regex("""\$?\{([a-z]+|[YmdHMS])(?::([^{}]+))?\}""")
private val anyStart = Regex("""\{(utc|start|offset|H)[:}]""")
private val exactStart = Regex("""\{(utc|start|offset|S)\}|\{(utc|start):[^{}]*S[^{}]*\}|\{offset:1\}""")
private val wallTime = Regex("""\{H\}|\{(utc|start|utcend|end|lutc|now|timestamp):""")

private const val WALL_START = "{Y}-{m}-{d}:{H}-{M}"

private fun joined(channel: String, more: String): String = when {
    more.startsWith('?') && '?' in channel -> "$channel&${more.drop(1)}"
    more.startsWith('&') && '?' !in channel -> "$channel?${more.drop(1)}"
    else -> channel + more
}

/** [channel] is like http://server/live/name/password/id.ts, and `live` can be missing. */
private fun xtreamTemplates(channel: String): List<String> {
    val url = channel.toHttpUrlOrNull() ?: return emptyList()
    val path = url.encodedPathSegments
    if (path.size < 3) return emptyList()
    val (name, password, file) = path.takeLast(3)
    val id = file.substringBefore('.').ifEmpty { return emptyList() }
    val ext = if (file.endsWith(".m3u8", ignoreCase = true)) "m3u8" else "ts"
    val folder = path.dropLast(3).let { if (it.lastOrNull() == "live") it.dropLast(1) else it }
    val base = url.newBuilder().encodedPath("/" + folder.joinToString("/")).query(null).fragment(null).build()
    val query = base.newBuilder().addPathSegments("streaming/timeshift.php")
        .addQueryParameter("username", url.pathSegments[path.size - 3])
        .addQueryParameter("password", url.pathSegments[path.size - 2])
        .addQueryParameter("stream", id)
        .build()
    return listOf(
        "${base.toString().trimEnd('/')}/timeshift/$name/$password/{duration:60}/$WALL_START/$id.$ext",
        "$query&start=$WALL_START&duration={duration:60}",
    )
}

/** [channel] is like http://server/name/index.m3u8 or http://server/name/mpegts. */
private fun flussonicTemplate(channel: String, kind: String): String? {
    val query = channel.indexOf('?').let { if (it < 0) "" else channel.substring(it) }
    val path = channel.removeSuffix(query)
    val folder = path.substringBeforeLast('/')
    val file = path.substringAfterLast('/')
    val isList = file.endsWith(".m3u8", ignoreCase = true)
    val isStream = file == "mpegts" || file.endsWith(".ts", ignoreCase = true)
    return when {
        !isList && !isStream -> null
        kind == "flussonic-ts" || (isStream && kind != "flussonic-hls") -> "$folder/timeshift_abs-{utc}.ts$query"
        else -> "$folder/${if (isList) file.dropLast(5) else "index"}-{utc}-{duration}.m3u8$query"
    }
}

private fun filled(template: String, start: Long, end: Long, now: Long, zone: ZoneId): String = place.replace(template) { found ->
    val (name, detail) = found.destructured
    val time = when (name) {
        "utc", "start" -> start
        "utcend", "end" -> end
        "lutc", "now", "timestamp" -> now
        else -> null
    }
    val text = when {
        time != null && detail.isEmpty() -> "${time / 1_000}"
        time != null -> wall(detail, time, zone)
        // A minute that has begun counts too, or the end would be missing.
        name == "duration" -> parts(detail)?.let { "${Math.floorDiv(end - start + it * 1_000 - 1, it * 1_000)}" }
        name == "offset" -> parts(detail)?.let { "${(now - start).coerceAtLeast(0) / (it * 1_000)}" }
        name.length == 1 && detail.isEmpty() -> wall(name, start, zone)
        else -> null
    }
    text ?: found.value
}

/** How many seconds one unit has. */
private fun parts(detail: String): Long? = if (detail.isEmpty()) 1 else detail.toLongOrNull()?.takeIf { it in 1..1_000_000 }

/** [format] with its letters Y, m, d, H, M and S replaced by [time] as a clock in [zone] shows it. */
private fun wall(format: String, time: Long, zone: ZoneId): String {
    val at = ZonedDateTime.ofInstant(Instant.ofEpochMilli(time), zone)
    fun two(number: Int) = number.toString().padStart(2, '0')
    return format.map {
        when (it) {
            'Y' -> at.year.toString().padStart(4, '0')
            'm' -> two(at.monthValue)
            'd' -> two(at.dayOfMonth)
            'H' -> two(at.hour)
            'M' -> two(at.minute)
            'S' -> two(at.second)
            else -> it.toString()
        }
    }.joinToString("")
}
