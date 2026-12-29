package io.github.ensarhamzic.breeze.data.guide

import android.util.Xml
import io.github.ensarhamzic.breeze.data.db.guideId
import io.github.ensarhamzic.breeze.data.skipToContent
import java.io.InputStream
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneOffset
import okio.Buffer
import okio.BufferedSource
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import okio.GzipSource
import okio.buffer
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/** A program as a guide lists it. [channel] is written like the ids of the channels in the database. */
data class GuideEntry(val channel: String, val start: Long, val stop: Long?, val title: String)

/** The message never quotes the content, and there is no cause that could. */
class NotAGuideException : Exception("Not a complete XMLTV guide")

/**
 * Reads the programs one at a time as the sequence is consumed, which works only once, and leaves
 * out those without a channel, a valid start or a title. The caller closes [source], which can be
 * compressed. Throws [NotAGuideException] if the content is not a guide or does not reach its end,
 * and passes on what [source] throws.
 */
fun parseXmltv(source: BufferedSource): Sequence<GuideEntry> = sequence {
    try {
        val parser = Xml.newPullParser()
        // Some guides use a prefix they never declare.
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        // The document type is skipped: nothing it names is loaded, and nothing it declares is
        // ever expanded.
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(xmlStream(uncompressed(source)), null)

        while (parser.next() != XmlPullParser.START_TAG) {
            if (parser.eventType == XmlPullParser.END_DOCUMENT) throw NotAGuideException()
        }
        if (parser.name != "tv") throw NotAGuideException()
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG ->
                    if (parser.depth == 2 && parser.name == "programme") readProgramme(parser)?.let { yield(it) }
                XmlPullParser.END_TAG -> if (parser.depth == 1) return@sequence
                XmlPullParser.END_DOCUMENT -> throw NotAGuideException()
            }
        }
    } catch (e: XmlPullParserException) {
        throw NotAGuideException()
    } catch (e: RuntimeException) {
        // The parser is not prepared for every kind of broken text.
        throw NotAGuideException()
    }
}.constrainOnce()

private val gzipStart = "1f8b".decodeHex()

/** Goes by the content, because names and headers are often wrong about it. */
private fun uncompressed(source: BufferedSource): BufferedSource =
    if (source.rangeEquals(0, gzipStart)) GzipSource(source).buffer() else source

/** Reads up to the end of the program, whatever is in it. */
private fun readProgramme(parser: XmlPullParser): GuideEntry? {
    val channel = parser.getAttributeValue(null, "channel")?.let(::guideId)
    val start = parser.getAttributeValue(null, "start")?.let(::parseTime)
    val stop = parser.getAttributeValue(null, "stop")?.let(::parseTime)
    val depth = parser.depth
    var title = ""
    while (parser.next() != XmlPullParser.END_TAG || parser.depth > depth) {
        when (parser.eventType) {
            XmlPullParser.START_TAG ->
                if (title.isEmpty() && parser.depth == depth + 1 && parser.name == "title") title = readText(parser)
            XmlPullParser.END_DOCUMENT -> throw NotAGuideException()
        }
    }
    return if (channel == null || start == null || title.isEmpty()) null else GuideEntry(channel, start, stop, title)
}

private fun readText(parser: XmlPullParser): String {
    val depth = parser.depth
    val text = StringBuilder()
    while (parser.next() != XmlPullParser.END_TAG || parser.depth > depth) {
        when (parser.eventType) {
            XmlPullParser.TEXT -> text.append(parser.text)
            XmlPullParser.END_DOCUMENT -> throw NotAGuideException()
        }
    }
    return text.trim().toString()
}

/**
 * Reads `yyyyMMddHHmm` with or without seconds, then nothing (UTC), `Z`, `+0100` or `+01:00`.
 * Returns null for anything else. By hand, because a guide has hundreds of thousands of them.
 */
private fun parseTime(text: String): Long? {
    val time = text.trim()
    val digits = time.indexOfFirst { it !in '0'..'9' }.let { if (it < 0) time.length else it }
    if (digits != 14 && digits != 12) return null
    fun number(from: Int, to: Int) = time.substring(from, to).toInt()
    val offset = parseOffset(time.substring(digits).trim()) ?: return null
    return try {
        LocalDateTime.of(
            number(0, 4), number(4, 6), number(6, 8),
            number(8, 10), number(10, 12), if (digits == 14) number(12, 14) else 0,
        ).toEpochSecond(offset) * 1_000
    } catch (e: DateTimeException) {
        null
    }
}

