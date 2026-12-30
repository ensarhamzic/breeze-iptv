package io.github.ensarhamzic.breeze.data.m3u

import io.github.ensarhamzic.breeze.data.db.ItemType
import java.io.IOException
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

private const val LIVE_URL = "http://example.test:8080/demo/secret/1.ts"

private fun parse(text: String) = parseM3u(Buffer().writeUtf8(text)).toList()

private fun media(text: String) = parse(text).filterIsInstance<M3uEntry.Media>()

private fun entry(info: String, url: String = LIVE_URL) = media("#EXTINF:$info\n$url\n").single()

/** Hands out the chunks one read at a time, then asks [atEnd] for more. */
private class ChunkedSource(vararg chunks: String, private val atEnd: () -> String?) : Source {
    private val pending = ArrayDeque(chunks.toList())
    var closed = false

    override fun read(sink: Buffer, byteCount: Long): Long {
        val chunk = pending.removeFirstOrNull() ?: atEnd() ?: return -1
        val bytes = chunk.encodeToByteArray()
        sink.write(bytes)
        return bytes.size.toLong()
    }

    override fun timeout() = Timeout.NONE

    override fun close() {
        closed = true
    }
}

class M3uParserTest {
    @Test
    fun name_with_comma_and_uppercase_attribute() {
        val item = entry("-1 tvg-ID=\"a.b\" group-title=\"News, Sport\",Red, White")

        assertEquals("a.b", item.epgId)
        assertEquals("Red, White", item.name)
        assertEquals("News, Sport", item.group)
    }

    @Test
    fun reads_a_whole_entry() {
        val entries = parse(
            "#EXTM3U\n" +
                "#EXTINF:-1 tvg-ID=\"one.hr\" tvg-name=\"EX YU: One, HD\" " +
                "tvg-logo=\"https://example.test/a.png\" group-title=\"EXYU\",EX YU: One, HD\n" +
                "$LIVE_URL\n",
        )

        assertEquals(
            listOf(
                M3uEntry.Header(null),
                M3uEntry.Media(
                    ItemType.LIVE, "EX YU: One, HD", "EXYU", "https://example.test/a.png",
                    "one.hr", LIVE_URL, null,
                ),
            ),
            entries,
        )
    }

    @Test
    fun splits_types_by_url() {
        fun type(url: String) = entry("-1,X", url).type

        assertEquals(ItemType.MOVIE, type("http://example.test:8080/movie/demo/secret/1.mkv"))
        assertEquals(ItemType.MOVIE, type("http://example.test:8080/MOVIE/demo/secret/1.mkv"))
        assertEquals(ItemType.LIVE, type(LIVE_URL))
        assertEquals(ItemType.LIVE, type("http://example.test:8080/live.ts?from=/movie/"))
        assertEquals(ItemType.LIVE, type("http://example.test:8080/live.ts?from=/series/"))
        assertEquals(
            ItemType.SERIES,
            entry("-1,Dark S01E02", "http://example.test:8080/Series/demo/secret/1.mkv").type,
        )
    }

    @Test
    fun groups_episode() {
        fun part(name: String) =
            entry("-1,$name", "http://example.test:8080/series/demo/secret/1.mkv").series

        val expected = SeriesPart("Dark (2017)", 1, 2)
        assertEquals(expected, part("Dark (2017) S01 E02"))
        assertEquals(expected, part("Dark (2017) S01E02"))
        assertEquals(expected, part("Dark (2017) s1 e2"))
        assertEquals(expected, part("Dark (2017) S01 E02 - Lies"))
        assertEquals(expected, part("Dark (2017) S01E02 Lies"))
    }

    @Test
    fun strips_separators_from_the_series_title() {
        fun item(name: String) = entry("-1,$name", "http://example.test:8080/series/demo/secret/1.mkv")

        for (name in listOf("Dark - S01 E02", "Dark | S01E02", "Dark: S01E02", "Dark \u2013 S01E02", "Dark \u2014 | S01E02")) {
            assertEquals(name, "Dark", item(name).series?.title)
        }
        assertEquals("Dark (2017)", item("Dark (2017) S01 E02").series?.title)
        assertEquals("Dark.", item("Dark. S01 E02").series?.title)

        val bare = item("- S01 E02")
        assertEquals(ItemType.MOVIE, bare.type)
        assertNull(bare.series)
    }

    @Test
    fun series_url_without_number_is_a_movie() {
        for (name in listOf("Dark (2017)", "S01E02", "Dark S01E02x")) {
            val item = entry("-1,$name", "http://example.test:8080/series/demo/secret/1.mkv")

            assertEquals(name, ItemType.MOVIE, item.type)
            assertNull(name, item.series)
        }
    }

