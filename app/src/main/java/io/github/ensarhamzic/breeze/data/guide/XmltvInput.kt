package io.github.ensarhamzic.breeze.data.guide

import io.github.ensarhamzic.breeze.data.skipToContent
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import okio.Buffer
import okio.BufferedSource
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import okio.Source
import okio.Timeout
import okio.buffer

/**
 * What the XML parser gets to see of a guide: uncompressed, and with every part that the parser
 * would hold in memory limited in length. [encoding] is null if the parser has to find out.
 */
internal class XmltvInput(source: BufferedSource) : AutoCloseable {
    private val gzip = if (source.rangeEquals(0, gzipStart)) GzipMembers(source) else null
    val encoding: String?
    val stream: InputStream

    init {
        val content = gzip?.buffer() ?: source
        val wide = wideStarts.firstOrNull { content.rangeEquals(0, it.first) }?.second
        encoding = if (wide == null) null else "UTF-8"
        val text = if (wide == null) content else InUtf8(content, wide).buffer()
        skipToContent(text)
        // Turned down before it is parsed: text without a tag is not a guide.
        if (!text.rangeEquals(0, tagStart)) throw NotAGuideException()
        stream = XmlFilter(text, keepDeclaration = wide == null)
    }

    /** Leaves the source open. */
    override fun close() {
        gzip?.close()
    }
}

/** By the content, because names and headers are often wrong about it. */
private val gzipStart = "1f8b".decodeHex()

/** With the only method there is, so that other bytes after the end are not taken for a member. */
private val memberStart = "1f8b08".decodeHex()

private val wideStarts = listOf(
    "feff" to Charsets.UTF_16BE,
    "fffe" to Charsets.UTF_16LE,
    "003c" to Charsets.UTF_16BE,
    "3c00" to Charsets.UTF_16LE,
).map { (start, charset) -> start.decodeHex() to charset }

/**
 * Uncompresses a gzip file, which can have several members one after another. Bytes after the last
 * one are ignored. Okio's GzipSource reads only one and fails if anything follows, and what
 * java.util.zip.GZIPInputStream does with it depends on how much happens to have arrived.
 */
private class GzipMembers(private val source: BufferedSource) : Source {
    private val inflater = Inflater(true)
    private val checksum = CRC32()
    private val cursor = Buffer.UnsafeCursor()
    private val content = ByteArray(8_192)
    private var inMember = false
    private var size = 0

    init {
        if (!source.rangeEquals(0, memberStart)) throw IOException("Unknown gzip method")
    }

    override fun read(sink: Buffer, byteCount: Long): Long {
        while (true) {
            if (!inMember) {
                if (!source.rangeEquals(0, memberStart)) return -1
                startMember()
            }
            val count = inflate(minOf(byteCount, content.size.toLong()).toInt())
            if (count > 0) {
                checksum.update(content, 0, count)
                size += count
                sink.write(content, 0, count)
                return count.toLong()
            }
            if (inflater.finished()) endMember()
        }
    }

    /** Takes exactly the bytes that were used from [source], so that the next member is still there. */
    private fun inflate(limit: Int): Int {
        val more = source.request(1)
        var given = 0
        val count = source.buffer.readUnsafe(cursor).use {
            if (more) {
                given = it.seek(0)
                inflater.setInput(it.data!!, it.start, given)
            }
            try {
                inflater.inflate(content, 0, limit)
            } catch (e: DataFormatException) {
                throw IOException("Damaged gzip data")
            }
        }
        val used = if (more) given - inflater.remaining else 0
        source.skip(used.toLong())
        if (count == 0 && used == 0 && !inflater.finished()) throw EOFException()
        return count
    }

    private fun startMember() {
        source.skip(memberStart.size.toLong())
        val flags = source.readByte().toInt()
        source.skip(6)
        if (flags and 4 != 0) source.skip(source.readShortLe().toLong() and 0xffff)
        // The name of the file and a comment.
        if (flags and 8 != 0) skipText()
        if (flags and 16 != 0) skipText()
        if (flags and 2 != 0) source.skip(2)
        inflater.reset()
        checksum.reset()
        size = 0
        inMember = true
    }

    private fun endMember() {
        if (source.readIntLe() != checksum.value.toInt() || source.readIntLe() != size) {
            throw IOException("Damaged gzip data")
        }
        inMember = false
    }

    private fun skipText() {
        while (source.readByte() != 0.toByte()) continue
    }

    override fun timeout(): Timeout = source.timeout()

    override fun close() = inflater.end()
}

