package io.github.ensarhamzic.breeze.data.playlist

import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.data.xtream.normalizeServer
import java.net.URLEncoder
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Where a playlist comes from, with everything needed to load it. */
sealed interface Source {
    data class Xtream(val login: XtreamLogin) : Source {
        override fun toString() = "Source.Xtream(hidden)"
    }

    data class M3u(val url: String) : Source {
        override fun toString() = "Source.M3u(hidden)"
    }
}

/** Stands for a part of the login: its number and the number of its spelling. */
private const val MARK = '\u0001'
private val placeholder = Regex("$MARK([0-3])([0-9a-z])$MARK")
private val percentEscape = Regex("%[0-9A-F]{2}")

private fun builder() = HttpUrl.Builder().scheme("http").host("h")

/** The ways a name or password gets written in a link. */
private val plainSpellings: List<(String) -> String> = listOf(
    { it },
    { builder().addPathSegment(it).build().encodedPathSegments.last() },
    { builder().addQueryParameter("q", it).build().encodedQuery.orEmpty().substringAfter('=') },
    { URLEncoder.encode(it, "UTF-8") },
    { URLEncoder.encode(it, "UTF-8").replace("+", "%20") },
    // As JavaScript and Android write it.
    {
        URLEncoder.encode(it, "UTF-8").replace("+", "%20").replace("%21", "!").replace("%27", "'")
            .replace("%28", "(").replace("%29", ")").replace("%7E", "~")
    },
)

/** A placeholder holds the position in this list, so new ones go at the end. */
private val spellings = plainSpellings + plainSpellings.map { spell ->
    { value: String -> percentEscape.replace(spell(value)) { it.value.lowercase() } }
}

/**
 * Builds the links of one playlist, and keeps its login out of the links that are stored.
 * [liveExt] is the extension of the live channels of an Xtream server.
 */
class StreamUrls(private val source: Source, val liveExt: String = "ts") {
    /** Always four, empty where there is none, because placeholders hold the position. */
    private val logins: List<String> = when (source) {
        is Source.Xtream -> listOf(source.login.username, source.login.password, "", "")
        is Source.M3u -> source.url.toHttpUrlOrNull().let { url ->
            listOf(
                url?.queryParameter("username").orEmpty(),
                url?.queryParameter("password").orEmpty(),
                url?.username.orEmpty(),
                url?.password.orEmpty(),
            )
        }
    }

    /** Every spelling of the login with its placeholder, longest first. */
    private val hidden: List<Pair<String, String>> = logins.flatMapIndexed { login, value ->
        if (value.isEmpty()) {
            emptyList()
        } else {
            spellings.mapIndexed { number, spell ->
                spell(value) to "$MARK$login${number.toString(36)}$MARK"
            }
        }
    }.filter { it.first.isNotEmpty() }.sortedByDescending { it.first.length }

    /**
     * Replaces the login where it is a whole path segment, a whole query value, or the name or
     * password in front of the host. [reveal] gives back exactly [url].
     */
    fun hide(url: String): String {
        if (hidden.isEmpty()) return url
        val scheme = url.indexOf("://")
        if (scheme < 0) return hideAfterHost(url)
        val start = scheme + 3
        val end = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
        var authority = url.substring(start, end)
        val at = authority.lastIndexOf('@')
        if (at >= 0) {
            val userInfo = authority.substring(0, at).split(':', limit = 2)
                .joinToString(":") { part -> hidden.firstOrNull { it.first == part }?.second ?: part }
            authority = userInfo + authority.substring(at)
        }
        return url.substring(0, start) + authority + hideAfterHost(url.substring(end))
    }

    fun reveal(stored: String): String = placeholder.replace(stored) {
        val (login, number) = it.destructured
        spellings[number.toInt(36)](logins[login.toInt()])
    }

    fun xtream(type: ItemType, key: String, ext: String): String {
        val login = checkNotNull((source as? Source.Xtream)?.login) { "Not an Xtream playlist" }
        val folder = when (type) {
            ItemType.LIVE -> "live"
            ItemType.MOVIE -> "movie"
            ItemType.SERIES -> "series"
        }
        return normalizeServer(login.server).toHttpUrl().newBuilder()
            .addPathSegment(folder)
            .addPathSegment(login.username)
            .addPathSegment(login.password)
            .addPathSegment("$key.$ext")
            .build()
            .toString()
    }

    fun xtreamEpisode(key: String, ext: String): String = xtream(ItemType.SERIES, key, ext)

    /** [text] is the path, query and fragment of a link. */
    private fun hideAfterHost(text: String): String {
        val query = text.indexOf('?')
        val result = StringBuilder()
        var i = 0
        while (i < text.length) {
            val inQuery = query in 0 until i
            val starts = i > 0 &&
                if (inQuery) startsQueryValue(text, i) else text[i - 1] == '/'
            val ends = if (inQuery) "&#|" else "/?#|"
            val match = if (!starts) {
                null
            } else {
                hidden.firstOrNull { (spelled, _) ->
                    text.startsWith(spelled, i) &&
                        (i + spelled.length == text.length || text[i + spelled.length] in ends)
                }
            }
            if (match == null) {
                result.append(text[i++])
            } else {
                result.append(match.second)
                i += match.first.length
            }
        }
        return result.toString()
    }

    /** Whether the '=' before [at] is the one between a name and its value. */
    private fun startsQueryValue(text: String, at: Int): Boolean {
        if (text[at - 1] != '=') return false
        var i = at - 2
        while (i >= 0 && text[i] != '?' && text[i] != '&') {
            if (text[i--] == '=') return false
        }
        return i >= 0
    }
}