    @Test
    fun accepts_crlf_bom_and_missing_header() {
        val body = "#EXTINF:0,One\r\n$LIVE_URL\r\n"
        for (text in listOf("#EXTM3U\r\n$body", "\uFEFF#EXTM3U\r\n$body", "\uFEFF$body", "\r\n \n$body", body)) {
            val item = media(text).single()

            assertEquals("One", item.name)
            assertEquals(LIVE_URL, item.url)
        }
    }

    @Test
    fun skips_entry_without_url() {
        val items = media("#EXTINF:-1,Lost\n#EXTINF:-1,Kept\n\n$LIVE_URL\n#EXTINF:-1,--- END ---\n")

        assertEquals(listOf("Kept"), items.map { it.name })
    }

    @Test
    fun an_entry_that_ends_without_a_line_break_means_cut_off() {
        for (end in listOf("#EXTINF:-1,Cut off", "#EXTINF:-1 tvg-id=\"on", "#EXTINF:-1,Cut off\n#EXTGRP:Ki")) {
            val entries = parseM3u(Buffer().writeUtf8("#EXTINF:-1,One\n$LIVE_URL\n$end")).iterator()

            assertEquals("One", (entries.next() as M3uEntry.Media).name)
            assertThrows(CutOffException::class.java) { entries.forEach {} }
        }
    }

    @Test
    fun skips_other_directives_and_takes_group_from_extgrp() {
        fun group(info: String) = media(
            "#EXTINF:$info\n#EXTVLCOPT:http-user-agent=x\n#EXTGRP:Kids\n$LIVE_URL\n",
        ).single().group

        assertEquals("Kids", group("-1,One"))
        assertEquals("News", group("-1 group-title=\"News\",One"))
    }

    @Test
    fun drops_embedded_image_logo() {
        val image = "data:image/png;base64," + "iVBORw0KGgo/+=".repeat(100_000)

        val item = entry("-1 tvg-logo=\"$image\" group-title=\"A\",One")

        assertNull(item.logo)
        assertEquals("One", item.name)
        assertEquals("A", item.group)
        assertEquals(LIVE_URL, item.url)
    }

    @Test
    fun falls_back_to_tvg_name_then_last_path_segment() {
        assertEquals("Backup", entry("-1 tvg-name=\"Backup\",").name)
        assertEquals("7.ts", entry("-1,", "http://example.test:8080/demo/secret/7.ts?token=secret").name)
        assertEquals("get.php", entry("-1", "http://example.test:8080/get.php?password=secret").name)
        assertEquals("", entry("-1", "http://example.test:8080/get.php?password=a/secret").name)
        assertEquals("", entry("-1,", "http://demo:secret@example.test:8080?password=secret").name)
        assertEquals("", entry("-1,", "http://example.test:8080/demo/secret/").name)
    }

    @Test
    fun never_names_an_entry_after_a_login() {
        val urls = listOf(
            "http://example.test:8080/live/demo/se#cret/1.ts",
            "http://example.test:8080/live/demo/se?cret/1.ts",
            "http://example.test:8080/live/demo/se.cr?et/1.ts",
            "http://example.test:8080/demo/secret",
            "http://demo:se#cret@example.test:8080",
            "demo:secret@example.test",
            "http://example.test:8080/demo/secret@example.test",
        )

        for (url in urls) assertEquals(url, "", entry("-1,", url).name)
    }

    @Test
    fun names_an_entry_after_a_file_or_an_id() {
        assertEquals("12345", entry("-1,", "http://example.test:8080/demo/secret/12345").name)
        assertEquals("film.mkv", entry("-1,", "http://example.test:8080/movie/demo/secret/film.mkv").name)
    }

    @Test
    fun quote_and_comma_inside_a_value_stay_out_of_the_name() {
        val item = entry(
            "-1 tvg-name=\"A \"B\", C\" tvg-logo=\"http://example.test/a.png?password=secret\" " +
                "group-title=\"X\",A",
        )

        assertEquals("A", item.name)
        assertEquals("X", item.group)
        assertEquals("http://example.test/a.png?password=secret", item.logo)
    }

    @Test
    fun keeps_quotes_inside_values_and_names() {
        val item = entry("-1 group-title=\"The \"Best\" TV\",The \"Best\", Ever")

        assertEquals("The \"Best\" TV", item.group)
        assertEquals("The \"Best\", Ever", item.name)
    }

