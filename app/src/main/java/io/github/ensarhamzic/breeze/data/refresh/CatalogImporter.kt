package io.github.ensarhamzic.breeze.data.refresh

import android.database.SQLException
import androidx.room.withTransaction
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Category
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.StagedCategory
import io.github.ensarhamzic.breeze.data.db.StagedEpisode
import io.github.ensarhamzic.breeze.data.db.StagedItem
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.m3u.M3uEntry
import io.github.ensarhamzic.breeze.data.m3u.SeriesPart
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.searchText
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8

/** The names given to what a server leaves without one. */
class CatalogLabels(val other: String, val untitled: String)

private const val BATCH = 1_000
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
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val catalog = db.catalogDao()
    private val staging = db.stagingDao()

    private val firstUse = Mutex()
    private var leftoversCleared = false

    /**
     * Returns the state the refresh ends in, and throws only on cancellation. [onCount] gets the
     * number of entries loaded so far. If the playlist gets a new source meanwhile, that one is
     * loaded instead; if the playlist is removed, nothing is left behind.
     */
    suspend fun refresh(
        playlistId: Long,
        acceptSmaller: Boolean,
        onCount: (Int) -> Unit,
    ): RefreshState {
        var accept = acceptSmaller
        while (true) {
            try {
                return attempt(playlistId, accept, onCount)
            } catch (e: SourceChangedException) {
                // What was accepted was the list of the old source.
                accept = false
            }
        }
    }

    private suspend fun attempt(
        playlistId: Long,
        acceptSmaller: Boolean,
        onCount: (Int) -> Unit,
    ): RefreshState {
        var loading: Import? = null
        return try {
            clearLeftovers()
            clear(playlistId)
            val playlist = catalog.playlist(playlistId) ?: return RefreshState.Idle
            loading = Import(playlist, acceptSmaller, Counter(onCount))
            loading.run()
        } catch (e: SourceChangedException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = loadError(e)
            loading?.fail(error) ?: RefreshState.Failed(error)
        } finally {
            withContext(NonCancellable) {
                try {
                    clear(playlistId)
                } catch (e: SQLException) {
                    // The next refresh starts by clearing again.
                }
            }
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

    /** Removes what an app that was killed during a refresh left behind. */
    private suspend fun clearLeftovers() = firstUse.withLock {
        if (leftoversCleared) return@withLock
        db.withTransaction {
            staging.clearAllItems()
            staging.clearAllCategories()
            staging.clearAllEpisodes()
        }
        leftoversCleared = true
    }

    private suspend fun clear(playlistId: Long) = db.withTransaction {
        staging.clearItems(playlistId)
        staging.clearCategories(playlistId)
        staging.clearEpisodes(playlistId)
    }

    /** One attempt at loading the source that [playlist] had when it was read. */
    private inner class Import(
        private val playlist: Playlist,
        private val acceptSmaller: Boolean,
        private val counter: Counter,
    ) {
        private val id = playlist.id

        /** Every write first checks that this is still what is stored. */
        private var secret = playlist.secret

        private var batch = Batch()
        private lateinit var fullBatches: SendChannel<Batch>

        suspend fun run(): RefreshState = when (val source = playlists.source(playlist)) {
            is Source.Xtream -> loadXtream(source)
            is Source.M3u -> loadM3u(source)
        }

        suspend fun fail(error: LoadError): RefreshState {
            val written = try {
                catalog.setLastError(id, secret, error.name) > 0
            } catch (e: SQLException) {
                // A full disk can refuse this too. The caller still learns the reason.
                true
            }
            if (!written) throw SourceChangedException()
            return RefreshState.Failed(error)
        }

        private suspend fun loadXtream(source: Source.Xtream): RefreshState {
            val account = xtream.account(source.login)
            secret = playlists.updateAccount(playlist, account) ?: throw SourceChangedException()
            val urls = StreamUrls(source)
            var kept: RefreshState.MuchSmaller? = null
            // Channels first: they are ready to watch while the rest is still loading.
            for (type in listOf(ItemType.LIVE, ItemType.MOVIE, ItemType.SERIES)) {
                loadXtream(source, type, urls)
                val smaller = replace(listOf(type)) ?: continue
                kept = RefreshState.MuchSmaller(
                    before = (kept?.before ?: 0) + smaller.before,
                    after = (kept?.after ?: 0) + smaller.after,
                )
            }
            return finish(kept, guideUrl = null)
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
                    )
                    countEntry()
                }
            }
        }

        private suspend fun loadM3u(source: Source.M3u): RefreshState {
            val urls = StreamUrls(source)
            var guideUrl: String? = null
            val types = ItemType.entries
            types.forEach(::addOther)
            stage {
                m3u.read(source.url) { entry ->
                    when (entry) {
                        is M3uEntry.Header -> guideUrl = guideUrl ?: entry.guideUrl
                        is M3uEntry.Media -> {
                            add(entry, urls)
                            countEntry()
                        }
                    }
                }
            }
            return finish(replace(types), guideUrl?.let { hideGuide(it, urls) })
        }

        /**
         * Runs [load] and writes its batches at the same time, which takes a third less time than
         * taking turns. Returns once everything is written; if either side fails, both stop.
         */
        private suspend fun stage(load: suspend () -> Unit) {
            coroutineScope {
                val batches = Channel<Batch>(capacity = 1)
                fullBatches = batches
                launch { for (full in batches) write(full) }
                load()
                sendBatch()
                batches.close()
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
                    key = shortHash(url),
                    name = entry.name,
                    logo = entry.logo?.let(urls::hide),
                    categoryKey = entry.group,
                    epgId = entry.epgId,
                    ext = extensionOf(url),
                    url = url,
                )
            }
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
        ) {
            batch.items += StagedItem(item(type, key, name, logo, categoryKey, epgId, ext, url))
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
                epgId = epgId?.trim()?.lowercase(Locale.ROOT)?.ifEmpty { null },
                ext = ext,
                url = url,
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
                    key = shortHash(url),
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
            checkSource()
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
         * that was not accepted, it changes nothing and returns the counts of all of them.
         */
        private suspend fun replace(types: List<ItemType>): RefreshState.MuchSmaller? =
            db.withTransaction {
                checkSource()
                val counts = types.map {
                    staging.currentCount(id, it) to staging.stagedCount(id, it)
                }
                if (!acceptSmaller && counts.any { (before, after) -> after * 2 < before }) {
                    return@withTransaction RefreshState.MuchSmaller(
                        before = counts.sumOf { it.first },
                        after = counts.sumOf { it.second },
                    )
                }
                for (type in types) {
                    staging.deleteItems(id, type)
                    staging.publishItems(id, type)
                    staging.deleteCategories(id, type)
                    staging.publishCategories(id, type)
                    if (type == ItemType.SERIES) {
                        staging.deleteEpisodes(id)
                        staging.publishEpisodes(id)
                    }
                }
                null
            }

        private suspend fun finish(kept: RefreshState.MuchSmaller?, guideUrl: String?): RefreshState {
            val written = if (kept == null) {
                catalog.setRefreshed(id, secret, clock(), guideUrl)
            } else {
                catalog.setLastError(id, secret, null)
            }
            if (written == 0) throw SourceChangedException()
            return kept ?: RefreshState.Idle
        }

        private suspend fun checkSource() {
            if (!catalog.hasSecret(id, secret)) throw SourceChangedException()
        }
    }
}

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

/** The playlist has a new source or is gone, so nothing more may be written about the old one. */
private class SourceChangedException : Exception()

/** What an insert returns for a row whose key was already there. */
private const val ALREADY_THERE = -1L

/** Counts entries, and passes the count on often enough to be watched but no more. */
private class Counter(private val onCount: (Int) -> Unit) {
    var count = 0
        private set

    private var published = TimeSource.Monotonic.markNow()

    init {
        onCount(0)
    }

    fun add() {
        count++
        if (published.elapsedNow() >= countInterval) publish()
    }

    fun publish() {
        published = TimeSource.Monotonic.markNow()
        onCount(count)
    }
}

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
