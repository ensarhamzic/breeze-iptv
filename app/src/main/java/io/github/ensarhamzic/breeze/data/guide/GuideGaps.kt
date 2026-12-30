package io.github.ensarhamzic.breeze.data.guide

import android.database.SQLException
import androidx.room.withTransaction
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.data.db.nowLaterOn
import io.github.ensarhamzic.breeze.data.db.streamGuideId
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.refresh.SourceChangedException
import io.github.ensarhamzic.breeze.data.refresh.checkSource
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import io.github.ensarhamzic.breeze.data.xtream.ShortProgramme
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val MOST_AT_ONCE = 2
private const val MOST_FAILURES = 3
private val askAgainAfter = 30.minutes.inWholeMilliseconds
private val longestAnswer = 15.seconds

/**
 * Asks an Xtream server about single channels that the guide says nothing about right now. It asks
 * little: a few requests at a time, each channel seldom, and none any more once the server does not
 * want to answer.
 */
class GuideGaps(
    private val db: BreezeDb,
    private val playlists: PlaylistRepository,
    private val xtream: XtreamClient,
    private val online: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** What is known about the server of a playlist for as long as the app runs, or until its login changes. */
    private class Server(val secret: ByteArray, val login: XtreamLogin) {
        private val askedAt = HashMap<String, Long>()
        private var failures = 0
        private var isOver = false

        @Synchronized fun mayAsk(key: String, now: Long): Boolean {
            val before = askedAt[key]
            return !isOver && (before == null || now - before !in 0 until askAgainAfter)
        }

        @Synchronized fun asked(key: String, now: Long) {
            askedAt[key] = now
        }

        @Synchronized fun answered() {
            failures = 0
        }

        @Synchronized fun failed(isRefused: Boolean) {
            if (isRefused || ++failures >= MOST_FAILURES) isOver = true
        }

        /** As if it had not been asked: there was no network. */
        @Synchronized fun forget(key: String) {
            askedAt.remove(key)
        }
    }

    /** [urgent] is how many requests for what plays are waiting. */
    private data class Turns(val running: Int = 0, val urgent: Int = 0, val isWatching: Boolean = false) {
        fun hasRoom(isUrgent: Boolean) = running < (if (isWatching) 1 else MOST_AT_ONCE) && (isUrgent || urgent == 0)
    }

    private val catalog = db.catalogDao()
    private val guide = db.guideDao()
    private val servers = HashMap<Long, Server>()
    private val opening = Mutex()
    private val turns = MutableStateFlow(Turns())

    /** While something plays there is only one request at a time, so that the stream has the connection. */
    fun watching(isWatching: Boolean) = turns.update { it.copy(isWatching = isWatching) }

    /**
     * Returns when each of [channels] without a current program was asked about, as far as that is
     * allowed. When it is cancelled, only what has already been asked for is finished.
     */
    suspend fun fill(channels: List<Item>) = coroutineScope {
        val waiting = ConcurrentLinkedQueue(channels)
        repeat(MOST_AT_ONCE) {
            launch {
                // Taken only when it is its turn, so that they go from the top to the bottom.
                while (waiting.isNotEmpty()) inTurn(isUrgent = false) {
                    currentCoroutineContext().ensureActive()
                    waiting.poll()?.let { ask(it, isPlaying = false) }
                }
            }
        }
    }

    /** The same for the channel that plays, which also needs something that comes next. It goes first. */
    suspend fun fillPlaying(channel: Item) = inTurn(isUrgent = true) { ask(channel, isPlaying = true) }

    private suspend fun ask(channel: Item, isPlaying: Boolean) {
        if (channel.type != LIVE || channel.url != null) return
        try {
            val server = server(channel.playlistId) ?: return
            if (!isWanted(server, channel, isPlaying)) return
            // An answer that is on its way is not thrown away, or the channel would be asked about again.
            withContext(NonCancellable + Dispatchers.IO) { load(server, channel) }
        } catch (e: SQLException) {
            // The storage can be full. Then there is just no program.
        } catch (e: SourceChangedException) {
            // Nobody needs the answer any more.
        }
    }

    /** Null if the playlist has no server that could be asked. */
    private suspend fun server(playlistId: Long): Server? = opening.withLock {
        val playlist = catalog.playlist(playlistId) ?: return null
        servers[playlistId]?.takeIf { it.secret.contentEquals(playlist.secret) }?.let { return it }
        val source = try {
            playlists.source(playlist)
        } catch (e: SecretLostException) {
            return null
        }
        if (source !is Source.Xtream) return null
        Server(playlist.secret, source.login).also { servers[playlistId] = it }
    }

    private suspend fun isWanted(server: Server, channel: Item, isPlaying: Boolean): Boolean {
        val now = clock()
        if (!server.mayAsk(channel.key, now) || !online()) return false
        val known = guide.nowLaterOn(channel, now, 1).first()
        return known.now == null || (isPlaying && known.later.isEmpty())
    }

    private suspend fun inTurn(isUrgent: Boolean, block: suspend () -> Unit) {
        if (isUrgent) turns.update { it.copy(urgent = it.urgent + 1) }
        try {
            while (true) {
                val free = turns.first { it.hasRoom(isUrgent) }
                if (turns.compareAndSet(free, free.copy(running = free.running + 1))) break
            }
        } finally {
            if (isUrgent) turns.update { it.copy(urgent = it.urgent - 1) }
        }
        try {
            block()
        } finally {
            turns.update { it.copy(running = it.running - 1) }
        }
    }

    private suspend fun load(server: Server, channel: Item) {
        server.asked(channel.key, clock())
        var error: LoadError? = LoadError.UNREACHABLE
        val programmes = try {
            withTimeoutOrNull(longestAnswer) { xtream.shortGuide(server.login, channel.key) }
        } catch (e: LoadException) {
            error = e.error
            null
        }
        if (programmes != null) {
            server.answered()
            store(server, channel, programmes)
        } else if (online()) {
            server.failed(isRefused = error == LoadError.BAD_LOGIN)
        } else {
            server.forget(channel.key)
        }
    }

    private suspend fun store(server: Server, channel: Item, programmes: List<ShortProgramme>) {
        val id = channel.playlistId
        val epgId = streamGuideId(channel.key)
        val from = clock() - keptBefore
        val to = clock() + keptAfter
        val rows = programmes.filter { it.stop > from && it.start < to }.distinctBy { it.start }
            .map { Programme(id, epgId, it.start, it.stop, it.title) }
        if (rows.isEmpty()) return
        db.withTransaction {
            catalog.checkSource(id, server.secret)
            guide.deleteAsked(id, epgId, from)
            guide.addProgrammes(rows)
        }
    }
}
