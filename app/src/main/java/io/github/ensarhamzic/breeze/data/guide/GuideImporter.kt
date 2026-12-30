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
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okio.Buffer
import okio.BufferedSource
import okio.Sink
import okio.buffer
import okio.sink
import okio.source

/** How long programs are kept after their end, and how far ahead. */
internal val keptBefore = 3.hours.inWholeMilliseconds
internal val keptAfter = 48.hours.inWholeMilliseconds
internal val dayMs = 24.hours.inWholeMilliseconds

/** How much of a guide is loaded. The largest one seen has 74 MB. */
private const val MAX_SIZE = 512L * 1024 * 1024

/** What stays free on the device, because the rest of it needs room too. */
private const val MIN_FREE = 200L * 1024 * 1024

/** How much is read at once, and after how much the free space is looked at again. */
private const val PIECE = 64L * 1024
private const val CHECK_EVERY = 1024L * 1024

/** Enough to tell whether something is a guide. */
private const val BEGINNING = 8L * 1024

/**
 * Loads the TV guide of a playlist: the programs of its channels, from three hours ago until two
 * days ahead. On a channel with an archive they go back as far as that, so that they can be watched. The old
 * guide stays until a new one has something for them.
 *
 * Some servers end the answer after a few seconds, whatever has arrived. So the guide goes to a file in
 * [folder] first, as fast as it comes, and into the database from there. If it is cut all the same, the
 * channels that are in it get their new programs, and the others keep what they have.
 *
 * Nothing else may be in [folder]. [maxSize] is how much of one guide is loaded.
 */
