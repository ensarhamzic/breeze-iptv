package io.github.ensarhamzic.breeze.data.refresh

import android.database.SQLException
import androidx.room.withTransaction
import io.github.ensarhamzic.breeze.data.Downloads
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Category
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.StagedCategory
import io.github.ensarhamzic.breeze.data.db.StagedEpisode
import io.github.ensarhamzic.breeze.data.db.StagedItem
import io.github.ensarhamzic.breeze.data.db.guideId
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.m3u.M3uCatchup
import io.github.ensarhamzic.breeze.data.m3u.M3uEntry
import io.github.ensarhamzic.breeze.data.m3u.SeriesPart
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.playlist.withoutSpelling
import io.github.ensarhamzic.breeze.data.searchText
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import io.github.ensarhamzic.breeze.data.xtream.MAX_ARCHIVE_DAYS
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.loginInLink
import io.github.ensarhamzic.breeze.playback.catchUpTemplates
import io.github.ensarhamzic.breeze.playback.needsZone
import io.github.ensarhamzic.breeze.playback.storedCatchUp
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8

/** The new counts of the types of [source] that would have become much smaller, and were held back. */
class TurnedDown(val source: Source, val counts: Map<ItemType, Int>)

/** How a refresh ended. [turnedDown] says what is behind a [RefreshState.MuchSmaller]. */
class RefreshResult(val state: RefreshState, val turnedDown: TurnedDown? = null)

/** The names given to what a server leaves without one. */
class CatalogLabels(val other: String, val untitled: String)

private val countInterval = 200.milliseconds

/** The key of the category for items without a known one. No server category has it. */
private const val NO_CATEGORY = ""

/**
 * Loads a playlist's list into the staging tables, and replaces the old list only with one that has
 * arrived in full. One playlist must not be imported twice at once; different ones can be.
 */
