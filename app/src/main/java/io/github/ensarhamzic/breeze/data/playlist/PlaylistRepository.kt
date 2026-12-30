package io.github.ensarhamzic.breeze.data.playlist

import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.xtream.Account
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.data.xtream.normalizeServer
import io.github.ensarhamzic.breeze.data.xtream.withScheme
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okio.Buffer

/**
 * The saved playlists. A source is stored sealed, never as plain text. [whileStopped] makes a change to a
 * playlist while nothing of it is loading.
 */
class PlaylistRepository(
    private val dao: CatalogDao,
    private val box: SecretBox,
    private val settings: SettingsStore,
    private val xtream: XtreamClient,
    private val m3u: M3uClient,
    private val whileStopped: suspend (id: Long, change: suspend () -> Unit) -> Unit = { _, change -> change() },
) {
    val playlists: Flow<List<Playlist>> = dao.playlists()

    /** The selected playlist, or the first one if the selected one is gone. */
    val active: Flow<Playlist?> = combine(playlists, settings.settings) { all, current ->
        all.firstOrNull { it.id == current.activePlaylist } ?: all.firstOrNull()
    }

    /**
     * Checks [source] with its server, saves it and makes it active. Throws [LoadException], and
     * then saves nothing.
     */
    suspend fun add(name: String, source: Source): Long {
        val checked = normalized(source)
        val account = check(checked)
        val playlist = row(0, name, checked, account)
        // Once inserted the add has happened: were it reported as failed or cancelled, trying again
        // would make a second copy.
        return withContext(NonCancellable) {
            val id = dao.insertPlaylist(playlist)
            try {
                select(id)
            } catch (e: IOException) {
                // The settings could not be written; the playlist is saved all the same.
            }
            id
        }
    }

    /**
     * A new source is checked like in [add], and nothing changes if that fails. It also marks the
     * list as never refreshed. A new name alone does not contact the server. Returns whether the
     * source is new.
     */
    suspend fun edit(id: Long, name: String, source: Source): Boolean {
        val checked = normalized(source)
        val old = try {
            source(id)
        } catch (e: SecretLostException) {
            null
        }
        if (checked == old) {
            dao.renamePlaylist(id, name)
            return false
        }
        val account = check(checked)
        val playlist = row(id, name, checked, account)
        // As in [add]: once written, the caller has to learn that it was.
        whileStopped(id) { withContext(NonCancellable) { dao.replaceSource(playlist) } }
        return true
    }

    /** With everything that belongs to it, the login too. If it was active, another one is from then on. */
    suspend fun remove(id: Long) = whileStopped(id) {
        withContext(NonCancellable) {
            dao.deletePlaylist(id)
            val next = dao.playlists().first().firstOrNull()?.id
            try {
                settings.update { if (it.activePlaylist == id) it.copy(activePlaylist = next) else it }
                settings.forgetShelves(id)
            } catch (e: IOException) {
                // It is gone all the same, and its id is never used again.
            }
        }
    }

    suspend fun select(id: Long) = settings.update { it.copy(activePlaylist = id) }

    /** Throws [SecretLostException] if the saved login can no longer be read. */
    suspend fun source(id: Long): Source = secret(id).source

    /** The source in a row that was read earlier. Throws like the other [source]. */
    suspend fun source(playlist: Playlist): Source = secret(playlist).source

    /**
     * Stores what the server now says about the account of [playlist]. Returns the secret that is
     * stored from then on, or null if the playlist is gone or has a new source since it was read;
     * then nothing changes. If a new live extension cannot be sealed, the old one stays.
     */
    suspend fun updateAccount(playlist: Playlist, account: Account): ByteArray? {
        val old = secret(playlist)
        val secret = if (old.liveExt == account.liveExt) {
            playlist.secret
        } else {
            try {
                seal(Secret(old.source, account.liveExt))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Keystores fail in many ways. The next refresh tries again.
                playlist.secret
            }
        }
        val updated = dao.updateAccount(
            playlist.id, playlist.secret, secret, account.expiresAt, account.maxConnections, account.timeZone,
        )
        return secret.takeIf { updated > 0 }
    }

    /** The links of a playlist. Throws like [source]. */
    suspend fun streamUrls(id: Long): StreamUrls =
        secret(id).let { StreamUrls(it.source, it.liveExt ?: "ts") }

    private suspend fun secret(id: Long): Secret {
        return secret(requireNotNull(dao.playlist(id)) { "No playlist $id" })
    }

    private suspend fun secret(playlist: Playlist): Secret {
        val text = withContext(Dispatchers.IO) { box.open(playlist.secret) }
        return readSecret(playlist.kind, text)
    }

    private suspend fun seal(secret: Secret): ByteArray {
        val text = writeSecret(secret)
        return withContext(Dispatchers.IO) { box.seal(text) }
    }

    private fun normalized(source: Source): Source = when (source) {
        is Source.Xtream ->
            Source.Xtream(source.login.copy(server = normalizeServer(source.login.server)))
        is Source.M3u -> Source.M3u(withScheme(source.url))
    }

    /** Returns the account of an Xtream source, and null for a link. */
    private suspend fun check(source: Source): Account? = when (source) {
        is Source.Xtream -> xtream.account(source.login)
        is Source.M3u -> {
            m3u.check(source.url)
            null
        }
    }

    /** A playlist that has not been refreshed yet. */
    private suspend fun row(id: Long, name: String, source: Source, account: Account?): Playlist =
        Playlist(
            id = id,
            name = name,
            kind = when (source) {
                is Source.Xtream -> PlaylistKind.XTREAM
                is Source.M3u -> PlaylistKind.M3U
            },
            secret = seal(Secret(source, account?.liveExt)),
            expiresAt = account?.expiresAt,
            maxConnections = account?.maxConnections,
            updatedAt = null,
            guideUpdatedAt = null,
            lastError = null,
            serverZone = account?.timeZone,
        )
}

/** What is sealed for a playlist. */
private class Secret(val source: Source, val liveExt: String?) {
    override fun toString() = "Secret(hidden)"
}

private fun writeSecret(secret: Secret): String {
    val buffer = Buffer()
    JsonWriter.of(buffer).use { json ->
        json.beginObject()
        when (val source = secret.source) {
            is Source.Xtream -> {
                json.name("server").value(source.login.server)
                json.name("username").value(source.login.username)
                json.name("password").value(source.login.password)
            }
            is Source.M3u -> json.name("url").value(source.url)
        }
        json.name("liveExt").value(secret.liveExt)
        json.endObject()
    }
    return buffer.readUtf8()
}

private fun readSecret(kind: PlaylistKind, text: String): Secret {
    val fields = HashMap<String, String>()
    JsonReader.of(Buffer().writeUtf8(text)).use { json ->
        json.beginObject()
        while (json.hasNext()) fields[json.nextName()] = json.nextString()
        json.endObject()
    }
    val source = when (kind) {
        PlaylistKind.XTREAM -> Source.Xtream(
            XtreamLogin(
                fields.getValue("server"),
                fields.getValue("username"),
                fields.getValue("password"),
            ),
        )
        PlaylistKind.M3U -> Source.M3u(fields.getValue("url"))
    }
    return Secret(source, fields["liveExt"])
}
