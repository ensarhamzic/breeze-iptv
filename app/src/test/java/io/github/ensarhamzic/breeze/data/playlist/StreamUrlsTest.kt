package io.github.ensarhamzic.breeze.data.playlist

import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.m3u.parseM3u
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class StreamUrlsTest {
    private fun xtream(username: String = "demo", password: String = "secret") =
        StreamUrls(Source.Xtream(XtreamLogin("http://example.test:8080", username, password)))

    private fun m3u(url: String) = StreamUrls(Source.M3u(url))

    private fun assertHidden(urls: StreamUrls, url: String, vararg secrets: String) {
        val stored = urls.hide(url)
        for (secret in secrets) assertFalse("$secret left in $stored", secret in stored)
        assertEquals(url, urls.reveal(stored))
    }

    @Test fun hides_login_in_stream_url() {
        val urls = m3u("http://example.test:8080/get.php?username=demo&password=secret&type=m3u_plus")

        assertHidden(urls, "http://example.test:8080/movie/demo/secret/12.mp4", "demo", "secret")
        assertHidden(urls, "http://example.test:8080/play?username=demo&password=secret&id=1", "=demo", "secret")
        assertHidden(urls, "http://example.test:8080/demo/secret", "demo", "secret")
    }

    @Test fun builds_xtream_urls() {
        val urls = xtream()

        assertEquals("http://example.test:8080/live/demo/secret/7.ts", urls.xtream(ItemType.LIVE, "7", "ts"))
        assertEquals("http://example.test:8080/movie/demo/secret/7.mkv", urls.xtream(ItemType.MOVIE, "7", "mkv"))
        assertEquals("http://example.test:8080/series/demo/secret/7.mkv", urls.xtreamEpisode("7", "mkv"))
        assertEquals("ts", urls.liveExt)
    }

    @Test fun escapes_special_characters() {
        val urls = xtream(password = "a/b c")

        val url = urls.xtream(ItemType.LIVE, "7", "ts")

        assertEquals("http://example.test:8080/live/demo/a%2Fb%20c/7.ts", url)
        assertHidden(urls, url, "demo", "a%2Fb")
    }

    @Test fun hides_every_spelling_of_the_login() {
        val urls = m3u("http://example.test:8080/get.php?username=d%40mo&password=p%20q%2B!")

        for (url in listOf(
            "http://example.test:8080/live/d@mo/p q+!/1.ts",
            "http://example.test:8080/live/d%40mo/p%20q+!/1.ts",
            "http://example.test:8080/live/d%40mo/p%20q%2B%21/1.ts",
            "http://example.test:8080/get?username=d%40mo&password=p+q%2B%21",
            "http://example.test:8080/get?username=d%40mo&password=p%20q%2b!#top",
        )) {
            assertHidden(urls, url, "d@mo", "d%40mo", "p q", "p+q", "p%20q")
        }
    }

    @Test fun hides_spellings_no_list_knows() {
        for ((password, written) in listOf(
            "se*cret" to "se%2Acret",
            "a~b!" to "a~b%21",
            "a/b+c" to "a%2Fb%2bc",
            "\u0161 a" to "\u0161%20a",
            "a b*" to "%61%20b%2a",
        )) {
            val urls = xtream(password = password)

            assertHidden(urls, "http://example.test:8080/live/demo/$written/1.ts", written)
            assertHidden(urls, "http://example.test:8080/get?password=$written&x=1", written)
        }
        assertHidden(xtream(password = "a b*"), "http://example.test:8080/get?password=a+b%2a", "a+b")
        assertHidden(
            m3u("http://demo:se*cret@example.test:8080/list.m3u"),
            "http://demo:se%2Acret@example.test:8080/1.ts",
            "se%2Acret",
        )
    }

    @Test fun hides_a_password_with_a_raw_slash() {
        assertHidden(xtream(password = "a/b"), "http://example.test:8080/live/demo/a/b/1.ts", "a/b")
    }

    @Test fun placeholder_text_in_a_link_stays_as_it_was() {
        for (urls in listOf(xtream(), m3u("http://example.test:8080/list.m3u"))) {
            for (url in listOf(
                "http://example.test/\u000110\u0001/a",
                "http://example.test/\u000199\u0001/a",
                "http://example.test/\u00011s0\u0001?x=\u0001",
                "http://\u0001@example.test/\u0001\u0001\u0001",
            )) {
                assertEquals(url, urls.reveal(urls.hide(url)))
            }
        }
    }

    @Test fun reveal_accepts_any_stored_text() {
        val urls = xtream()

        for (stored in listOf(
            "\u0001", "\u000199\u0001", "\u00019\u0001", "\u00010\u0001", "\u00010sz\u0001",
            "\u00010s\u0001", "\u00010e\u0001", "\u00010e999999999999\u0001", "\u00010e?\u0001",
        )) {
            urls.reveal(stored)
        }
    }

    @Test fun finds_the_login_in_other_link_shapes() {
        val url = "http://example.test:8080/live/demo/secret/1.ts"
        for (source in listOf(
            "http://example.test:8080/get.php?user=demo&pass=secret",
            "http://example.test:8080/get.php?LOGIN=demo&Pwd=secret",
            "http://example.test:8080/get.php?UserName=demo&PASSWORD=secret",
            "http://example.test:8080/playlist/demo/secret/m3u_plus",
            "http://example.test:8080/panel/playlist/demo/secret",
        )) {
            assertHidden(m3u(source), url, "demo", "secret")
        }
    }

    @Test fun replaces_only_whole_parts() {
        val urls = xtream()

        for (url in listOf(
            "http://demo:8080/demos/secret.ts",
            "http://secret.example.test/live/xdemo/secret2/1.ts",
            "http://example.test/a?demo=1&x=secrets&y=a=secret",
        )) {
            assertEquals(url, urls.hide(url))
        }
    }

    @Test fun username_equal_to_a_path_word_reveals_exactly() {
        for (word in listOf("live", "movie", "series")) {
            val urls = xtream(username = word, password = word)
            val url = "http://example.test:8080/$word/$word/$word/1.ts"

            assertHidden(urls, url, "/$word/")
        }
    }

    @Test fun hidden_url_follows_a_new_password() {
        val stored = xtream().hide("http://example.test:8080/live/demo/secret/1.ts")

        assertEquals("http://example.test:8080/live/demo/other/1.ts", xtream(password = "other").reveal(stored))
    }

    @Test fun covers_login_before_the_host() {
        val urls = m3u("http://demo:secret@example.test:8080/list.m3u")

        assertHidden(urls, "http://demo:secret@example.test:8080/1.ts", "demo", "secret")
        assertHidden(urls, "rtsp://demo:secret@example.test/demo/secret/1", "demo", "secret")
    }

    @Test fun without_a_login_nothing_changes() {
        val urls = m3u("http://example.test:8080/list.m3u?type=m3u_plus")
        val url = "http://user:pw@example.test:8080/live/demo/secret/1.ts?token=a"

        assertEquals(url, urls.hide(url))
        assertEquals(url, urls.reveal(url))
    }

    @Test fun parsed_entries_have_no_login_in_their_text() {
        val link = "http://example.test:8080/live/demo/secret/1.ts"
        val list = "#EXTM3U url-tvg=\"$link\"\n#EXTINF:-1 tvg-logo=\"$link\",One\n$link\n"

        val entries = parseM3u(Buffer().writeUtf8(list)).toList()

        assertEquals(2, entries.size)
        for (entry in entries) {
            for (part in listOf("demo", "secret", "example")) assertFalse(part in entry.toString())
        }
    }

    @Test fun text_has_no_login() {
        val sources = listOf(
            Source.Xtream(XtreamLogin("http://example.test:8080", "demo", "secret")),
            Source.M3u("http://example.test:8080/get.php?username=demo&password=secret"),
        )

        for (source in sources) {
            for (text in listOf(source.toString(), StreamUrls(source).toString())) {
                for (part in listOf("demo", "secret", "example")) assertFalse(text, part in text)
            }
        }
    }
}
