package io.github.ensarhamzic.breeze.data.xtream

import okio.Buffer

private const val LIMIT = 1024L * 1024

private const val QUOTE = '"'.code.toByte()
private const val BACKSLASH = '\\'.code.toByte()

/** Stops an answer that should be small, whatever is in it. */
internal class AnswerLimit(private val limit: Long = LIMIT) {
    private var total = 0L

    fun check(@Suppress("UNUSED_PARAMETER") buffer: Buffer, added: Long) {
        total += added
        if (total > limit) throw LoadException(LoadError.NOT_A_PLAYLIST)
    }
}

/**
 * Stops a list of any length when one string, name, number or blank space in it is too long, because
 * a reader holds each of those in memory whole, even one it skips. It looks at the bytes where they
 * are and copies nothing.
 *
 * The size of the buffer would not tell: a reader takes text with escapes out of it bit by bit.
 */
internal class TokenLimit {
    private val cursor = Buffer.UnsafeCursor()
    private var length = 0L
    private var inString = false
    private var escaped = false

    /** The last [added] bytes of [buffer] are new. */
    fun check(buffer: Buffer, added: Long) {
        buffer.readUnsafe(cursor).use {
            cursor.seek(buffer.size - added)
            do {
                scan(cursor.data!!, cursor.start, cursor.end)
            } while (cursor.next() != -1)
        }
        if (length > LIMIT) throw LoadException(LoadError.NOT_A_PLAYLIST)
    }

    private fun scan(data: ByteArray, start: Int, end: Int) {
        // Kept in local variables, because this runs for every byte of tens of megabytes.
        var length = length
        var inString = inString
        var escaped = escaped
        for (i in start until end) {
            val byte = data[i]
            length++
            if (inString) {
                when {
                    escaped -> escaped = false
                    byte == BACKSLASH -> escaped = true
                    byte == QUOTE -> {
                        inString = false
                        length = 0
                    }
                }
            } else {
                when (byte.toInt().toChar()) {
                    '"' -> {
                        inString = true
                        length = 0
                    }
                    ',', ':', '{', '}', '[', ']' -> length = 0
                }
            }
        }
        this.length = length
        this.inString = inString
        this.escaped = escaped
    }
}