/** Text with two bytes for each character, in an encoding that contains ASCII. */
private class InUtf8(source: BufferedSource, charset: Charset) : Source {
    private val reader = InputStreamReader(source.inputStream(), charset)
    private val timeout = source.timeout()
    private val characters = CharArray(4_096)
    private val ready = Buffer()
    private val writer = ready.outputStream().writer()

    override fun read(sink: Buffer, byteCount: Long): Long {
        while (ready.exhausted()) {
            val count = reader.read(characters)
            if (count < 0) return -1
            writer.write(characters, 0, count)
            writer.flush()
        }
        return ready.read(sink, byteCount)
    }

    override fun timeout() = timeout

    override fun close() = reader.close()
}

private const val CHUNK = 8_192L

/** How much is kept of one text or attribute value. */
private const val MAX_LENGTH = 65_536L

/** Set once something was left out. Before that a last character may go over the limit. */
private const val FULL = MAX_LENGTH + 3

/** A tag this long cannot be shortened without breaking it. */
private const val MAX_TAG = 1_048_576L
private const val MAX_DECLARATION = 1_024L
private const val LONGEST_REFERENCE = 10L
private const val MAX_CODE_POINT = 0x10FFFF

private val tagStart = "<".encodeUtf8()
private val inText = "&<".encodeUtf8()
private val inTag = "\"'>".encodeUtf8()
private val inDocumentType = "\"'[]<>".encodeUtf8()
private val afterDoubleQuote = "\"&".encodeUtf8()
private val afterSingleQuote = "'&".encodeUtf8()
private val doubleQuote = "\"".encodeUtf8()
private val singleQuote = "'".encodeUtf8()
private val escapedAmpersand = "&amp;".encodeUtf8()
private val space = "&nbsp;".encodeUtf8()
private val numericSpace = "&#160;".encodeUtf8()
private val dataStart = "<![CDATA[".encodeUtf8()
private val dataEnd = "]]>".encodeUtf8()
private val commentStart = "<!--".encodeUtf8()
private val commentEnd = "-->".encodeUtf8()
private val instructionStart = "<?".encodeUtf8()
private val instructionEnd = "?>".encodeUtf8()
private val declarationStart = "<?xml".encodeUtf8()
private val documentTypeStart = "<!DOCTYPE".encodeUtf8()

/** Always known, without being declared. */
private val knownNames = setOf("amp", "lt", "gt", "quot", "apos")

/**
 * Passes XML on with these changes, and never holds more than a few kilobytes itself:
 * - A text or attribute value ends after [MAX_LENGTH] bytes, and the rest of it is left out.
 * - Comments, processing instructions and the document type are left out, so nothing is ever
 *   declared or loaded.
 * - Each `&` that does not begin a reference every parser knows is escaped, so that `&copy;` or a
 *   plain `&` is shown as it is written instead of ending the import.
 *
 * For encodings that contain ASCII.
 */
private class XmlFilter(private val source: BufferedSource, keepDeclaration: Boolean) : InputStream() {
    private enum class Section { TEXT, DATA, TAG, VALUE }

    private val input = source.buffer
    private val ready = Buffer()
    private var section = Section.TEXT

    /** Of the current text, with all the data sections in it, or of the current value. */
    private var length = 0L
    private var tagLength = 0L
    private var valueEnd = doubleQuote
    private var failure: IOException? = null

    init {
        // It names the encoding.
        if (keepDeclaration && source.rangeEquals(0, declarationStart)) {
            source.request(MAX_DECLARATION)
            val end = input.indexOf(instructionEnd)
            if (end !in 0 until MAX_DECLARATION) throw NotAGuideException()
            copy(end + instructionEnd.size)
        }
    }

    override fun read(): Int = if (fill()) ready.readByte().toInt() and 0xff else -1

    override fun read(b: ByteArray, off: Int, len: Int): Int = when {
        len == 0 -> 0
        fill() -> ready.read(b, off, len)
        else -> -1
    }

    /** A failure of [source] shows only after everything that came before it. */
    private fun fill(): Boolean {
        if (!ready.exhausted()) return true
        failure?.let { throw it }
        try {
            while (ready.size < CHUNK && !source.exhausted()) {
                when (section) {
                    Section.TEXT -> readText()
                    Section.DATA -> readData()
                    Section.TAG -> readTag()
                    Section.VALUE -> readValue()
                }
            }
        } catch (e: IOException) {
            failure = e
            if (ready.exhausted()) throw e
        }
        return !ready.exhausted()
    }

