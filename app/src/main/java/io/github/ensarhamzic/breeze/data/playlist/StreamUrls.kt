package io.github.ensarhamzic.breeze.data.playlist

import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Playlist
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

/**
 * Starts and ends a placeholder for a part of the login: the number of the part, then how it was
 * written. Twice in a row it stands for itself.
 */
private const val MARK = '\u0001'
private val percentEscape = Regex("%[0-9A-F]{2}")

private val userNames = listOf("username", "user", "login")
private val passwordNames = listOf("password", "pass", "pwd")

private fun builder() = HttpUrl.Builder().scheme("http").host("h")

/** The ways a name or password usually gets written in a link. */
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
 * Any other spelling is recorded character by character: written as itself, as '+', or escaped,
 * with a digit that says which of the two hex digits are in lower case.
 */
private const val SPELLED = 's'
private const val RECORDED = 'r'
private const val LITERAL = '.'
private const val PLUS = '+'

private class Match(val end: Int, val placeholder: String)

/** The part of [login] written at [at], if it is there whole and followed by one of [ends]. */
private fun recorded(text: String, at: Int, login: ByteArray, plus: Boolean, ends: String): Pair<Int, String>? {
    val record = StringBuilder()
    var i = at
    var done = 0
    while (done < login.size) {
        if (i >= text.length) return null
        val escaped = escapedByte(text, i)
        if (escaped == login[done]) {
            val high = if (text[i + 1].isLowerCase()) 1 else 0
            val low = if (text[i + 2].isLowerCase()) 2 else 0
            record.append(high + low)
            i += 3
            done++
        } else if (plus && text[i] == '+' && login[done] == ' '.code.toByte()) {
            record.append(PLUS)
            i++
            done++
        } else {
            val length = Character.charCount(text.codePointAt(i))
            val bytes = text.substring(i, i + length).toByteArray()
            if (done + bytes.size > login.size || bytes.indices.any { bytes[it] != login[done + it] }) {
                return null
            }
            record.append(LITERAL)
            i += length
            done += bytes.size
        }
    }
    return if (i == text.length || text[i] in ends) i to record.toString() else null
}

private fun escapedByte(text: String, at: Int): Byte? {
    if (text[at] != '%' || at + 2 >= text.length) return null
    val high = text[at + 1].digitToIntOrNull(16) ?: return null
    val low = text[at + 2].digitToIntOrNull(16) ?: return null
    return (high * 16 + low).toByte()
}

/** Writes [value] as [record] says. A login that has since changed is written as far as it fits. */
private fun replay(record: String, value: String): String {
    val bytes = value.toByteArray()
    val result = StringBuilder()
    var done = 0
    for (step in record) {
        if (done >= bytes.size) break
        when (step) {
            LITERAL -> {
                val lead = bytes[done].toInt() and 0xff
                val length = when {
                    lead >= 0xf0 -> 4
                    lead >= 0xe0 -> 3
                    lead >= 0xc0 -> 2
                    else -> 1
                }.coerceAtMost(bytes.size - done)
                result.append(String(bytes, done, length))
                done += length
            }
            PLUS -> {
                result.append(PLUS)
                done++
            }
            else -> {
                val hex = "%02X".format(bytes[done].toInt() and 0xff)
                val case = step.digitToIntOrNull() ?: 0
                result.append('%')
                    .append(if (case and 1 != 0) hex[0].lowercaseChar() else hex[0])
                    .append(if (case and 2 != 0) hex[1].lowercaseChar() else hex[1])
                done++
            }
        }
    }
    return result.append(String(bytes, done, bytes.size - done)).toString()
}

/**
 * Builds the links of one playlist, and keeps its login out of the links that are stored.
 * [liveExt] is the extension of the live channels of an Xtream server.
 */
class StreamUrls(private val source: Source, val liveExt: String = "ts") {
    /** Name, password, then both in front of the host. Always four: placeholders hold the position. */
    private val logins: List<String> = when (source) {
        is Source.Xtream -> listOf(source.login.username, source.login.password, "", "")
        is Source.M3u -> source.url.toHttpUrlOrNull()?.let(::loginsOf) ?: List(4) { "" }
    }

    private val loginBytes: List<ByteArray> = logins.map { it.toByteArray() }

    /** How a written login can begin: as itself or, whatever the spelling, with one of these two. */
    private val firstCharacters: String =
        logins.filter { it.isNotEmpty() }.joinToString("") { it.take(1) } + "%+"

    /**
     * Every usual spelling of the login with its placeholder, longest first. Most logins look the
     * same in all of them, and then only the first can ever match.
     */
    private val hidden: List<Pair<String, String>> = logins.flatMapIndexed { login, value ->
        if (value.isEmpty()) {
            emptyList()
        } else {
            spellings.mapIndexed { number, spell ->
                spell(value) to "$MARK$login$SPELLED${number.toString(36)}$MARK"
            }
        }
    }.filter { it.first.isNotEmpty() }.sortedByDescending { it.first.length }.distinctBy { it.first }

    /**
     * Replaces the login where it is a whole path segment, a whole query value, or the name or
     * password in front of the host, however it is percent-encoded. [reveal] gives back exactly
     * [url].
     */
    fun hide(url: String): String {
        val scheme = url.indexOf("://")
        if (scheme < 0) return hideAfterHost(url)
        val start = scheme + 3
        val end = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
        val authority = url.substring(start, end)
        val at = authority.lastIndexOf('@')
        val shown = if (at < 0) {
            escape(authority)
        } else {
            authority.substring(0, at).split(':', limit = 2)
                .joinToString(":") { part ->
                    match(part, 0, plus = false, ends = "")?.placeholder ?: escape(part)
                } + escape(authority.substring(at))
        }
        return escape(url.substring(0, start)) + shown + hideAfterHost(url.substring(end))
    }

