package io.github.ensarhamzic.breeze.data.m3u

import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.pictureAddress
import java.io.IOException
import okio.BufferedSource
import okio.ByteString.Companion.decodeHex

sealed interface M3uEntry {
    data class Header(val guideUrl: String?) : M3uEntry {
        /** Addresses in a list can hold the login. */
        override fun toString() = "M3uEntry.Header(hidden)"
    }

    data class Media(
        val type: ItemType,
        val name: String,
        val group: String,
        val logo: String?,
        val epgId: String?,
        val url: String,
        val series: SeriesPart?,
        /** For a channel, also if the list says it for all of them. */
        val catchup: M3uCatchup? = null,
    ) : M3uEntry {
        override fun toString() = "M3uEntry.Media($type, hidden)"
    }
}

/** What a list says about past programs, as it is written there. [source] can hold the login. */
data class M3uCatchup(val type: String?, val days: String?, val source: String?) {
    override fun toString() = "M3uCatchup(hidden)"
}

data class SeriesPart(val title: String, val season: Int, val number: Int)

/** The message never quotes the content, which can hold logins. */
class NotAPlaylistException : Exception("Not a playlist")

/** The list ends in the middle of a line, and the address of an entry never came. */
class CutOffException : IOException("Cut off")

/**
 * Reads the entries one at a time as the sequence is consumed, which works only once. The caller
 * closes [source]. Throws [NotAPlaylistException] if the content is not a playlist, and passes on
 * what [source] throws. A list has no mark at its end, so one that was cut off shows only if it stops in
 * the middle of a line before the address of an entry: that is a [CutOffException]. Some lists close with a whole
 * line that looks like an entry.
 *
 * No more than [MAX_LINE] of a line is held in memory. A longer one loses its middle, and with it the
 * value that was there; an entry whose address is that long is left out.
 */
fun parseM3u(source: BufferedSource): Sequence<M3uEntry> = sequence {
    skipToContent(source)
    var info: Info? = null
    var forAll: M3uCatchup? = null
    while (true) {
        val read = readLine(source) ?: break
        val line = read.text
        when {
            line.isEmpty() -> {}
            line.startsWith(INFO, ignoreCase = true) -> info = readInfo(read)
            line.startsWith(GROUP, ignoreCase = true) -> info?.let {
                if (it.group == null) info = it.copy(group = read.textFrom(GROUP.length))
            }
            line.startsWith(HEADER, ignoreCase = true) -> {
                val attributes = headerAttributes(read)
                forAll = catchup(attributes)
                yield(M3uEntry.Header(attributes["url-tvg"] ?: attributes["x-tvg-url"]))
            }
            line.startsWith('#') -> {}
            else -> {
                if (read.gap < 0) info?.let { yield(media(it, line, forAll)) }
                info = null
            }
        }
        if (!read.isWhole && line.isNotEmpty() && info != null) throw CutOffException()
    }
}.constrainOnce()

/** In bytes. Honest lines are far shorter, except for some with an image in them. */
private const val MAX_LINE = 64L * 1024

/** How much of that is kept for the end of a longer line, where the name of the entry is. */
private const val LINE_END = 4L * 1024

private const val HEADER = "#EXTM3U"
internal const val INFO = "#EXTINF:"
private const val GROUP = "#EXTGRP:"

private val byteOrderMark = "efbbbf".decodeHex()
private val episodeNumber =
    Regex("""^(.+?)\s+[Ss](\d{1,3})\s?[Ee](\d{1,4})(?=$|[\s\-–:|.\[(])""")
private const val TITLE_SEPARATORS = "-–—:|"

