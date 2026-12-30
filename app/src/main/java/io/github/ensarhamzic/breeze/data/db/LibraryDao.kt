package io.github.ensarhamzic.breeze.data.db

import androidx.paging.PagingSource
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomRawQuery
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first

// What the person made of a playlist. These rows name items and categories without a foreign key to
// them, so they survive a refresh, and also a channel that is away for a while.

/** Missing numbers in [position] mean nothing. */
@Entity(
    primaryKeys = ["playlistId", "type", "key"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("playlistId", "type", "position")],
)
data class Favorite(val playlistId: Long, val type: ItemType, val key: String, val position: Int)

@Entity(
    primaryKeys = ["playlistId", "type", "key"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class HiddenCategory(val playlistId: Long, val type: ItemType, val key: String)

@Entity(
    primaryKeys = ["playlistId", "type", "key", "episodeKey"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("playlistId", "type", "inRecent", "watchedAt")],
)
data class Watch(
    val playlistId: Long,
    val type: ItemType,
    val key: String,
    val episodeKey: String = "",
    val positionMs: Long,
    val durationMs: Long,
    val watchedAt: Long,
    /** False after it was taken off that list. The progress stays. */
    val inRecent: Boolean = true,
    /** The same for what is offered to be continued. */
    @ColumnInfo(defaultValue = "1") val inContinue: Boolean = true,
)

/** A movie, or a series with the episode that was watched last, and how far. */
data class LastWatch(@Embedded val item: Item, val episodeKey: String, val positionMs: Long, val durationMs: Long)

/** One of the lists of a tab. */
sealed interface Shelf {
    data object All : Shelf

    data object Favorites : Shelf

    data object Recent : Shelf

    /** The items without a category are in the one with the key "". */
    data class Of(val categoryKey: String) : Shelf
}

data class CategoryCount(val key: String, val name: String, val count: Int, val isHidden: Boolean)

/** The lists there are, each with what it shows. Categories are in the order of the server. */
data class Shelves(
    val categories: List<CategoryCount>,
    val hidden: List<CategoryCount>,
    val favorites: Int,
    val recent: Int,
) {
    val all: Int = categories.sumOf { it.count }

    /** The visible category with this key. */
    fun category(key: String): CategoryCount? = categories.firstOrNull { it.key == key }

    fun count(shelf: Shelf): Int = when (shelf) {
        Shelf.All -> all
        Shelf.Favorites -> favorites
        Shelf.Recent -> recent
        is Shelf.Of -> category(shelf.categoryKey)?.count ?: 0
    }
}

/** How many movies or series are looked at to find those that are not finished. */
private const val LOOKED_AT = 200

/** How many channels are remembered, so that ten are left when some are missing. */
private const val REMEMBERED_CHANNELS = 50

@Dao
abstract class LibraryDao(internal val db: BreezeDb) {
    // Favorites

    @Transaction
    open suspend fun setFavorite(playlistId: Long, type: ItemType, key: String, on: Boolean) {
        if (!on) return deleteFavorite(playlistId, type, key)
        // Ignored if it is there already, so it keeps its place.
        addFavorite(Favorite(playlistId, type, key, (lastFavorite(playlistId, type) ?: -1) + 1))
    }

    /**
     * Puts the favorites in the order of [visibleKeys]. Those that are not in there stay behind the
     * one they were behind before, or in front.
     */
    @Transaction
    open suspend fun reorderFavorites(playlistId: Long, type: ItemType, visibleKeys: List<String>) {
        val stored = allFavoriteKeys(playlistId, type)
        val moved = visibleKeys.toSet() intersect stored.toSet()
        val followers = HashMap<String?, MutableList<String>>()
        var leader: String? = null
        for (key in stored) {
            if (key in moved) leader = key else followers.getOrPut(leader) { ArrayList() } += key
        }
        val ordered = followers[null].orEmpty() + moved.flatMap { listOf(it) + followers[it].orEmpty() }
        ordered.forEachIndexed { position, key -> moveFavorite(playlistId, type, key, position) }
    }

    /** Also those that the playlist does not have right now. */
    @Query("SELECT `key` FROM Favorite WHERE playlistId = :playlistId AND type = :type")
    abstract fun favoriteKeys(playlistId: Long, type: ItemType): Flow<List<String>>

    @Query("SELECT `key` FROM Favorite WHERE playlistId = :playlistId AND type = :type ORDER BY position")
    protected abstract suspend fun allFavoriteKeys(playlistId: Long, type: ItemType): List<String>

    @Query("SELECT MAX(position) FROM Favorite WHERE playlistId = :playlistId AND type = :type")
    protected abstract suspend fun lastFavorite(playlistId: Long, type: ItemType): Int?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun addFavorite(favorite: Favorite)

    @Query("DELETE FROM Favorite WHERE playlistId = :playlistId AND type = :type AND `key` = :key")
    protected abstract suspend fun deleteFavorite(playlistId: Long, type: ItemType, key: String)

    @Query(
        "UPDATE Favorite SET position = :position " +
            "WHERE playlistId = :playlistId AND type = :type AND `key` = :key",
    )
    protected abstract suspend fun moveFavorite(playlistId: Long, type: ItemType, key: String, position: Int)

    // Watched

    @Transaction
    open suspend fun recordWatch(watch: Watch) {
        putWatch(watch)
        // Movies and episodes keep theirs, because it also says where to go on.
        if (watch.type == ItemType.LIVE) forgetOldWatches(watch.playlistId, watch.type, REMEMBERED_CHANNELS)
    }

    /**
     * Takes an item off the recent ones. A channel is forgotten; a movie and all episodes of a series
     * keep their progress. Returns what was removed, for [restoreRecent].
     */
    @Transaction
    open suspend fun removeRecent(playlistId: Long, type: ItemType, key: String): List<Watch> {
        val removed = recentWatches(playlistId, type, key)
        if (type == ItemType.LIVE) deleteWatches(playlistId, type, key) else hideWatches(playlistId, type, key)
        return removed
    }

    /** Puts back what [removeRecent] returned. What has been watched again since stays as it is. */
    @Transaction
    open suspend fun restoreRecent(removed: List<Watch>) {
        addMissingWatches(removed)
        for (watch in removed) showWatch(watch.playlistId, watch.type, watch.key, watch.episodeKey)
    }

    @Query("SELECT * FROM Watch WHERE playlistId = :playlistId AND type = :type AND `key` = :key AND episodeKey = :episodeKey")
    abstract suspend fun watch(playlistId: Long, type: ItemType, key: String, episodeKey: String): Watch?

    /** Of a movie at most one, of a series one for each episode that was watched. */
    @Query("SELECT * FROM Watch WHERE playlistId = :playlistId AND type = :type AND `key` = :key")
    abstract fun watches(playlistId: Long, type: ItemType, key: String): Flow<List<Watch>>

    /** The newest first. Without those that were taken off with [removeFromContinue]. */
    @Query(
        "SELECT i.*, w.episodeKey, w.positionMs, w.durationMs FROM $RECENT " +
            "WHERE w.playlistId = :playlistId AND w.type = :type AND $TO_CONTINUE ORDER BY w.watchedAt DESC LIMIT $LOOKED_AT",
    )
    abstract suspend fun lastWatches(playlistId: Long, type: ItemType): List<LastWatch>

    /** Until it is watched again. Returns what was removed, for [restoreContinue]. */
    @Transaction
    open suspend fun removeFromContinue(playlistId: Long, type: ItemType, key: String): List<Watch> {
        val removed = watchesNow(playlistId, type, key).filter { it.inContinue }
        for (watch in removed) setInContinue(playlistId, type, key, watch.episodeKey, false)
        return removed
    }

    @Transaction
    open suspend fun restoreContinue(removed: List<Watch>) {
        for (watch in removed) setInContinue(watch.playlistId, watch.type, watch.key, watch.episodeKey, true)
    }

    @Query("SELECT * FROM Watch WHERE playlistId = :playlistId AND type = :type AND `key` = :key")
    protected abstract suspend fun watchesNow(playlistId: Long, type: ItemType, key: String): List<Watch>

    @Query(
        "UPDATE Watch SET inContinue = :on WHERE playlistId = :playlistId AND type = :type AND `key` = :key " +
            "AND episodeKey = :episodeKey",
    )
    protected abstract suspend fun setInContinue(playlistId: Long, type: ItemType, key: String, episodeKey: String, on: Boolean)

    @Query("UPDATE Watch SET inRecent = 0 WHERE playlistId = :playlistId AND type = :type AND `key` = :key")
    protected abstract suspend fun hideWatches(playlistId: Long, type: ItemType, key: String)

    @Query(
        "UPDATE Watch SET inRecent = 1 WHERE playlistId = :playlistId AND type = :type AND `key` = :key " +
            "AND episodeKey = :episodeKey",
    )
    protected abstract suspend fun showWatch(playlistId: Long, type: ItemType, key: String, episodeKey: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun addMissingWatches(watches: List<Watch>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun putWatch(watch: Watch)

    @Query("SELECT * FROM Watch WHERE playlistId = :playlistId AND type = :type AND `key` = :key AND inRecent = 1")
    protected abstract suspend fun recentWatches(playlistId: Long, type: ItemType, key: String): List<Watch>

    @Query("DELETE FROM Watch WHERE playlistId = :playlistId AND type = :type AND `key` = :key")
    protected abstract suspend fun deleteWatches(playlistId: Long, type: ItemType, key: String)

    @Query(
        "DELETE FROM Watch WHERE playlistId = :playlistId AND type = :type AND rowid NOT IN (" +
            "SELECT rowid FROM Watch WHERE playlistId = :playlistId AND type = :type " +
            "ORDER BY watchedAt DESC LIMIT :kept)",
    )
    protected abstract suspend fun forgetOldWatches(playlistId: Long, type: ItemType, kept: Int)

    // Categories

    suspend fun setHidden(playlistId: Long, type: ItemType, categoryKey: String, hidden: Boolean) {
        val category = HiddenCategory(playlistId, type, categoryKey)
        if (hidden) hide(category) else show(playlistId, type, categoryKey)
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun hide(category: HiddenCategory)

    @Query("DELETE FROM HiddenCategory WHERE playlistId = :playlistId AND type = :type AND `key` = :key")
    protected abstract suspend fun show(playlistId: Long, type: ItemType, key: String)

    /** Emits again when any of it changes. */
    fun shelves(playlistId: Long, type: ItemType): Flow<Shelves> = combine(
        categories(playlistId, type),
        favoriteCount(playlistId, type),
        recentCount(playlistId, type),
    ) { categories, favorites, recent ->
        val (hidden, visible) = categories.partition { it.isHidden }
        Shelves(visible, hidden, favorites, recent)
    }.distinctUntilChanged()

    // In one query, so that the names and the counts are always of the same list.
    @Query(
        "SELECT c.`key`, c.name, (SELECT COUNT(*) FROM Item AS i WHERE i.playlistId = c.playlistId " +
            "AND i.type = c.type AND i.categoryKey = c.`key`) AS count, " +
            "EXISTS (SELECT 1 FROM HiddenCategory AS h WHERE h.playlistId = c.playlistId " +
            "AND h.type = c.type AND h.`key` = c.`key`) AS isHidden " +
            "FROM Category AS c WHERE c.playlistId = :playlistId AND c.type = :type ORDER BY c.position",
    )
    protected abstract fun categories(playlistId: Long, type: ItemType): Flow<List<CategoryCount>>

    @Query("SELECT COUNT(*) FROM $FAVORITES WHERE f.playlistId = :playlistId AND f.type = :type")
    protected abstract fun favoriteCount(playlistId: Long, type: ItemType): Flow<Int>

    @Query(
        "SELECT COUNT(*) FROM (SELECT 1 FROM $RECENT WHERE w.playlistId = :playlistId AND w.type = :type " +
            "AND $IN_RECENT ORDER BY w.watchedAt DESC LIMIT $MAX_RECENT)",
    )
    protected abstract fun recentCount(playlistId: Long, type: ItemType): Flow<Int>

    // Lists

    /** Null while the playlist does not have it. */
    @Query("SELECT * FROM Item WHERE playlistId = :playlistId AND type = :type AND `key` = :key")
    abstract fun item(playlistId: Long, type: ItemType, key: String): Flow<Item?>

    /** All favorites that the playlist has right now, in their order. */
    @Query("SELECT i.* FROM $FAVORITES WHERE f.playlistId = :playlistId AND f.type = :type ORDER BY f.position")
    abstract suspend fun favorites(playlistId: Long, type: ItemType): List<Item>

    @RawQuery
    internal abstract suspend fun rows(query: RoomRawQuery): List<Item>

    @RawQuery
    internal abstract suspend fun number(query: RoomRawQuery): Int

    @Query("SELECT `key` FROM Item WHERE playlistId = :playlistId AND type = :type AND `key` IN (:keys)")
    internal abstract suspend fun existing(playlistId: Long, type: ItemType, keys: List<String>): List<String>
}

/** [place] in a list of the item that was number [index] of those that were looked for. */
class Found(val index: Int, val place: Int)

/** Where the first of [keys] that is still there is now. Not for the lists that are short. */
suspend fun LibraryDao.placeOf(playlistId: Long, type: ItemType, shelf: Shelf, keys: List<String>): Found? {
    if (keys.isEmpty() || shelf == Shelf.Favorites || shelf == Shelf.Recent) return null
    val existing = existing(playlistId, type, keys).toSet()
    val index = keys.indexOfFirst { it in existing }
    if (index < 0) return null
    return Found(index, number(placeQuery(playlistId, type, shelf, keys[index]).toRoom()))
}

/** An item with its place in a list. */
class Placed(val item: Item, val place: Int)

/** Everything on a shelf that is short: the favorites, and what was watched recently. */
private suspend fun LibraryDao.shortList(playlistId: Long, type: ItemType, shelf: Shelf): List<Item> {
    val all = number(countQuery(playlistId, type, shelf).toRoom())
    return rows(pageQuery(playlistId, type, shelf, 0, all).toRoom())
}

/** The keys of what was watched recently, the last one first. */
suspend fun LibraryDao.recentKeys(playlistId: Long, type: ItemType): List<String> =
    shortList(playlistId, type, Shelf.Recent).map { it.key }

/**
 * The item [step] places after the one with [key] in [order], which is how what was watched recently
 * was ordered before. Those that are no longer there are skipped. Null if there is no other one.
 */
suspend fun LibraryDao.recentNeighbor(order: List<String>, playlistId: Long, type: ItemType, key: String, step: Int): Item? {
    val recent = shortList(playlistId, type, Shelf.Recent).associateBy { it.key }
    val from = order.indexOf(key)
    return (1 until order.size).firstNotNullOfOrNull { recent[order[(from + it * step).mod(order.size)]] }
}

/** The same for an [order] that comes from a search, where only the playlist can take something away. */
suspend fun LibraryDao.neighborIn(order: List<String>, playlistId: Long, type: ItemType, key: String, step: Int): Item? {
    val existing = existing(playlistId, type, order).toSet()
    val from = order.indexOf(key)
    val next = (1 until order.size).map { order[(from + it * step).mod(order.size)] }.firstOrNull { it in existing }
    return next?.let { item(playlistId, type, it).first() }
}

/** The place of an item on [shelf], or null if it is not there. */
suspend fun LibraryDao.placeOn(playlistId: Long, type: ItemType, shelf: Shelf, key: String): Int? {
    if (shelf == Shelf.Favorites || shelf == Shelf.Recent) {
        return shortList(playlistId, type, shelf).indexOfFirst { it.key == key }.takeIf { it >= 0 }
    }
    if (number(hasQuery(playlistId, type, shelf, key).toRoom()) == 0) return null
    return number(placeQuery(playlistId, type, shelf, key).toRoom())
}

/**
 * The item [step] places after the one with [key] on [shelf]; after the last one comes the first. If
 * that item is no longer there, it counts from [lastPlace], where it was. Null if the list is empty.
 */
suspend fun LibraryDao.neighbor(
    playlistId: Long, type: ItemType, shelf: Shelf, key: String, step: Int, lastPlace: Int,
): Placed? {
    val count = number(countQuery(playlistId, type, shelf).toRoom())
    if (count == 0) return null
    val from = placeOn(playlistId, type, shelf, key)
        // The one that came after it has moved into its place.
        ?: if (step > 0) lastPlace - 1 else lastPlace
    val place = (from + step).mod(count)
    return rows(pageQuery(playlistId, type, shelf, place, 1).toRoom()).firstOrNull()?.let { Placed(it, place) }
}

/** The items on [shelf], in pages. Loads again when they change. */
fun LibraryDao.items(playlistId: Long, type: ItemType, shelf: Shelf): PagingSource<Int, Item> =
    ShelfSource(this, playlistId, type, shelf)