    private fun readText() {
        val at = input.indexOfElement(inText)
        when {
            at != 0L -> keep(if (at < 0) input.size else at)
            input[0] == '&'.code.toByte() -> readReference()
            source.rangeEquals(0, commentStart) -> skipPast(commentStart, commentEnd)
            source.rangeEquals(0, instructionStart) -> skipPast(instructionStart, instructionEnd)
            source.rangeEquals(0, documentTypeStart) -> skipDocumentType()
            source.rangeEquals(0, dataStart) -> {
                copy(dataStart.size.toLong())
                section = Section.DATA
            }
            else -> {
                section = Section.TAG
                tagLength = 0
                copy(1)
            }
        }
    }

    private fun readData() {
        val at = if (source.request(dataEnd.size.toLong())) input.indexOf(dataEnd) else -1
        when {
            at >= 0 -> {
                keep(at)
                copy(dataEnd.size.toLong())
                section = Section.TEXT
            }
            // The last bytes could be the beginning of the end.
            input.size >= dataEnd.size -> keep(input.size - dataEnd.size + 1)
            else -> keep(input.size)
        }
    }

    private fun readTag() {
        val at = input.indexOfElement(inTag)
        if (at != 0L) {
            copy(if (at < 0) input.size else at)
            return
        }
        val next = input[0]
        copy(1)
        length = 0
        if (next == '>'.code.toByte()) {
            section = Section.TEXT
        } else {
            section = Section.VALUE
            valueEnd = if (next == doubleQuote[0]) afterDoubleQuote else afterSingleQuote
        }
    }

    private fun readValue() {
        val at = input.indexOfElement(valueEnd)
        when {
            at != 0L -> keep(if (at < 0) input.size else at)
            input[0] == '&'.code.toByte() -> readReference()
            else -> {
                copy(1)
                section = Section.TAG
            }
        }
    }

    private fun readReference() {
        if (length >= MAX_LENGTH) {
            length = FULL
            input.skip(1)
            return
        }
        source.request(LONGEST_REFERENCE)
        val end = input.indexOf(';'.code.toByte(), 0, minOf(input.size, LONGEST_REFERENCE))
        when {
            source.rangeEquals(0, space) -> replace(space.size, numericSpace)
            end > 0 && isKnown(input.snapshot(end.toInt()).utf8().substring(1)) -> {
                length += end + 1
                copy(end + 1)
            }
            else -> replace(1, escapedAmpersand)
        }
    }

    private fun replace(count: Int, replacement: ByteString) {
        input.skip(count.toLong())
        ready.write(replacement)
        length += replacement.size
        tagLength += replacement.size
    }

    private fun isKnown(name: String): Boolean {
        if (!name.startsWith('#')) return name in knownNames
        val code = if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
        return code != null && code in 1..MAX_CODE_POINT
    }

    /** Copies the next [count] bytes of a text or value as far as there is room for them. */
    private fun keep(count: Long) {
        val kept = minOf(count, maxOf(MAX_LENGTH - length, 0))
        copy(kept)
        length += kept
        var rest = count - kept
        while (rest > 0 && length < FULL) {
            // Never half of a character, which UTF-8 continues with bytes like these.
            if (input[0].toInt() and 0xC0 == 0x80) {
                copy(1)
                length++
                rest--
            } else {
                length = FULL
            }
        }
        input.skip(rest)
    }

    private fun copy(count: Long) {
        if (section == Section.TAG || section == Section.VALUE) {
            tagLength += count
            if (tagLength > MAX_TAG) throw NotAGuideException()
        }
        ready.write(input, count)
    }

    /** Stops at the end of the content if [end] never comes; the parser then misses the rest. */
    private fun skipPast(start: ByteString, end: ByteString) {
        input.skip(start.size.toLong())
        while (source.request(end.size.toLong())) {
            val at = input.indexOf(end)
            if (at >= 0) {
                input.skip(at + end.size)
                return
            }
            input.skip(input.size - end.size + 1)
        }
        input.clear()
    }

    /** Ends at the first `>` that is not in quotes, in a comment or between brackets. */
    private fun skipDocumentType() {
        input.skip(documentTypeStart.size.toLong())
        var inBrackets = false
        while (source.request(1)) {
            val at = input.indexOfElement(inDocumentType)
            if (at != 0L) {
                input.skip(if (at < 0) input.size else at)
                continue
            }
            when {
                source.rangeEquals(0, doubleQuote) -> skipPast(doubleQuote, doubleQuote)
                source.rangeEquals(0, singleQuote) -> skipPast(singleQuote, singleQuote)
                source.rangeEquals(0, commentStart) -> skipPast(commentStart, commentEnd)
                source.rangeEquals(0, instructionStart) -> skipPast(instructionStart, instructionEnd)
                else -> when (input.readByte().toInt().toChar()) {
                    '[' -> inBrackets = true
                    ']' -> inBrackets = false
                    '>' -> if (!inBrackets) return
                }
            }
        }
    }
}