private fun parseOffset(text: String): ZoneOffset? {
    if (text.isEmpty() || text == "Z" || text == "+0000") return ZoneOffset.UTC
    val digits = text.drop(1).let { if (it.length == 5 && it[2] == ':') it.removeRange(2, 3) else it }
    if (text[0] !in "+-" || digits.length != 4 || digits.any { it !in '0'..'9' }) return null
    val sign = if (text[0] == '-') -1 else 1
    return try {
        ZoneOffset.ofHoursMinutes(sign * digits.take(2).toInt(), sign * digits.drop(2).toInt())
    } catch (e: DateTimeException) {
        null
    }
}

private fun xmlStream(source: BufferedSource): InputStream {
    // Two bytes for each character, which only the parser can tell apart.
    if (wideStarts.any { source.rangeEquals(0, it) }) return source.inputStream()
    skipToContent(source)
    // Turned down before it is parsed: text without a tag would be held in memory whole.
    if (!source.rangeEquals(0, tagStart)) throw NotAGuideException()
    return AmpersandFilter(source)
}

private val wideStarts = listOf("feff", "fffe", "003c", "3c00").map { it.decodeHex() }

private const val CHUNK = 8_192L
private const val LONGEST_REFERENCE = 10
private const val MAX_CODE_POINT = 0x10FFFF
private const val AMPERSAND = '&'.code.toByte()

private val tagStart = "<".encodeUtf8()
private val special = "&<".encodeUtf8()
private val escapedAmpersand = "&amp;".encodeUtf8()
private val space = "&nbsp;".encodeUtf8()
private val numericSpace = "&#160;".encodeUtf8()
private val dataStart = "<![CDATA[".encodeUtf8()
private val dataEnd = "]]>".encodeUtf8()
private val commentStart = "<!--".encodeUtf8()
private val commentEnd = "-->".encodeUtf8()

/** Always known, without being declared. */
private val knownNames = setOf("amp", "lt", "gt", "quot", "apos")

/**
 * Escapes each `&` that does not begin a reference every parser knows, so that `&copy;` or a plain
 * `&` is shown as it is written instead of ending the import. For encodings that contain ASCII.
 */
private class AmpersandFilter(private val source: BufferedSource) : InputStream() {
    private val ready = Buffer()

    /** What ends the section being copied unchanged, or null outside of one. */
    private var sectionEnd: ByteString? = null

    override fun read(): Int = if (fill()) ready.readByte().toInt() and 0xff else -1

    override fun read(b: ByteArray, off: Int, len: Int): Int = when {
        len == 0 -> 0
        fill() -> ready.read(b, off, len)
        else -> -1
    }

    private fun fill(): Boolean {
        if (!ready.exhausted()) return true
        while (ready.size < CHUNK && !source.exhausted()) {
            val end = sectionEnd
            if (end != null) copySection(end) else copyText()
        }
        return !ready.exhausted()
    }

    private fun copySection(end: ByteString) {
        val at = if (source.request(end.size.toLong())) source.buffer.indexOf(end) else -1
        when {
            at >= 0 -> {
                copy(at + end.size)
                sectionEnd = null
            }
            // The last bytes could be the beginning of the end.
            source.buffer.size >= end.size -> copy(source.buffer.size - end.size + 1)
            else -> copy(source.buffer.size)
        }
    }

    private fun copyText() {
        val at = source.buffer.indexOfElement(special)
        when {
            at < 0 -> copy(source.buffer.size)
            at > 0 -> copy(at)
            source.buffer[0] == AMPERSAND -> copyReference()
            source.rangeEquals(0, dataStart) -> beginSection(dataStart, dataEnd)
            source.rangeEquals(0, commentStart) -> beginSection(commentStart, commentEnd)
            else -> copy(1)
        }
    }

    private fun beginSection(start: ByteString, end: ByteString) {
        copy(start.size.toLong())
        sectionEnd = end
    }

    private fun copyReference() {
        if (source.rangeEquals(0, space)) {
            source.skip(space.size.toLong())
            ready.write(numericSpace)
            return
        }
        source.request(LONGEST_REFERENCE.toLong())
        val end = source.buffer.indexOf(';'.code.toByte(), 0, minOf(source.buffer.size, LONGEST_REFERENCE.toLong()))
        if (end > 0 && isKnown(source.buffer.snapshot(end.toInt()).utf8().substring(1))) {
            copy(end + 1)
        } else {
            source.skip(1)
            ready.write(escapedAmpersand)
        }
    }

    private fun isKnown(name: String): Boolean {
        if (!name.startsWith('#')) return name in knownNames
        val code = if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
        return code != null && code in 1..MAX_CODE_POINT
    }

    private fun copy(count: Long) = ready.write(source.buffer, count)
}