    @Test
    fun finds_the_name_after_an_unclosed_quote() {
        val item = entry("-1 tvg-id=\"a.b\" group-title=\"News,One")

        assertEquals("One", item.name)
        assertEquals("a.b", item.epgId)
    }

    @Test
    fun reads_guide_url_from_header() {
        for (attribute in listOf("url-tvg", "x-tvg-url", "X-TVG-URL")) {
            val entries = parse("#EXTM3U $attribute=\"http://example.test:8080/guide.xml\"\n")

            assertEquals(listOf(M3uEntry.Header("http://example.test:8080/guide.xml")), entries)
        }
    }

    @Test
    fun header_without_entries_is_an_empty_playlist() {
        assertEquals(listOf(M3uEntry.Header(null)), parse("#EXTM3U\n"))
    }

    @Test
    fun missing_group_becomes_empty() {
        val item = entry("-1,One")

        assertEquals("", item.group)
        assertNull(item.logo)
        assertNull(item.epgId)
    }

    @Test
    fun rejects_html_page() {
        for (text in listOf("<html>\n<body>demo secret</body>", "{\"user\":\"demo\"}", "", " \r\n\n", "\uFEFF")) {
            val error = assertThrows(NotAPlaylistException::class.java) { parse(text) }

            assertEquals("Not a playlist", error.message)
        }
    }

    @Test
    fun rejects_other_content_without_reading_it_all() {
        var reads = 0
        val source = ChunkedSource("<html>") {
            check(++reads < 100) { "read on past the first character" }
            "x".repeat(8192)
        }

        assertThrows(NotAPlaylistException::class.java) { parseM3u(source.buffer()).forEach {} }
    }

    @Test
    fun reads_only_as_far_as_asked_and_leaves_the_source_open() {
        var number = 0
        val source = ChunkedSource {
            check(++number < 10_000) { "read far ahead" }
            "#EXTINF:-1,Channel $number\n$LIVE_URL\n"
        }

        val first = parseM3u(source.buffer()).first() as M3uEntry.Media

        assertEquals("Channel 1", first.name)
        assertEquals(false, source.closed)
    }

    @Test
    fun passes_on_a_dropped_connection() {
        val dropped = IOException("connection reset")
        val source = ChunkedSource("#EXTINF:-1,One\n$LIVE_URL\n#EXTINF:-1,Tw") { throw dropped }
        val entries = parseM3u(source.buffer()).iterator()

        assertEquals("One", (entries.next() as M3uEntry.Media).name)
        assertSame(dropped, assertThrows(IOException::class.java) { entries.forEach {} })
    }

    @Test
    fun a_channel_says_how_to_watch_what_is_over() {
        val item = entry("-1 catchup=\"append\" catchup-days=\"3\" catchup-source=\"?utc={utc}&lutc={lutc}\",One")
        assertEquals(M3uCatchup("append", "3", "?utc={utc}&lutc={lutc}"), item.catchup)
        assertEquals("One", item.name)
        assertEquals(M3uCatchup("shift", null, null), entry("-1 catchup-type=\"shift\",One").catchup)
        assertEquals(M3uCatchup("fs", "2", null), entry("-1 catchup=fs catchup-days=2,One").catchup)
        assertNull(entry("-1 catchup-days=\"3\",One").catchup)
        assertNull(entry("-1 catchup=\"shift\",Film", "http://example.test:8080/movie/demo/secret/1.mkv").catchup)
    }

    @Test
    fun the_list_can_say_it_for_all_channels() {
        fun first(header: String, info: String) = media("#EXTM3U $header\n#EXTINF:-1 $info,One\n$LIVE_URL\n").single().catchup
        val all = "catchup=\"append\" catchup-days=\"7\" catchup-source=\"?utc={utc}\""
        assertEquals(M3uCatchup("append", "7", "?utc={utc}"), first(all, ""))
        assertEquals(M3uCatchup("append", "2", "?utc={utc}"), first(all, "catchup-days=\"2\""))
        assertEquals(M3uCatchup("append", "7", "&t={utc}"), first(all, "catchup-source=\"&t={utc}\""))
        // The address of another kind says nothing about this one.
        assertEquals(M3uCatchup("shift", "7", null), first(all, "catchup=\"shift\""))
        assertNull(first("url-tvg=\"http://example.test/g.xml\"", ""))
    }

    @Test
    fun catch_up_is_never_said_aloud() {
        val text = entry("-1 catchup=\"default\" catchup-source=\"http://example.test/demo/secret/{utc}\",One")
        assertEquals(false, "secret" in text.toString() || "secret" in text.catchup.toString())
    }
}
