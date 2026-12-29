package io.github.ensarhamzic.breeze.data.m3u

import io.github.ensarhamzic.breeze.data.db.ItemType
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
    ) : M3uEntry {
        override fun toString() = "M3uEntry.Media($type, hidden)"
    }
}

data class SeriesPart(val title: String, val season: Int, val number: Int)

/** The message never quotes the content, which can hold logins. */
class NotAPlaylistException : Exception("Not a playlist")

/**
 * Reads the entries one at a time as the sequence is consumed, which works only once. The caller
 * closes [source]. Throws [NotAPlaylistException] if the content is not a playlist, and passes on
 * what [source] throws.
 */
fun parseM3u(source: BufferedSource): Sequence<M3uEntry> = sequence {
    skipToContent(source)
    var info: Info? = null
    while (true) {
        val line = source.readUtf8Line()?.trim() ?: break
        when {
            line.isEmpty() -> {}
            line.startsWith(INFO, ignoreCase = true) -> info = readInfo(line)
            line.startsWith(GROUP, ignoreCase = true) -> info?.let {
                if (it.group == null) info = it.copy(group = line.substring(GROUP.length).trim())
            }
            line.startsWith(HEADER, ignoreCase = true) -> yield(readHeader(line))
            line.startsWith('#') -> {}
            else -> {
                info?.let { yield(media(it, line)) }
                info = null
            }
        }
    }
}.constrainOnce()

private const val HEADER = "#EXTM3U"
private const val INFO = "#EXTINF:"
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
private fun skipToContent(source: BufferedSource) {
    if (source.rangeEquals(0, byteOrderMark)) source.skip(byteOrderMark.size.toLong())
    while (source.request(1)) {
        val next = source.buffer[0].toInt().toChar()
        if (next == '#') return
        if (!next.isWhitespace()) break
        source.skip(1)
    }
    throw NotAPlaylistException()
}

private data class Info(val attributes: Map<String, String>, val name: String, val group: String?)

private fun readInfo(line: String): Info {
    val attributes = HashMap<String, String>()
    val comma = readAttributes(line, INFO.length, attributes)
    val name = if (comma < 0) "" else line.substring(comma + 1).trim()
    return Info(attributes, name, attributes["group-title"])
}

private fun readHeader(line: String): M3uEntry.Header {
    val attributes = HashMap<String, String>()
    readAttributes(line, HEADER.length, attributes)
    return M3uEntry.Header(attributes["url-tvg"] ?: attributes["x-tvg-url"])
}

/**
 * Collects `key="value"` pairs, with keys in lower case and blank values left out. Returns the
 * position of the first comma outside quotes, where reading stops, or -1.
 */
private fun readAttributes(line: String, from: Int, into: MutableMap<String, String>): Int {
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
                        continue
                    }
                    i = end + 1
                } else {
                    end = start
                    while (end < line.length && line[end] != ',' && !line[end].isWhitespace()) end++
                    i = end
                }
                val value = line.substring(start, end).trim()
                if (value.isNotEmpty()) into[key] = value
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

private fun media(info: Info, url: String): M3uEntry.Media {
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
        // An image embedded in the list is too large to store.
        logo = info.attributes["tvg-logo"]?.takeUnless { it.startsWith("data:", ignoreCase = true) },
        epgId = info.attributes["tvg-id"],
        url = url,
        series = series,
    )
}

private fun seriesPart(name: String): SeriesPart? {
    val (title, season, number) = episodeNumber.find(name)?.destructured ?: return null
    val cleaned = title.trim().trimEnd { it.isWhitespace() || it in TITLE_SEPARATORS }
    if (cleaned.isEmpty()) return null
    return SeriesPart(cleaned, season.toInt(), number.toInt())
}
