package io.github.ensarhamzic.breeze.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** SQLite takes 999 values on older phones, and the query needs each id twice. */
private const val MAX_IDS = 450

/** What is on a channel, and what comes after it. */
data class NowNext(val now: Programme?, val next: Programme?)

/** The same with more than one program that comes after it. */
data class NowLater(val now: Programme?, val later: List<Programme>)

internal const val STREAM_PREFIX = "Stream:"

/** Picks what is stored under a [streamGuideId]. Unlike LIKE, GLOB tells capital letters apart. */
internal const val IS_OF_STREAM = "epgId GLOB '$STREAM_PREFIX*'"

/**
 * Where the programs are stored that the server was asked for about one Xtream channel, whether it has
 * a guide id or not. Apart from the guide, so that neither can take anything from the other. It is
 * never the same as a real id, because those have no capital letters.
 */
fun streamGuideId(key: String): String = STREAM_PREFIX + key

/** Where the programs of a channel can be, the better place first. */
private fun Item.guideIds(): List<String> =
    // Only a channel of an M3U list has an address of its own.
    listOfNotNull(epgId, if (url == null) streamGuideId(key) else null)

/** How the guide id of a channel is stored and compared, or null if there is nothing in [text]. */
fun guideId(text: String): String? = text.trim().lowercase(Locale.ROOT).ifEmpty { null }

private fun storedId(id: String): String = if (id.startsWith(STREAM_PREFIX)) id else guideId(id).orEmpty()

@Dao
interface GuideDao {
    /** Per channel every program that is on at [at], and the first one that starts later. */
    @Query(
        "SELECT playlistId, epgId, start, stop, title FROM Programme " +
            "WHERE playlistId = :playlistId AND epgId IN (:epgIds) AND start <= :at AND stop > :at " +
            // With MIN, SQLite takes the other columns from the row that has it.
            "UNION ALL SELECT playlistId, epgId, MIN(start) AS start, stop, title FROM Programme " +
            "WHERE playlistId = :playlistId AND epgId IN (:epgIds) AND start > :at GROUP BY epgId",
    )
    fun around(playlistId: Long, epgIds: List<String>, at: Long): Flow<List<Programme>>

    @Query(
        "SELECT * FROM Programme WHERE playlistId = :playlistId AND epgId = :epgId AND start > :at " +
            "ORDER BY start LIMIT :count",
    )
    fun after(playlistId: Long, epgId: String, at: Long, count: Int): Flow<List<Programme>>

    @Query(
        "SELECT * FROM Programme WHERE playlistId = :playlistId AND epgId = :epgId AND start < :to AND stop > :from " +
            "ORDER BY start",
    )
    fun between(playlistId: Long, epgId: String, from: Long, to: Long): Flow<List<Programme>>

    // What was asked for one channel. The caller puts these in a transaction.

    @Insert
    suspend fun addProgrammes(programmes: List<Programme>)

    /**
     * What goes on after [from] on [epgId], a [streamGuideId], and what is over at [at] for longer than [kept]
     * on every channel that was asked about, or than its archive goes back.
     */
    @Query(
        "DELETE FROM Programme WHERE playlistId = :playlistId AND $IS_OF_STREAM AND ((epgId = :epgId AND stop > :from) " +
            "OR (stop <= :at - :kept AND stop <= :at - 86400000 * IFNULL((SELECT archiveDays FROM Item " +
            "WHERE Item.playlistId = :playlistId AND type = 'LIVE' AND `key` = substr(Programme.epgId, 8)), 0)))",
    )
    suspend fun deleteAsked(playlistId: Long, epgId: String, from: Long, at: Long, kept: Long)
}

/**
 * What is on at [at] and what starts next, for each of [epgIds] as it was passed, also when nothing
 * is known. Ignores case. Emits again when the guide changes.
 */
fun GuideDao.nowNext(playlistId: Long, epgIds: List<String>, at: Long): Flow<Map<String, NowNext>> {
    if (epgIds.isEmpty()) return flowOf(emptyMap())
    val stored = epgIds.associateWith(::storedId)
    val parts = stored.values.distinct().chunked(MAX_IDS).map { around(playlistId, it, at) }
    return combine(parts) { found ->
        val programmes = found.flatMap { it }.groupBy { it.epgId }
        stored.mapValues { (_, id) ->
            val (started, later) = programmes[id].orEmpty().partition { it.start <= at }
            // If the guide has two at once, the one that began last is the more precise one.
            NowNext(started.maxByOrNull { it.start }, later.firstOrNull())
        }
    }.distinctUntilChanged()
}

/** The next [count] programs that start after [at], for one channel. */
fun GuideDao.later(playlistId: Long, epgId: String, at: Long, count: Int): Flow<List<Programme>> =
    after(playlistId, storedId(epgId), at, count).distinctUntilChanged()

/** What is on at [at] and what starts next on each of [channels] of one playlist, by the key of the channel. */
fun GuideDao.nowNextOn(channels: List<Item>, at: Long): Flow<Map<String, NowNext>> {
    val playlistId = channels.firstOrNull()?.playlistId ?: return flowOf(emptyMap())
    return nowNext(playlistId, channels.flatMap { it.guideIds() }, at).map { found ->
        channels.associate { channel ->
            val parts = channel.guideIds().map(found::getValue)
            val now = parts.firstNotNullOfOrNull { it.now }
            channel.key to NowNext(now, together(parts.map { listOfNotNull(it.next) }, now).firstOrNull())
        }
    }.distinctUntilChanged()
}

/** What is on [channel] at [at], and the next [count] programs. */
fun GuideDao.nowLaterOn(channel: Item, at: Long, count: Int): Flow<NowLater> {
    val ids = channel.guideIds()
    if (ids.isEmpty()) return flowOf(NowLater(null, emptyList()))
    val later = combine(ids.map { later(channel.playlistId, it, at, count) }) { it.toList() }
    return combine(nowNext(channel.playlistId, ids, at), later) { found, parts ->
        val now = ids.firstNotNullOfOrNull { found.getValue(it).now }
        NowLater(now, together(parts, now).take(count))
    }.distinctUntilChanged()
}

/** Programs that come after [now], in order. Of two at the same time, the one in the better part stays. */
private fun together(parts: List<List<Programme>>, now: Programme?): List<Programme> =
    parts.reduceOrNull { better, other ->
        better + other.filter { program ->
            (now == null || program.start >= now.stop) && better.none { it.start < program.stop && program.start < it.stop }
        }
    }.orEmpty().sortedBy { it.start }

/** Everything on [channel] that is on at some time from [from] until [to], in order. */
fun GuideDao.programsOn(channel: Item, from: Long, to: Long): Flow<List<Programme>> {
    val ids = channel.guideIds()
    if (ids.isEmpty()) return flowOf(emptyList())
    return combine(ids.map { between(channel.playlistId, storedId(it), from, to) }) { together(it.toList(), null) }
        .distinctUntilChanged()
}
