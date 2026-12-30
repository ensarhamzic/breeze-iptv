package io.github.ensarhamzic.breeze.playback

import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SERVER = "http://example.test:8080"
private const val MINUTE = 60_000L

class CatchUpTest {
    private val belgrade = ZoneId.of("Europe/Belgrade")

    private fun at(text: String): Long = Instant.parse(text).toEpochMilli()

    private val start = at("2026-07-01T18:00:00Z")
    private val stop = at("2026-07-01T18:45:00Z")
    private val now = at("2026-07-02T10:00:00Z")

    private fun xtream(password: String = "secret", server: String = SERVER, zone: String? = "Europe/Belgrade") =
        xtreamCatchUp(StreamUrls(Source.Xtream(XtreamLogin(server, "demo", password))), "42", catchUpZone(zone, ZoneId.of("UTC")))

    private fun CatchUpLinks.url(form: Int = 0, from: Long = start) = link(form, from, stop, now).url

    // Xtream

    @Test fun an_xtream_link_has_the_minutes_and_the_start_in_the_time_zone_of_the_server() {
        val links = xtream()
        assertEquals(2, links.forms)
        assertEquals("$SERVER/timeshift/demo/secret/45/2026-07-01:20-00/42.ts", links.url())
        assertEquals(
            "$SERVER/streaming/timeshift.php?username=demo&password=secret&stream=42&start=2026-07-01:20-00&duration=45",
            links.url(1),
        )
    }

    @Test fun the_change_to_summer_time_is_minded() {
        val links = xtream()
        fun startOf(text: String) = links.link(0, at(text), at(text) + 30 * MINUTE, now).url.substringAfter("/30/").substringBefore('/')
        assertEquals("2026-03-29:01-30", startOf("2026-03-29T00:30:00Z"))
        assertEquals("2026-03-29:03-30", startOf("2026-03-29T01:30:00Z"))
        assertEquals("2026-10-25:02-30", startOf("2026-10-25T00:30:00Z"))
        assertEquals("2026-10-25:03-30", startOf("2026-10-25T02:30:00Z"))
    }

    @Test fun an_unknown_time_zone_is_the_other_one() {
        assertEquals("2026-07-01:18-00", xtream(zone = null).url().split('/')[7])
        assertEquals("2026-07-01:18-00", xtream(zone = "Mars/Base").url().split('/')[7])
        assertEquals("2026-07-01:23-30", xtream(zone = "+05:30").url().split('/')[7])
    }

    @Test fun it_begins_on_a_full_minute_and_says_where() {
        val link = xtream().link(0, start + 10 * MINUTE + 25_000, stop, now)
        assertEquals("$SERVER/timeshift/demo/secret/35/2026-07-01:20-10/42.ts", link.url)
        assertEquals(start + 10 * MINUTE, link.from)
    }

    @Test fun a_started_minute_at_the_end_counts() {
        assertTrue("/46/" in xtream().link(0, start, stop + 1_000, now).url)
    }

    @Test fun a_password_with_odd_characters_stays_whole_in_both_forms() {
        val links = xtream(password = "a&b=c/{utc}+%", server = "$SERVER/panel")
        assertEquals("$SERVER/panel/timeshift/demo/a&b=c%2F%7Butc%7D+%25/45/2026-07-01:20-00/42.ts", links.url())
        assertTrue("&password=a%26b%3Dc%2F%7Butc%7D%2B%25&stream=42&" in links.url(1))
    }

    // M3U

    private val m3u = StreamUrls(Source.M3u("$SERVER/get.php?username=demo&password=secret"))

    private fun links(type: String?, source: String?, channel: String): CatchUpLinks {
        val stored = catchUpTemplates(type, source, channel).joinToString("\n", transform = m3u::hide)
        assertFalse(stored, "demo" in stored || "secret" in stored)
        return CatchUpLinks(stored, m3u, belgrade)
    }

    private val plain = "$SERVER/tv/7.m3u8"
    private val seconds = start / 1_000

    @Test fun default_is_a_whole_address() {
        assertEquals(
            "$SERVER/archive/demo/secret/7?from=$seconds&to=${stop / 1_000}",
            links("default", "$SERVER/archive/demo/secret/7?from={utc}&to={utcend}", plain).url(),
        )
        // Without a type too.
        assertEquals("$SERVER/a/$seconds", links(null, "$SERVER/a/\${start}", plain).url())
    }

