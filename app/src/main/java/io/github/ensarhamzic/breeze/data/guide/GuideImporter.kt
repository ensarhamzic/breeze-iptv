package io.github.ensarhamzic.breeze.data.guide

import androidx.room.withTransaction
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.StagedProgramme
import io.github.ensarhamzic.breeze.data.forLoading
import io.github.ensarhamzic.breeze.data.load
import io.github.ensarhamzic.breeze.data.loadingRequest
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.refresh.BATCH
import io.github.ensarhamzic.breeze.data.refresh.Leftovers
import io.github.ensarhamzic.breeze.data.refresh.SourceChangedException
import io.github.ensarhamzic.breeze.data.refresh.checkSource
import io.github.ensarhamzic.breeze.data.refresh.clearIfPossible
import io.github.ensarhamzic.breeze.data.refresh.writeWhileLoading
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okio.BufferedSource

private val keptBefore = 3.hours.inWholeMilliseconds
private val keptAfter = 48.hours.inWholeMilliseconds

/**
 * Loads the TV guide of a playlist: the programs of its channels, from three hours ago until two
 * days ahead. The old guide stays until a new one has arrived in full and has something for them.
 */
class GuideImporter(
    private val db: BreezeDb,
    private val playlists: PlaylistRepository,
    http: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** [secret] is that of the source the guide was for, or null if the playlist was gone. */
    private class Outcome(val succeeded: Boolean, val secret: ByteArray?)

    private val http = http.forLoading(readTimeout = 60.seconds)
    private val catalog = db.catalogDao()
    private val staging = db.stagingDao()
    private val leftovers = Leftovers { staging.clearAllProgrammes() }

    /** The running import of each playlist. It ends in null if it was cancelled. */
    private val runs = ConcurrentHashMap<Long, CompletableDeferred<Outcome?>>()

    /**
     * Returns whether a new guide is in place. A failure only means that the old one stays, and so
     * does a playlist without a guide address. Throws only on cancellation and an [Error].
     *
     * A call during another one for the same playlist waits for that one, and does the work itself
     * only if the other was cancelled or was about a source that has since been replaced.
     */
    suspend fun refresh(playlistId: Long): Boolean {
        while (true) {
            val run = CompletableDeferred<Outcome?>()
            val running = runs.putIfAbsent(playlistId, run)
            if (running == null) {
                var outcome: Outcome? = null
                try {
                    outcome = import(playlistId)
                    return outcome.succeeded
                } finally {
                    runs.remove(playlistId)
                    run.complete(outcome)
                }
            }
            val outcome = running.await() ?: continue
            if (outcome.secret == null || catalog.hasSecret(playlistId, outcome.secret)) return outcome.succeeded
        }
    }

    /**
     * Whether a refresh of [playlist] would ask a server for anything: it has a guide address and
     * channels to look up. False also if the saved login cannot be read.
     */
    suspend fun hasSomethingToLoad(playlist: Playlist): Boolean = try {
        staging.guideIds(playlist.id).isNotEmpty() && addresses(playlist).isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private suspend fun addresses(playlist: Playlist): List<String> =
        StreamUrls(playlists.source(playlist)).guides(playlist.guideUrl)

    private suspend fun import(playlistId: Long): Outcome {
        var secret: ByteArray? = null
        try {
            leftovers.clearOnce()
            staging.clearProgrammes(playlistId)
            val playlist = catalog.playlist(playlistId) ?: return Outcome(false, null)
            secret = playlist.secret
            return Outcome(Import(playlist).run(), secret)
        } catch (e: Throwable) {
            withContext(NonCancellable) { clearIfPossible { staging.clearProgrammes(playlistId) } }
            if (e !is Exception || e is CancellationException) throw e
            return Outcome(false, secret)
        }
    }

    /** One import for the source that [playlist] had when it was read. */
    private inner class Import(private val playlist: Playlist) {
        private val id = playlist.id
        private val now = clock()
        private val from = now - keptBefore
        private val to = now + keptAfter

        /** The guide ids of the channels that no address had programs for yet. */
        private lateinit var missing: MutableSet<String>

        suspend fun run(): Boolean {
            val addresses = addresses(playlist)
            missing = staging.guideIds(id).toHashSet()
            // A guide can be large, and without channels to look up all of it would be thrown away.
            if (addresses.isEmpty() || missing.isEmpty()) return false
            addresses.forEachIndexed { source, address -> load(source, address) }
            return db.withTransaction {
                catalog.checkSource(id, playlist.secret)
                // Servers also send complete guides that are empty or out of date.
                val usable = staging.hasProgrammes(id)
                if (usable) {
                    staging.deleteProgrammes(id)
                    staging.publishProgrammes(id)
                    if (catalog.setGuideUpdated(id, playlist.secret, clock()) == 0) throw SourceChangedException()
                }
                staging.clearProgrammes(id)
                usable
            }
        }

        /** Stages the usable programs of the guide at [address], or nothing if it does not arrive in full. */
        private suspend fun load(source: Int, address: String) {
            try {
                http.load(
                    loadingRequest(address),
                    badLoginCodes = emptySet(),
                    thrownByCaller = { null },
                    formatError = { e, _ -> LoadError.NOT_A_PLAYLIST.takeIf { e is NotAGuideException } },
                ) { body -> stage(source, body) }
            } catch (e: LoadException) {
                staging.clearProgrammes(id, source)
                return
            }
            missing -= staging.stagedGuideIds(id, source).toSet()
        }

        private suspend fun stage(source: Int, body: BufferedSource) {
            val neighbors = Neighbors()
            writeWhileLoading(::write) { batches ->
                var batch = ArrayList<StagedProgramme>(BATCH)
                for (entry in parseXmltv(body)) {
                    currentCoroutineContext().ensureActive()
                    if (entry.channel !in missing || isImpossible(entry)) continue
                    neighbors.add(entry)
                    batch += row(source, entry) ?: continue
                    if (batch.size >= BATCH) {
                        batches.send(batch)
                        batch = ArrayList(BATCH)
                    }
                }
                batches.send(batch)
            }
            db.withTransaction {
                catalog.checkSource(id, playlist.secret)
                staging.addProgrammes(neighbors.rows(source))
                staging.fillMissingStops(id, source)
                staging.deleteUnusedProgrammes(id, source, from)
            }
        }

        private fun isImpossible(entry: GuideEntry) =
            entry.title != null && entry.stop != null && entry.stop <= entry.start

        /** Null if the program is outside of the kept time. */
        private fun row(source: Int, entry: GuideEntry): StagedProgramme? = when {
            entry.start >= to -> null
            entry.title == null -> if (entry.start > from) endOnly(source, entry.channel, entry.start) else null
            entry.stop != null && entry.stop <= from -> null
            else -> StagedProgramme(id, source, entry.channel, entry.start, false, entry.stop, entry.title)
        }

        private fun endOnly(source: Int, channel: String, start: Long) =
            StagedProgramme(id, source, channel, start, true, null, "")

        private suspend fun write(batch: List<StagedProgramme>) = db.withTransaction {
            catalog.checkSource(id, playlist.secret)
            staging.addProgrammes(batch)
        }

        /**
         * The starts closest to the kept time on both sides. A program without a stop can end at one
         * of them, although the program that starts there is not kept.
         */
        private inner class Neighbors {
            private val before = HashMap<String, Long>()
            private val after = HashMap<String, Long>()

            fun add(entry: GuideEntry) {
                if (entry.start <= from) before.merge(entry.channel, entry.start, ::maxOf)
                if (entry.start >= to) after.merge(entry.channel, entry.start, ::minOf)
            }

            fun rows(source: Int): List<StagedProgramme> = (before.entries + after.entries)
                .map { (channel, start) -> endOnly(source, channel, start) }
        }
    }
}
