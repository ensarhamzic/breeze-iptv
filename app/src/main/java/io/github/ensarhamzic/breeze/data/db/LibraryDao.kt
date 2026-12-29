package io.github.ensarhamzic.breeze.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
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
    indices = [Index("playlistId", "type", "watchedAt")],
)
data class Watch(
    val playlistId: Long,
    val type: ItemType,
    val key: String,
    val episodeKey: String = "",
    val positionMs: Long,
    val durationMs: Long,
    val watchedAt: Long,
)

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

    /** Returns what was removed, for [restoreWatch]. */
    @Transaction
    open suspend fun removeRecent(playlistId: Long, type: ItemType, key: String): Watch? {
        val watch = watch(playlistId, type, key)
        deleteWatch(playlistId, type, key)
        return watch
    }

    /** Puts back what [removeRecent] returned, unless it has been watched again since. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun restoreWatch(watch: Watch)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun putWatch(watch: Watch)

    @Query(
        "SELECT * FROM Watch WHERE playlistId = :playlistId AND type = :type AND `key` = :key " +
            "ORDER BY watchedAt DESC LIMIT 1",
    )
    protected abstract suspend fun watch(playlistId: Long, type: ItemType, key: String): Watch?

    @Query("DELETE FROM Watch WHERE playlistId = :playlistId AND type = :type AND `key` = :key")
    protected abstract suspend fun deleteWatch(playlistId: Long, type: ItemType, key: String)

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
            "ORDER BY w.watchedAt DESC LIMIT $MAX_RECENT)",
    )
    protected abstract fun recentCount(playlistId: Long, type: ItemType): Flow<Int>

    // Lists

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

/** The items on [shelf], in pages. Loads again when they change. */
fun LibraryDao.items(playlistId: Long, type: ItemType, shelf: Shelf): PagingSource<Int, Item> =
    ShelfSource(this, playlistId, type, shelf)