    /** Accepts any text; what is not a placeholder stays as it is. */
    fun reveal(stored: String): String {
        val result = StringBuilder()
        var i = 0
        while (i < stored.length) {
            if (stored[i] != MARK) {
                result.append(stored[i++])
                continue
            }
            val close = stored.indexOf(MARK, i + 1)
            val value = if (close > i + 1) written(stored.substring(i + 1, close)) else null
            if (value != null) {
                result.append(value)
                i = close + 1
            } else {
                result.append(MARK)
                i += if (close == i + 1) 2 else 1
            }
        }
        return result.toString()
    }

    /** What the inside of a placeholder stands for, or null if it is not one. */
    private fun written(placeholder: String): String? {
        if (placeholder.length < 2) return null
        val value = logins.getOrNull(placeholder[0].digitToIntOrNull() ?: return null) ?: return null
        val how = placeholder.substring(2)
        return when (placeholder[1]) {
            SPELLED -> how.toIntOrNull(36)?.let(spellings::getOrNull)?.invoke(value)
            RECORDED -> replay(how, value)
            else -> null
        }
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

    /**
     * The addresses of the TV guide: those in [stored], which is [Playlist.guideUrl], or else the one
     * that belongs to the server of the list. Empty if there is none.
     */
    fun guides(stored: String?): List<String> {
        val named = stored.orEmpty().lines().map { reveal(it).trim() }.filter { it.isNotEmpty() }.distinct()
        return named.ifEmpty { listOfNotNull(serverGuide()) }
    }

    private fun serverGuide(): String? {
        val folder: HttpUrl
        val username: String
        val password: String
        when (source) {
            is Source.Xtream -> {
                folder = normalizeServer(source.login.server).toHttpUrl()
                username = source.login.username
                password = source.login.password
            }
            is Source.M3u -> {
                val list = source.url.toHttpUrlOrNull() ?: return null
                if (list.pathSegments.last() != "get.php") return null
                folder = list.newBuilder().removePathSegment(list.pathSize - 1).query(null).fragment(null).build()
                username = list.queryParameter("username") ?: return null
                password = list.queryParameter("password") ?: return null
            }
        }
        return folder.newBuilder().addPathSegment("xmltv.php")
            .addQueryParameter("username", username)
            .addQueryParameter("password", password)
            .build().toString()
    }

    /** [text] is the path, query and fragment of a link. */
    private fun hideAfterHost(text: String): String {
        val query = text.indexOf('?')
        val result = StringBuilder()
        var i = 0
        while (i < text.length) {
            val inQuery = query in 0 until i
            val starts = i > 0 &&
                if (inQuery) startsQueryValue(text, i) else text[i - 1] == '/'
            val match = if (starts) match(text, i, inQuery, if (inQuery) "&#|" else "/?#|") else null
            if (match != null) {
                result.append(match.placeholder)
                i = match.end
            } else {
                if (text[i] == MARK) result.append(MARK)
                result.append(text[i++])
            }
        }
        return result.toString()
    }

    /** The login written at [at] and followed by one of [ends] or by nothing. */
    private fun match(text: String, at: Int, plus: Boolean, ends: String): Match? {
        // Settles nearly every link of a large list without comparing any spelling.
        if (at >= text.length || text[at] !in firstCharacters) return null

        hidden.firstOrNull { (spelled, _) ->
            text.startsWith(spelled, at) &&
                (at + spelled.length == text.length || text[at + spelled.length] in ends)
        }?.let { return Match(at + it.first.length, it.second) }

        return logins.indices.filter { logins[it].isNotEmpty() }.firstNotNullOfOrNull { login ->
            recorded(text, at, loginBytes[login], plus, ends)?.let { (end, record) ->
                Match(end, "$MARK$login$RECORDED$record$MARK")
            }
        }
    }

    private fun escape(text: String) = text.replace("$MARK", "$MARK$MARK")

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

/**
 * A link made by [StreamUrls.hide], keeping which part of the login is where but not how it was
 * written. So it stays the same when the login changes to one that is escaped differently.
 */
fun withoutSpelling(hiddenUrl: String): String {
    var i = hiddenUrl.indexOf(MARK)
    if (i < 0) return hiddenUrl
    val result = StringBuilder().append(hiddenUrl, 0, i)
    while (i < hiddenUrl.length) {
        val close = if (hiddenUrl[i] == MARK) hiddenUrl.indexOf(MARK, i + 1) else -1
        when {
            close < 0 -> result.append(hiddenUrl[i++])
            // Doubled, so it stands for itself. It stays doubled, unlike any placeholder.
            close == i + 1 -> {
                result.append(MARK).append(MARK)
                i += 2
            }
            else -> {
                result.append(MARK).append(hiddenUrl[i + 1]).append(MARK)
                i = close + 1
            }
        }
    }
    return result.toString()
}

/** The login a list address carries, as [StreamUrls] keeps it. */
private fun loginsOf(url: HttpUrl): List<String> {
    fun parameter(names: List<String>): String? = names.firstNotNullOfOrNull { wanted ->
        (0 until url.querySize)
            .firstOrNull { url.queryParameterName(it).equals(wanted, ignoreCase = true) }
            ?.let { url.queryParameterValue(it)?.takeUnless(String::isEmpty) }
    }
    // The form /playlist/<user>/<password>/...
    val path = url.pathSegments
    val playlist = path.indexOfFirst { it.equals("playlist", ignoreCase = true) }
    val inPath = playlist >= 0 && playlist + 2 < path.size
    return listOf(
        parameter(userNames) ?: if (inPath) path[playlist + 1] else "",
        parameter(passwordNames) ?: if (inPath) path[playlist + 2] else "",
        url.username,
        url.password,
    )
}