class CatalogImporter(
    private val db: BreezeDb,
    private val playlists: PlaylistRepository,
    private val xtream: XtreamClient,
    private val m3u: M3uClient,
    private val labels: CatalogLabels,
    private val downloads: Downloads,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val catalog = db.catalogDao()
    private val staging = db.stagingDao()

    private val leftovers = Leftovers {
        downloads.clear()
        db.withTransaction {
            staging.clearAllItems()
            staging.clearAllCategories()
            staging.clearAllEpisodes()
        }
    }

    /**
     * Throws only on cancellation and an [Error]. [accepted] is what the person has seen turned down
     * and wants all the same. [onCount] gets the number of entries loaded so far. [onClosing] is
     * called before the source is checked for the last time: a change after that needs a new refresh.
     * [onReplaced] gets each Xtream type that is in place, whether or not the rest follows.
     *
     * If the playlist gets a new source before that, the new one is loaded instead. If the playlist
     * is removed, nothing is left behind.
     */
    suspend fun refresh(
        playlistId: Long,
        accepted: TurnedDown?,
        onClosing: () -> Unit,
        onReplaced: (ItemType) -> Unit,
        onCount: (Int) -> Unit,
    ): RefreshResult {
        while (true) {
            try {
                return attempt(playlistId, accepted, onClosing, onReplaced, onCount)
            } catch (e: SourceChangedException) {
                // Once more, with what is stored now.
            }
        }
    }

    private suspend fun attempt(
        playlistId: Long,
        accepted: TurnedDown?,
        onClosing: () -> Unit,
        onReplaced: (ItemType) -> Unit,
        onCount: (Int) -> Unit,
    ): RefreshResult {
        var loading: Import? = null
        try {
            leftovers.clearOnce()
            clear(playlistId)
            val playlist = catalog.playlist(playlistId) ?: return RefreshResult(RefreshState.Idle)
            loading = Import(playlist, accepted, onClosing, onReplaced, Counter(onCount))
            return loading.run()
        } catch (e: Throwable) {
            withContext(NonCancellable) { clearIfPossible { clear(playlistId) } }
            if (e !is Exception || e is SourceChangedException || e is CancellationException) throw e
            onClosing()
            val error = loadError(e)
            loading?.fail(error)
            return RefreshResult(RefreshState.Failed(error))
        }
    }

    private fun loadError(e: Exception): LoadError = when (e) {
        is LoadException -> e.error
        is SQLException -> LoadError.STORAGE
        // Entering the login again is what helps.
        is SecretLostException -> LoadError.BAD_LOGIN
        // Content that no reader was prepared for.
        else -> LoadError.NOT_A_PLAYLIST
    }

    private suspend fun clear(playlistId: Long) = db.withTransaction {
        staging.clearItems(playlistId)
        staging.clearCategories(playlistId)
        staging.clearEpisodes(playlistId)
    }

    /** One attempt at loading the source that [playlist] had when it was read. */
    private inner class Import(
        private val playlist: Playlist,
        private val accepted: TurnedDown?,
        private val onClosing: () -> Unit,
        private val onReplaced: (ItemType) -> Unit,
        private val counter: Counter,
    ) {
        private val id = playlist.id

        /** Every write first checks that this is still what is stored. */
        private var secret = playlist.secret

        /** A link into an archive of an M3U list has the time as the clock of the server shows it. */
        private var needsServerZone = false

        private var batch = Batch()
        private lateinit var fullBatches: SendChannel<Batch>

        suspend fun run(): RefreshResult = when (val source = playlists.source(playlist)) {
            is Source.Xtream -> loadXtream(source)
            is Source.M3u -> loadM3u(source)
        }

        suspend fun fail(error: LoadError) {
            val written = try {
                catalog.setLastError(id, secret, error.name) > 0
            } catch (e: SQLException) {
                // A full disk can refuse this too. The caller still learns the reason.
                true
            }
            if (!written) throw SourceChangedException()
        }

        private suspend fun loadXtream(source: Source.Xtream): RefreshResult {
            val account = xtream.account(source.login)
            secret = playlists.updateAccount(playlist, account) ?: throw SourceChangedException()
            val urls = StreamUrls(source)
            val turnedDown = ArrayList<Smaller>()
            // Channels first: they are ready to watch while the rest is still loading.
            for (type in listOf(ItemType.LIVE, ItemType.MOVIE, ItemType.SERIES)) {
                loadXtream(source, type, urls)
                val smaller = replace(source, listOf(type))
                if (smaller == null) onReplaced(type) else turnedDown += smaller
            }
            val smaller = if (turnedDown.isEmpty()) null else turnedDown.reduce(Smaller::plus)
            clearIfPossible { clear(id) }
            onClosing()
            record(smaller, guideUrl = null)
            return result(source, smaller)
        }

        private suspend fun loadXtream(source: Source.Xtream, type: ItemType, urls: StreamUrls) {
            val known = HashSet<String>()
            for (category in xtream.categories(source.login, type)) {
                if (known.add(category.key)) addCategory(type, category.key, category.name, known.size)
            }
            addOther(type)
            stage {
                xtream.items(source.login, type) { entry ->
                    add(
                        type = type,
                        key = entry.key,
                        name = entry.name,
                        logo = entry.logo?.let(urls::hide),
                        categoryKey = entry.categoryKey?.takeIf { it in known } ?: NO_CATEGORY,
                        epgId = entry.epgId,
                        ext = entry.ext,
                        url = null,
                        archive = entry.archiveDays?.let { Archive(it, null) },
                    )
                    countEntry()
                }
            }
        }

        private suspend fun loadM3u(source: Source.M3u): RefreshResult {
            val urls = StreamUrls(source)
            var guideUrl: String? = null
            val types = ItemType.entries
            types.forEach(::addOther)
            stage {
                // Named only by the number of the playlist, because the address can hold a login.
                m3u.read(source.url, downloads, "$id", counter::arrive) { entry ->
                    when (entry) {
                        is M3uEntry.Header -> guideUrl = guideUrl ?: entry.guideUrl
                        is M3uEntry.Media -> {
                            add(entry, urls)
                            countEntry()
                        }
                    }
                }
            }
            val hiddenGuide = guideUrl?.let { hideGuide(it, urls) }
            val zone = if (needsServerZone) serverZone(source) else null
            onClosing()
            // All in one step, so that a list that is in place is never reported as failed.
            val smaller = db.withTransaction {
                val smaller = replace(source, types)
                clear(id)
                if (zone != null) catalog.setServerZone(id, secret, zone)
                record(smaller, hiddenGuide)
                smaller
            }
            return result(source, smaller)
        }

        /** For a list of an Xtream server, which is asked besides. Null if it does not say. */
        private suspend fun serverZone(source: Source.M3u): String? {
            val login = loginInLink(source.url) ?: return null
            return try {
                xtream.account(login).timeZone
            } catch (e: LoadException) {
                null
            }
        }

        /** Writes the batches that [load] fills while it goes on loading. */
        private suspend fun stage(load: suspend () -> Unit) {
            writeWhileLoading(::write) { batches ->
                fullBatches = batches
                load()
                sendBatch()
            }
            counter.publish()
        }

        private suspend fun countEntry() {
            counter.add()
            if (batch.items.size + batch.episodes.size >= BATCH) sendBatch()
        }

        private suspend fun sendBatch() {
            fullBatches.send(batch)
            batch = Batch()
        }

        private fun add(entry: M3uEntry.Media, urls: StreamUrls) {
            // A category is as old as its first entry, so that is its place too.
            if (entry.group != NO_CATEGORY && (entry.type to entry.group) !in batch.categories) {
                addCategory(entry.type, entry.group, entry.group, counter.count)
            }
            val url = urls.hide(entry.url)
            val part = entry.series
            if (part != null) {
                addEpisode(entry, part, url, urls)
            } else {
                add(
                    type = entry.type,
                    key = keyOf(url),
                    name = entry.name,
                    logo = entry.logo?.let(urls::hide),
                    categoryKey = entry.group,
                    epgId = entry.epgId,
                    ext = extensionOf(url),
                    url = url,
                    archive = entry.catchup?.let { archiveOf(it, entry.url, urls) },
                )
            }
        }

        private fun archiveOf(catchup: M3uCatchup, address: String, urls: StreamUrls): Archive? {
            // Without a number the list only does not say it.
            val days = catchup.days?.let { it.toDoubleOrNull()?.toInt() } ?: USUAL_ARCHIVE_DAYS
            val templates = if (days > 0) catchUpTemplates(catchup.type, catchup.source, address) else emptyList()
            if (templates.isEmpty()) return null
            if (templates.any(::needsZone)) needsServerZone = true
            return Archive(days.coerceAtMost(MAX_ARCHIVE_DAYS), storedCatchUp(catchup.type, templates.map(urls::hide)))
        }

        private fun add(
            type: ItemType,
            key: String,
            name: String,
            logo: String?,
            categoryKey: String,
            epgId: String?,
            ext: String?,
            url: String?,
            archive: Archive?,
        ) {
            batch.items += StagedItem(item(type, key, name, logo, categoryKey, epgId, ext, url, archive))
        }

        private fun item(
            type: ItemType,
            key: String,
            name: String,
            logo: String?,
            categoryKey: String,
            epgId: String?,
            ext: String?,
            url: String?,
            archive: Archive? = null,
        ): Item {
            val shown = name.ifBlank { labels.untitled }
            return Item(
                playlistId = id,
                type = type,
                key = key,
                name = shown,
                searchName = searchText(shown),
                logo = logo,
                categoryKey = categoryKey,
                position = counter.count,
                epgId = epgId?.let(::guideId),
                ext = ext,
                url = url,
                archiveDays = archive?.days,
                archiveUrl = archive?.url,
            )
        }

        private fun addEpisode(entry: M3uEntry.Media, part: SeriesPart, url: String, urls: StreamUrls) {
            // Remembered for a batch, because the episodes of a series usually follow each other.
            val series = batch.series.getOrPut(part.title to entry.group) {
                val key = shortHash(searchText(part.title) + "\n" + entry.group)
                item(ItemType.SERIES, key, part.title, null, entry.group, null, null, null)
            }
            batch.episodes += StagedEpisode(
                Episode(
                    playlistId = id,
                    seriesKey = series.key,
                    key = keyOf(url),
                    season = part.season,
                    number = part.number,
                    name = entry.name.ifBlank { labels.untitled },
                    ext = extensionOf(url),
                    url = url,
                ),
            )
            batch.episodeSeries += series.copy(logo = entry.logo?.let(urls::hide), position = counter.count)
        }

        /** Goes last, and like every category is left out if it stays without items. */
        private fun addOther(type: ItemType) = addCategory(type, NO_CATEGORY, labels.other, Int.MAX_VALUE)

        private fun addCategory(type: ItemType, key: String, name: String, position: Int) {
            val category = Category(id, type, key, name.ifBlank { labels.untitled }, position)
            batch.categories[type to key] = StagedCategory(category)
        }

        private suspend fun write(batch: Batch) = db.withTransaction {
            catalog.checkSource(id, secret)
            staging.addCategories(batch.categories.values.toList())
            staging.addItems(batch.items)
            if (batch.episodes.isNotEmpty()) writeEpisodes(batch)
        }

        private suspend fun writeEpisodes(batch: Batch) {
            val last = staging.lastEpisodeRow() ?: 0
            staging.addEpisodes(batch.episodes)
            val added = staging.episodeKeysAfter(last).toHashSet()
            // Only from episodes that were new, or a series could end up without any.
            val found = LinkedHashMap<String, Item>()
            batch.episodeSeries.forEachIndexed { index, item ->
                // Taken out, so that a repeat within the batch does not count either.
                if (!added.remove(batch.episodes[index].episode.key)) return@forEachIndexed
                val first = found.getOrPut(item.key) { item }
                if (first.logo == null && item.logo != null) {
                    found[item.key] = first.copy(logo = item.logo)
                }
            }
            val all = found.values.toList()
            staging.addSeries(all.map(::StagedItem)).forEachIndexed { index, row ->
                val logo = all[index].logo
                if (row == ALREADY_THERE && logo != null) {
                    staging.addMissingSeriesLogo(id, all[index].key, logo)
                }
            }
        }

        /**
         * Replaces the old rows of [types] in one step. If one of them has become much smaller and
         * that was not accepted, it changes nothing and returns the counts.
         */
        private suspend fun replace(source: Source, types: List<ItemType>): Smaller? =
            db.withTransaction {
                catalog.checkSource(id, secret)
                val before = types.associateWith { staging.currentCount(id, it) }
                val after = types.associateWith { staging.stagedCount(id, it) }
                // Accepting the list of an earlier source says nothing about this one.
                val shown = accepted?.takeIf { it.source == source }?.counts.orEmpty()
                val smaller = after.filter { (type, count) -> isMuchSmaller(before.getValue(type), count) }
                // An accepted type is held against what the person saw, which an empty list passes
                // only if they saw an empty one.
                val turnedDown = smaller.any { (type, count) ->
                    type !in shown || isMuchSmaller(shown.getValue(type), count)
                }
                if (turnedDown) {
                    // The accepted ones too: they are held back as well, and accepting these counts
                    // has to be enough the next time.
                    return@withTransaction Smaller(before.filterKeys { it in smaller }, smaller)
                }
                for (type in types) {
                    staging.deleteItems(id, type)
                    staging.publishItems(id, type)
                    staging.deleteCategories(id, type)
                    staging.publishCategories(id, type)
                    if (type == ItemType.SERIES) {
                        if (source is Source.M3u) {
                            staging.deleteEpisodes(id)
                            staging.publishEpisodes(id)
                        } else {
                            staging.deleteLeftEpisodes(id)
                        }
                    }
                }
                null
            }

        private suspend fun record(smaller: Smaller?, guideUrl: String?) {
            val written = if (smaller == null) {
                catalog.setRefreshed(id, secret, clock(), guideUrl)
            } else {
                catalog.setLastError(id, secret, null)
            }
            if (written == 0) throw SourceChangedException()
        }

        private fun result(source: Source, smaller: Smaller?): RefreshResult =
            if (smaller == null) {
                RefreshResult(RefreshState.Idle)
            } else {
                RefreshResult(
                    RefreshState.MuchSmaller(smaller.types()),
                    TurnedDown(source, smaller.after),
                )
            }
    }
}

