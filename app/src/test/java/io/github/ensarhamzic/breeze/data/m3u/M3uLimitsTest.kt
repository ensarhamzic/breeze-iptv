package io.github.ensarhamzic.breeze.data.m3u

import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import okio.BufferedSink
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val KB = 1024
private const val MB = 1024 * KB

private const val NEXT = "#EXTINF:-1 group-title=\"News\",Next\nhttp://example.test:8080/2.ts\n"

/** What happens to lists that no honest server sends. */
class M3uLimitsTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private val client = M3uClient(http)

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    private fun parse(text: String) = parseM3u(Buffer().writeUtf8(text)).toList()

    private fun media(text: String) = parse(text).filterIsInstance<M3uEntry.Media>()

    /** Repeats [piece] until the client hangs up, but at most [limit] bytes. */
    private class Endless(private val start: String, private val piece: String, private val limit: Long) :
        MockResponseBody {
        override val contentLength = -1L
        val sent = AtomicLong()
        val ended = CountDownLatch(1)

        override fun writeTo(sink: BufferedSink) {
            try {
                sink.writeUtf8(start)
                val chunk = piece.repeat(8 * KB / piece.length)
                while (sent.get() < limit) {
                    sink.writeUtf8(chunk).flush()
                    sent.addAndGet(chunk.length.toLong())
                }
            } catch (e: IOException) {
                // Hung up.
            } finally {
                ended.countDown()
            }
        }
    }

    private fun checkGivesUpOn(start: String, piece: String) {
        val body = Endless(start, piece, limit = 64L * MB)
        server.enqueue(MockResponse.Builder().body(body).build())

        val error = assertThrows(LoadException::class.java) {
            runBlocking { client.check(server.url("/list.m3u").toString()) }
        }

        assertEquals(LoadError.NOT_A_PLAYLIST, error.error)
        assertEquals(0, http.dispatcher.runningCallsCount())
        assertTrue("the server noticed", body.ended.await(5, TimeUnit.SECONDS))
        // What is on its way when the client stops counts as sent too.
        assertTrue("sent ${body.sent}", body.sent.get() < 16L * MB)
    }

    @Test fun check_gives_up_on_endless_comments() = checkGivesUpOn("#EXTM3U\n", "# still nothing\n")

    @Test fun check_gives_up_on_an_endless_line() = checkGivesUpOn("#EXTM3U\n#", "x")

    @Test fun check_gives_up_on_endless_blank_space() = checkGivesUpOn("", " \n")

    @Test fun check_accepts_an_entry_within_the_limit() {
        val comments = "# a long introduction\n".repeat(1000 * KB / 22)
        server.enqueue(MockResponse.Builder().body("#EXTM3U\n$comments$NEXT").build())

        runBlocking { client.check(server.url("/list.m3u").toString()) }
    }

    /** Sends [start], then [length] times 'x', then [end], and notes how much waits in the parser's buffer. */
    private class LongLine(start: String, private val length: Long, end: String) : Source {
        private val before = Buffer().writeUtf8(start)
        private val after = Buffer().writeUtf8(end)
        private val filler = ByteArray(8 * KB) { 'x'.code.toByte() }
        private var written = 0L
        var mostHeld = 0L
            private set

        override fun read(sink: Buffer, byteCount: Long): Long {
            mostHeld = maxOf(mostHeld, sink.size)
            if (!before.exhausted()) return before.read(sink, byteCount)
            if (written < length) {
                val count = minOf(byteCount, length - written, filler.size.toLong())
                sink.write(filler, 0, count.toInt())
                written += count
                return count
            }
            return after.read(sink, byteCount)
        }

        override fun timeout() = Timeout.NONE

        override fun close() = Unit
    }

    @Test fun a_line_without_end_is_not_held_in_memory() {
        val endings = listOf("\n$NEXT" to listOf("Next"), "" to emptyList())
        for (start in listOf("#EXTM3U\n#", "#EXTM3U\n#EXTINF:-1,", "#EXTM3U\n#EXTINF:-1,One\nhttp://example.test/")) {
            for ((end, names) in endings) {
                val source = LongLine(start, 40L * MB, end)

                val found = ArrayList<String>()
                val read = runCatching {
                    parseM3u(source.buffer()).filterIsInstance<M3uEntry.Media>().forEach { found += it.name }
                }

                assertEquals(start, names, found)
                val isCut = end.isEmpty() && start.endsWith("#EXTINF:-1,")
                assertEquals(start, isCut, read.exceptionOrNull() is CutOffException)
                assertEquals(start, isCut, read.isFailure)
                assertTrue("held ${source.mostHeld}", source.mostHeld <= 128 * KB)
            }
        }
    }

    @Test fun a_long_info_line_loses_only_what_is_in_its_middle() {
        val image = "data:image/png;base64," + "A".repeat(100 * KB)

        val (long, next) = media(
            "#EXTINF:-1 tvg-id=\"one.hr\" group-title=\"Kids\" tvg-name=\"One\" tvg-logo=\"$image\",Shown\n" +
                "http://example.test:8080/1.ts\n$NEXT",
        )

        assertEquals(listOf("one.hr", "Kids", "Shown", null), long.run { listOf(epgId, group, name, logo) })
        assertEquals("http://example.test:8080/1.ts", long.url)
        assertEquals(listOf("Next", "News"), listOf(next.name, next.group))
    }

    @Test fun a_name_that_is_lost_is_taken_from_the_attribute() {
        val (long) = media("#EXTINF:-1 tvg-name=\"One\" tvg-logo=\"${"a".repeat(100 * KB)}\nhttp://e/1.ts\n$NEXT")

        assertEquals("One", long.name)
    }

    @Test fun a_long_name_is_cut() {
        val (long, next) = media("#EXTINF:-1,${"n".repeat(100 * KB)}\nhttp://example.test:8080/1.ts\n$NEXT")

        assertEquals("n".repeat(60 * KB - "#EXTINF:-1,".length), long.name)
        assertEquals("Next", next.name)
    }

    @Test fun a_value_without_quotes_is_dropped_if_it_is_cut() {
        val (long) = media("#EXTINF:-1 tvg-id=one tvg-logo=http://e/${"a".repeat(100 * KB)}\nhttp://e/1.ts\n$NEXT")

        assertEquals("one", long.epgId)
        assertNull(long.logo)
    }

    @Test fun an_entry_with_a_long_address_is_skipped() {
        val entries = media("#EXTINF:-1,One\nhttp://example.test:8080/${"a".repeat(100 * KB)}\n$NEXT")

        assertEquals(listOf("Next"), entries.map { it.name })
    }

    @Test fun the_cut_can_go_through_a_character() {
        for (offset in 0..4) {
            val start = "#EXTINF:-1," + "n".repeat(60 * KB - 11 - offset)

            val entries = media("$start\uD83D\uDCFA\u0161\u0161${"\u0161".repeat(8 * KB)}\nhttp://example.test:8080/1.ts\n$NEXT")

            assertEquals(2, entries.size)
            assertTrue(entries.first().name.startsWith("nnn"))
        }
    }

    @Test fun a_line_at_the_limit_is_whole() {
        for (ending in listOf("\n", "\r\n")) {
            val address = "http://example.test:8080/".padEnd(64 * KB - (ending.length - 1), 'a')

            assertEquals(listOf(address, "http://example.test:8080/2.ts"), media("#EXTINF:-1,One$ending$address$ending$NEXT").map { it.url })
            assertEquals(address, media("#EXTINF:-1,One$ending$address").single().url)
        }
    }
}