private val nextAttribute = Regex("""[A-Za-z][\w-]*=""")
// Hyphenated, as playlist attributes are and words of a name are not.
private val laterAttribute = Regex("""\s[A-Za-z]+-[\w-]*="""")
private val fileOrId = Regex("""\d+|[^@]+\.[A-Za-z0-9]{2,4}""")

/**
 * Checks the first character before any line is read, so that a large response of another kind is
 * never held in memory.
 */
internal fun skipToContent(source: BufferedSource) {
    if (source.rangeEquals(0, byteOrderMark)) source.skip(byteOrderMark.size.toLong())
    while (source.request(1)) {
        val next = source.buffer[0].toInt().toChar()
        if (next == '#') return
        if (!next.isWhitespace()) break
        source.skip(1)
    }
    throw NotAPlaylistException()
}

/**
 * If the line was too long, the part that was left out was at [gap] in [text]. Otherwise it is -1. [isWhole] if
 * there was a line break at its end.
 */
private class Line(val text: String, val isWhole: Boolean, val gap: Int = -1)

private fun readLine(source: BufferedSource): Line? {
    val end = source.indexOf(LINE_FEED, 0, MAX_LINE + 1)
    if (end >= 0) {
        val text = source.readUtf8(end)
        source.skip(1)
        return Line(text.trim(), isWhole = true)
    }
    if (!source.request(MAX_LINE + 1)) {
        return if (source.exhausted()) null else Line(source.readUtf8().trim(), isWhole = false)
    }
    // A cut can go through a character, which then reads as a replacement character.
    val start = source.readUtf8(MAX_LINE - LINE_END).trimStart()
    val (rest, isWhole) = readLineEnd(source)
    return Line(start + rest.trimEnd(), isWhole, gap = start.length)
}

/**
 * The last [LINE_END] bytes of the line, and whether there was a line break. What comes before them is dropped as
 * it arrives.
 */
private fun readLineEnd(source: BufferedSource): Pair<String, Boolean> {
    while (true) {
        val end = source.buffer.indexOf(LINE_FEED)
        val size = if (end >= 0) end else source.buffer.size
        if (size > LINE_END) source.skip(size - LINE_END)
        val kept = minOf(size, LINE_END)
        if (end >= 0) return source.readUtf8(kept).also { source.skip(1) } to true
        if (!source.request(kept + 1)) return source.readUtf8() to false
    }
}

/** The text from [from] on, up to where something is missing. */
private fun Line.textFrom(from: Int) = text.substring(from, if (gap >= from) gap else text.length).trim()

private const val LINE_FEED = '\n'.code.toByte()

private data class Info(val attributes: Map<String, String>, val name: String, val group: String?)

private fun readInfo(line: Line): Info {
    val attributes = HashMap<String, String>()
    val comma = readAttributes(line, INFO.length, attributes)
    val name = if (comma < 0) "" else line.textFrom(comma + 1)
    return Info(attributes, name, attributes["group-title"])
}

private fun headerAttributes(line: Line): Map<String, String> =
    HashMap<String, String>().also { readAttributes(line, HEADER.length, it) }

private fun catchup(attributes: Map<String, String>) =
    M3uCatchup(attributes["catchup"] ?: attributes["catchup-type"], attributes["catchup-days"], attributes["catchup-source"])

/** What a channel says itself, and the rest from what the list says [forAll]. Null if there is no archive. */
private fun catchup(attributes: Map<String, String>, forAll: M3uCatchup?): M3uCatchup? {
    val own = catchup(attributes)
    // An address for all belongs to the kind that is for all.
    val common = forAll?.source?.takeIf { own.type == null || own.type.equals(forAll.type, ignoreCase = true) }
    return M3uCatchup(own.type ?: forAll?.type, own.days ?: forAll?.days, own.source ?: common)
        .takeIf { it.type != null || it.source != null }
}

/**
 * Collects `key="value"` pairs, with keys in lower case and blank values left out. Returns the
 * position of the first comma outside quotes, where reading stops, or -1. A value that lost its middle
 * is left out.
 */
private fun readAttributes(read: Line, from: Int, into: MutableMap<String, String>): Int {
    val line = read.text
    var keyStart = from
    var i = from
    while (i < line.length) {
        val c = line[i]
        when {
            c == ',' -> return i
            c.isWhitespace() -> keyStart = ++i
            c == '=' -> {
                val key = line.substring(keyStart, i).lowercase()
                var start = i + 1
                var end: Int
                if (line.getOrNull(start) == '"') {
                    start++
                    end = closingQuote(line, start)
                    if (end < 0) {
                        // Never closed: read on as unquoted text so the name is still found.
                        i = start
                        if (read.gap >= start) {
                            // Or it closed in the part that is missing, and then the name is after that.
                            i = read.gap
                            keyStart = i
                        }
                        continue
                    }
                    i = end + 1
                } else {
                    end = start
                    while (end < line.length && line[end] != ',' && !line[end].isWhitespace()) end++
                    i = end
                }
                val value = line.substring(start, end).trim()
                if (value.isNotEmpty() && read.gap !in start..end) into[key] = value
                keyStart = i
            }
            else -> i++
        }
    }
    return -1
}

/**
 * The quote that ends the value starting at [from], or -1. Values can hold unescaped quotes, so a
 * quote counts only if another attribute or the name can follow it. Failing that, the first one.
 */
private fun closingQuote(line: String, from: Int): Int {
    val first = line.indexOf('"', from)
    var quote = first
    while (quote >= 0) {
        var next = quote + 1
        while (next < line.length && line[next].isWhitespace()) next++
        val closes = when {
            next == line.length -> true
            line[next] == ',' -> laterAttribute.find(line, next) == null
            else -> nextAttribute.matchesAt(line, next)
        }
        if (closes) return quote
        quote = line.indexOf('"', quote + 1)
    }
    return first
}

/** The file name or id the URL ends in, or nothing if that could be part of a login. */
private fun urlName(url: String): String {
    val end = url.indexOfAny(charArrayOf('?', '#'))
    // A slash further on can mean that the '?' or '#' belongs to a password.
    if (end >= 0 && url.indexOf('/', end) >= 0) return ""
    val address = if (end < 0) url else url.substring(0, end)
    val last = address.substringAfter("://").substringAfter('/', "").substringAfterLast('/')
    return if ('@' !in last && fileOrId.matches(last)) last else ""
}

private fun media(info: Info, url: String, forAll: M3uCatchup?): M3uEntry.Media {
    // Without the query, which can hold the login.
    val address = url.substringBefore('?').substringBefore('#')
    // Without the host, which can hold it too.
    val path = if ("://" in address) {
        address.substringAfter("://").let { if ('/' in it) it.substring(it.indexOf('/')) else "" }
    } else {
        address
    }
    val name = info.name.ifEmpty { info.attributes["tvg-name"] ?: urlName(url) }
    var type = when {
        path.contains("/movie/", ignoreCase = true) -> ItemType.MOVIE
        path.contains("/series/", ignoreCase = true) -> ItemType.SERIES
        else -> ItemType.LIVE
    }
    val series = if (type == ItemType.SERIES) seriesPart(name) else null
    // A series entry without an episode number cannot be grouped.
    if (type == ItemType.SERIES && series == null) type = ItemType.MOVIE
    return M3uEntry.Media(
        type = type,
        name = name,
        group = info.group.orEmpty(),
        logo = pictureAddress(info.attributes["tvg-logo"]),
        epgId = info.attributes["tvg-id"],
        url = url,
        series = series,
        catchup = if (type == ItemType.LIVE) catchup(info.attributes, forAll) else null,
    )
}

private fun seriesPart(name: String): SeriesPart? {
    val (title, season, number) = episodeNumber.find(name)?.destructured ?: return null
    val cleaned = title.trim().trimEnd { it.isWhitespace() || it in TITLE_SEPARATORS }
    if (cleaned.isEmpty()) return null
    return SeriesPart(cleaned, season.toInt(), number.toInt())
}