private fun isMuchSmaller(before: Int, after: Int) = after * 2 < before

/** The old and new counts of the types that would become much smaller, and were held back. */
private class Smaller(val before: Map<ItemType, Int>, val after: Map<ItemType, Int>) {
    operator fun plus(other: Smaller) = Smaller(before + other.before, after + other.after)

    fun types(): List<Shrunk> = before.map { (type, count) -> Shrunk(type, count, after.getValue(type)) }
}

/** [url] is [Item.archiveUrl]. */
private class Archive(val days: Int, val url: String?)

/** For a list that names an archive but not how long it is. */
private const val USUAL_ARCHIVE_DAYS = 5

/** What is written in one transaction. */
private class Batch {
    val items = ArrayList<StagedItem>()
    val categories = LinkedHashMap<Pair<ItemType, String>, StagedCategory>()
    val episodes = ArrayList<StagedEpisode>()

    /** The series of the episode at the same position in [episodes]. */
    val episodeSeries = ArrayList<Item>()

    /** By title and group. */
    val series = HashMap<Pair<String, String>, Item>()
}

/** What an insert returns for a row whose key was already there. */
private const val ALREADY_THERE = -1L

/**
 * Counts entries, and passes the count on often enough to be watched but no more. While a list arrives, it
 * passes on how many have arrived, and that stays until more than those are read.
 */