    @Test fun append_goes_behind_the_address_of_the_channel() {
        assertEquals("$plain?utc=$seconds", links("append", "?utc={utc}", plain).url())
        assertEquals("$plain?a=1&utc=$seconds", links("append", "?utc={utc}", "$plain?a=1").url())
        assertEquals("$plain?utc=$seconds", links("append", "&utc={utc}", plain).url())
        assertEquals("$plain?utc=$seconds", links("DEFAULT", "?utc={utc}", plain).url())
        assertEquals(
            "$SERVER/live/demo/secret/7.ts?u=demo&t=$seconds",
            links("append", "?u=demo&t={utc}", "$SERVER/live/demo/secret/7.ts").url(),
        )
    }

    @Test fun shift_needs_nothing_else() {
        assertEquals("$plain?utc=$seconds&lutc=${now / 1_000}", links("shift", null, plain).url())
        assertEquals("$plain?a=1&utc=$seconds&lutc=${now / 1_000}", links("shift", null, "$plain?a=1").url())
    }

    @Test fun flussonic_has_its_own_names() {
        assertEquals("$SERVER/one/index-$seconds-2700.m3u8", links("flussonic", null, "$SERVER/one/index.m3u8").url())
        assertEquals("$SERVER/one/mono-$seconds-2700.m3u8?token=x", links("fs", null, "$SERVER/one/mono.m3u8?token=x").url())
        assertEquals("$SERVER/one/timeshift_abs-$seconds.ts?token=x", links("fs", null, "$SERVER/one/mpegts?token=x").url())
        assertEquals("$SERVER/one/timeshift_abs-$seconds.ts", links("flussonic-ts", null, "$SERVER/one/index.m3u8").url())
        assertEquals(0, links("fs", null, "$SERVER/one").forms)
    }

    @Test fun xc_is_like_an_xtream_server() {
        for (channel in listOf("$SERVER/live/demo/secret/7.ts", "$SERVER/demo/secret/7")) {
            val links = links("xc", null, channel)
            assertEquals("$SERVER/timeshift/demo/secret/45/2026-07-01:20-00/7.ts", links.url())
            assertTrue(links.url(1).startsWith("$SERVER/streaming/timeshift.php?username=demo&password=secret&stream=7&"))
        }
        assertEquals("$SERVER/timeshift/demo/secret/45/2026-07-01:20-00/7.m3u8", links("xc", null, "$SERVER/live/demo/secret/7.m3u8").url())
        assertEquals(0, links("xc", null, "$SERVER/7.ts").forms)
    }

    @Test fun every_usual_place_is_filled_in() {
        val template = "$SERVER/{Y}-{m}-{d}T{H}:{M}:{S}/\${start}/{start}/\${end}/{end}/{lutc}/\${now}/\${timestamp}/{duration}/\${duration}/" +
            "{duration:60}/{offset}/\${offset:3600}/{utc:YmdHMS}/\${end:H-M}/{else}"
        assertEquals(
            "$SERVER/2026-07-01T20:00:00/$seconds/$seconds/${stop / 1_000}/${stop / 1_000}/${now / 1_000}/${now / 1_000}/${now / 1_000}/2700/2700/" +
                "45/57600/16/20260701200000/20-45/{else}",
            links("default", template, plain).url(),
        )
    }

    @Test fun a_link_with_seconds_begins_exactly_where_it_should() {
        val from = start + 83_000
        assertEquals(from, links("shift", null, plain).link(0, from, stop, now).from)
        assertEquals(start + MINUTE, links("default", "$SERVER/{Y}{m}{d}{H}{M}", plain).link(0, from, stop, now).from)
    }

    @Test fun what_is_not_known_is_no_archive() {
        assertEquals(0, links("vod", "$SERVER/{utc}", plain).forms)
        assertEquals(0, links("default", null, plain).forms)
        assertEquals(0, links("append", null, plain).forms)
        assertEquals(0, links(null, null, plain).forms)
        // It would always play the same.
        assertEquals(0, links("default", "$SERVER/always", plain).forms)
        assertEquals(0, links("default", "$SERVER/{utc}/{catchup-id}", plain).forms)
    }

    @Test fun nothing_says_the_login() {
        val item = Playable(1, ItemType.LIVE, "42", title = "One", url = "$SERVER/live/demo/secret/42.ts", past = Past(start, stop, "News", xtream()))
        val texts = listOf(item.toString(), item.past.toString(), xtream().toString(), xtream().link(0, start, stop, now).toString())
        assertTrue(texts.toString(), texts.none { "demo" in it || "secret" in it || "example" in it })
        assertFalse(item.isLive)
        assertTrue(item.copy(past = null).isLive)
    }

    @Test fun the_same_program_is_the_same_stream() {
        fun item(from: Long) = Playable(1, ItemType.LIVE, "42", title = "One", url = "u", past = Past(from, stop, "News", xtream()))
        assertTrue(item(start).isSameStream(item(start)))
        assertFalse(item(start).isSameStream(item(start + 1)))
        assertFalse(item(start).isSameStream(item(start).copy(past = null)))
    }
}
