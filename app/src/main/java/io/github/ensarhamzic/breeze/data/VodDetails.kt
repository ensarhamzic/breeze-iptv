package io.github.ensarhamzic.breeze.data

import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient

/** How many movies and series are remembered, so that opening one of them again shows everything at once. */
private const val REMEMBERED = 100

/** What the list does not say about a movie or series. Any of it can be missing. */
data class Facts(
    val plot: String?,
    val genre: String?,
    val year: String?,
    val rating: String?,
    val cast: String?,
    val durationSec: Int?,
)

/** Asks an Xtream server about single movies and series. The episodes it names are put in the database. */
class VodDetails(
    private val catalog: CatalogDao,
    private val playlists: PlaylistRepository,
    private val xtream: XtreamClient,
) {
    /** Another server can have another movie under the same key, and another account another language. */
    private class Told(val source: Source, val facts: Facts)

    private val remembered = object : LinkedHashMap<String, Told>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Told>) = size > REMEMBERED
    }

    private fun name(item: Item) = "${item.playlistId} ${item.type} ${item.key}"

    /** What the server said earlier, unless the playlist has another source since then. */
    suspend fun known(item: Item): Facts? {
        val told = synchronized(remembered) { remembered[name(item)] } ?: return null
        return told.facts.takeIf { catalog.playlist(item.playlistId)?.let { source(it) } == told.source }
    }

    /** Null if the login can't be read. */
    suspend fun source(playlist: Playlist): Source? = try {
        playlists.source(playlist)
    } catch (e: SecretLostException) {
        null
    }

    /**
     * Returns null for a playlist whose list already says everything. Throws what [XtreamClient] throws,
     * and [SecretLostException].
     */
    suspend fun ask(item: Item): Facts? {
        val playlist = catalog.playlist(item.playlistId) ?: return null
        val source = playlists.source(playlist) as? Source.Xtream ?: return null
        val login = source.login
        val facts = if (item.type == ItemType.SERIES) {
            val info = xtream.series(login, item.key)
            // Some servers put the login in the addresses of pictures too.
            val urls = StreamUrls(source)
            val episodes = info.episodes.map {
                Episode(item.playlistId, item.key, it.key, it.season, it.number, it.name, it.ext, null, it.durationSec, it.picture?.let(urls::hide))
            }
            // An answer without any is more likely a fault than the end of the series.
            if (episodes.isNotEmpty()) catalog.replaceEpisodes(item.playlistId, playlist.secret, item.key, episodes)
            with(info) { Facts(plot, genre, year, rating, cast, null) }
        } else {
            with(xtream.movie(login, item.key)) { Facts(plot, genre, year, rating, cast, durationSec) }
        }
        synchronized(remembered) { remembered[name(item)] = Told(source, facts) }
        return facts
    }
}