private class Counter(private val onCount: (Int) -> Unit) {
    var count = 0
        private set

    private var arrived = 0
    private var published = TimeSource.Monotonic.markNow()

    init {
        onCount(0)
    }

    fun add() {
        count++
        publishIfDue()
    }

    fun arrive(entries: Int) {
        arrived += entries
        publishIfDue()
    }

    private fun publishIfDue() {
        if (published.elapsedNow() < countInterval) return
        published = TimeSource.Monotonic.markNow()
        onCount(maxOf(count, arrived))
    }

    /** The true count, at the end. */
    fun publish() = onCount(count)
}

/** Favorites hold on to it, so it must not change with the password. */
private fun keyOf(hiddenUrl: String): String = shortHash(withoutSpelling(hiddenUrl))

private fun shortHash(text: String): String = text.encodeUtf8().sha256().substring(0, 8).hex()

private const val MAX_EXTENSION = 4

/** Takes the hidden link, so that the end of a login cannot be mistaken for an extension. */
private fun extensionOf(hiddenUrl: String): String? {
    val path = hiddenUrl.substringBefore('?').substringBefore('#').substringAfter("://")
    val extension = path.substringAfter('/', "").substringAfterLast('/').substringAfterLast('.', "")
    return extension.lowercase(Locale.ROOT)
        .takeIf { it.length in 2..MAX_EXTENSION && it.all { c -> c in 'a'..'z' || c in '0'..'9' } }
}

/** A header can name several addresses, separated by commas, and each can hold the login. */
private val nextAddress = Regex(""",(?=\s*[A-Za-z][A-Za-z0-9+.-]*://)""")

private fun hideGuide(guideUrl: String, urls: StreamUrls): String =
    guideUrl.split(nextAddress).joinToString("\n") { urls.hide(it.trim()) }