class GuideImporter(
    private val db: BreezeDb,
    private val playlists: PlaylistRepository,
    http: OkHttpClient,
    private val folder: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val freeSpace: () -> Long = folder::getUsableSpace,
    private val maxSize: Long = MAX_SIZE,
) {
    /** [secret] is that of the source the guide was for, or null if the playlist was gone. */
    private class Outcome(val succeeded: Boolean, val secret: ByteArray?)

    private val http = http.forLoading(readTimeout = 60.seconds)
    private val catalog = db.catalogDao()
    private val staging = db.stagingDao()
    private val leftovers = Leftovers {
        folder.listFiles()?.forEach { it.delete() }
        staging.clearAllProgrammes()
    }

    /** The running import of each playlist. It ends in null if it was cancelled. */
    private val runs = ConcurrentHashMap<Long, CompletableDeferred<Outcome?>>()

    /**
     * Returns whether something new is in place, also if it is only a part of a guide. Only a guide that
     * is complete counts as an update of the playlist. A failure only means that the old one stays, and
     * so does a playlist without a guide address. Throws only on cancellation and an [Error].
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

        /** From when programs are kept on the channels with an archive. */
        private lateinit var archives: Map<String, Long>

        /** Programs that were over then are not kept, by the days of the archive that a channel has at most. */
        private lateinit var limits: Map<Int, Long>

        /** The guide ids of the channels that no complete guide had programs for yet. */
        private lateinit var missing: MutableSet<String>

        suspend fun run(): Boolean {
            val addresses = addresses(playlist)
            missing = staging.guideIds(id).toHashSet()
            // A guide can be large, and without channels to look up all of it would be thrown away.
            if (addresses.isEmpty() || missing.isEmpty()) return false
            archives = staging.archives(id).associate { it.epgId to minOf(from, now - it.days * dayMs) }
            limits = mapOf(0 to from) + staging.archiveLengths(id).associateWith { minOf(from, now - it * dayMs) }
            var isComplete = true
            addresses.forEachIndexed { source, address ->
                if (!load(source, address, hasOthers = addresses.size > 1)) isComplete = false
            }
            // Then what failed or was cut makes no difference.
            if (missing.isEmpty()) isComplete = true
            return db.withTransaction {
                catalog.checkSource(id, playlist.secret)
                // The channels that no complete guide has get what there is of a cut one.
                staging.deleteUnneededCut(id)
                staging.takeCutBack(id)
                // Servers also send complete guides that are empty or out of date.
                val usable = staging.hasProgrammes(id)
                if (usable) {
                    if (isComplete) {
                        staging.deleteProgrammes(id, now)
                    } else {
                        staging.shortenReplacedProgrammes(id)
                        staging.deleteReplacedProgrammes(id)
                    }
                    for ((days, before) in limits) staging.deleteEndedProgrammes(id, before, days)
                    staging.publishProgrammes(id)
                    // An incomplete one is still due, so it is tried again soon.
                    if (isComplete && catalog.setGuideUpdated(id, playlist.secret, clock()) == 0) {
                        throw SourceChangedException()
                    }
                }
                staging.clearProgrammes(id)
                usable
            }
        }

        /**
         * Stages the usable programs of the guide at [address], as far as it arrives. Returns whether that
         * is all of it.
         */
        private suspend fun load(source: Int, address: String, hasOthers: Boolean): Boolean {
            // Named only by the number of the playlist, because the address can hold a login.
            val file = File(folder, "$id")
            try {
                download(address, file)
                return withContext(Dispatchers.IO) {
                    file.source().buffer().use { stage(source, it, hasOthers) }
                }
            } catch (e: IOException) {
                // It did not load, or the system has cleared the cache.
                return false
            } finally {
                file.delete()
            }
        }

        /**
         * Throws [LoadException] if nothing arrives. A download that breaks off or gets too large ends
         * like a complete one: whether it is one shows in the content.
         */
        private suspend fun download(address: String, file: File) {
            folder.mkdirs()
            if (freeSpace() < MIN_FREE) throw LoadException(LoadError.STORAGE)
            http.load(
                loadingRequest(address),
                badLoginCodes = emptySet(),
                thrownByCaller = { null },
                formatError = { e, _ -> LoadError.NOT_A_PLAYLIST.takeIf { e is NotAGuideException } },
            ) { body ->
                try {
                    file.sink().use { save(body, it) }
                } catch (e: IOException) {
                    // Cancelling ends the reading like this too.
                    currentCoroutineContext().ensureActive()
                }
            }
        }

        private suspend fun save(body: BufferedSource, file: Sink) {
            val piece = Buffer()
            val beginning = Buffer()
            var size = 0L
            var unchecked = 0L
            while (size < maxSize) {
                currentCoroutineContext().ensureActive()
                val count = body.read(piece, PIECE)
                if (count < 0) return
                if (beginning.size < BEGINNING) {
                    piece.copyTo(beginning)
                    if (beginning.size >= BEGINNING) checkBeginning(beginning.copy())
                }
                file.write(piece, count)
                size += count
                unchecked += count
                if (unchecked >= CHECK_EVERY) {
                    unchecked = 0
                    if (freeSpace() < MIN_FREE) return
                }
            }
        }

        /** Throws [NotAGuideException] for anything else, which could be a stream that never ends. */
        private fun checkBeginning(beginning: Buffer) {
            try {
                XmltvInput(beginning).close()
            } catch (e: IOException) {
                // It does not end here, so this says nothing.
            }
        }

        private suspend fun stage(source: Int, content: BufferedSource, hasOthers: Boolean): Boolean {
            val neighbors = Neighbors()
            val guide = Readable(parseXmltv(content))
            writeWhileLoading(::write) { batches ->
                var batch = ArrayList<StagedProgramme>(BATCH)
                while (true) {
                    val entry = guide.next() ?: break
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
                staging.deleteUnusedProgrammes(id, source)
                for ((days, before) in limits) staging.deleteEndedStaged(id, source, before, days)
                staging.deleteOutdated(id, source, from)
                if (guide.isBroken && hasOthers) {
                    staging.deleteAlreadyCut(id, source)
                    staging.setCutAside(id, source)
                }
            }
            if (!guide.isBroken) missing -= staging.stagedGuideIds(id, source).toSet()
            return !guide.isBroken
        }

        private fun isImpossible(entry: GuideEntry) =
            entry.title != null && entry.stop != null && entry.stop <= entry.start

        private fun from(channel: String): Long = archives[channel] ?: from

        /** Null if the program is outside of the kept time. */
        private fun row(source: Int, entry: GuideEntry): StagedProgramme? = when {
            entry.start >= to -> null
            entry.title == null -> if (entry.start > from(entry.channel)) endOnly(source, entry.channel, entry.start) else null
            entry.stop != null && entry.stop <= from(entry.channel) -> null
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
                if (entry.start <= from(entry.channel)) before.merge(entry.channel, entry.start, ::maxOf)
                if (entry.start >= to) after.merge(entry.channel, entry.start, ::minOf)
            }

            fun rows(source: Int): List<StagedProgramme> = (before.entries + after.entries)
                .map { (channel, start) -> endOnly(source, channel, start) }
        }
    }

    /** The programs of [guide] up to the place where it breaks off. */
    private class Readable(guide: Sequence<GuideEntry>) {
        private val entries = guide.iterator()

        /** Known at the end. */
        var isBroken = false
            private set

        /** Null at the end. Not to be called after that. */
        fun next(): GuideEntry? = try {
            if (entries.hasNext()) entries.next() else null
        } catch (e: NotAGuideException) {
            isBroken = true
            null
        } catch (e: IOException) {
            isBroken = true
            null
        }
    }
}
