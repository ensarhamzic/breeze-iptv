package io.github.ensarhamzic.breeze.data.guide

import android.util.Xml
import io.github.ensarhamzic.breeze.data.db.guideId
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneOffset
import okio.BufferedSource
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

private const val MAX_DEPTH = 100
private const val MAX_TITLE = 1_000

/**
 * A program as a guide lists it. [channel] is written like the ids of the channels in the database.
 * Without a [title] it is only good for knowing when the one before it ends.
 */
data class GuideEntry(val channel: String, val start: Long, val stop: Long?, val title: String?)

/** The message never quotes the content, and there is no cause that could. */
class NotAGuideException : Exception("Not a complete XMLTV guide")

/**
 * Reads the programs one at a time as the sequence is consumed, which works only once, and leaves
 * out those without a channel or a valid start. The caller closes [source], which can be
 * compressed. Throws [NotAGuideException] if the content is not a guide or does not reach its end,
 * and passes on what [source] throws.
 */
fun parseXmltv(source: BufferedSource): Sequence<GuideEntry> = sequence {
    try {
        XmltvInput(source).use { input ->
            val parser = Xml.newPullParser()
            // Some guides use a prefix they never declare.
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            // There is no document type left in the input. This makes sure of it.
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            parser.setInput(input.stream, input.encoding)

            while (parser.advance() != XmlPullParser.START_TAG) continue
            if (parser.name != "tv") throw NotAGuideException()
            while (parser.advance() != XmlPullParser.END_TAG || parser.depth > 1) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.depth == 2 && parser.name == "programme") {
                    readProgramme(parser)?.let { yield(it) }
                }
            }
        }
    } catch (e: XmlPullParserException) {
        throw NotAGuideException()
    } catch (e: RuntimeException) {
        // The parser is not prepared for every kind of broken text.
        throw NotAGuideException()
    }
}.constrainOnce()

/** The next tag, text or end of a tag. Throws if the guide ends here, which only `</tv>` may do. */
private fun XmlPullParser.advance(): Int = next().also {
    // The parser remembers every open tag.
    if (it == XmlPullParser.END_DOCUMENT || depth > MAX_DEPTH) throw NotAGuideException()
}

/** Reads up to the end of the program, whatever is in it. */
private fun readProgramme(parser: XmlPullParser): GuideEntry? {
    val channel = parser.getAttributeValue(null, "channel")?.let(::guideId)
    val start = parser.getAttributeValue(null, "start")?.let(::parseTime)
    val stop = parser.getAttributeValue(null, "stop")?.let(::parseTime)
    val depth = parser.depth
    var title = ""
    while (parser.advance() != XmlPullParser.END_TAG || parser.depth > depth) {
        if (parser.eventType == XmlPullParser.START_TAG && parser.depth == depth + 1 &&
            parser.name == "title" && title.isEmpty()
        ) {
            title = readTitle(parser)
        }
    }
    return if (channel == null || start == null) null else GuideEntry(channel, start, stop, title.ifEmpty { null })
}

private fun readTitle(parser: XmlPullParser): String {
    val depth = parser.depth
    val text = StringBuilder()
    while (parser.advance() != XmlPullParser.END_TAG || parser.depth > depth) {
        if (parser.eventType == XmlPullParser.TEXT && text.length < MAX_TITLE) {
            text.append(if (text.isEmpty()) parser.text.trimStart() else parser.text)
        }
    }
    return text.take(MAX_TITLE).trim().toString()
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
