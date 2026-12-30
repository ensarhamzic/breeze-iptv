package io.github.ensarhamzic.breeze.data.db

import androidx.room.RoomRawQuery

/** How many recently watched items are shown. */
internal const val MAX_RECENT = 10

/**
 * Leaves out the items of hidden categories, wherever all items are listed or searched. It takes the
 * playlist and the type.
 */
internal const val NOT_HIDDEN =
    "categoryKey NOT IN (SELECT `key` FROM HiddenCategory WHERE playlistId = ? AND type = ?)"

// CROSS JOIN makes SQLite begin with the left table, whose index has the order that is wanted. An
// item that the playlist does not have right now is not in the result.

internal const val FAVORITES =
    "Favorite AS f CROSS JOIN Item AS i ON i.playlistId = f.playlistId AND i.type = f.type AND i.`key` = f.`key`"

internal const val RECENT =
    "Watch AS w CROSS JOIN Item AS i ON i.playlistId = w.playlistId AND i.type = w.type AND i.`key` = w.`key`"

/** One row for each item that belongs there: of a series, the episode that was watched last. */
internal const val IN_RECENT = "w.inRecent = 1 AND NOT EXISTS (SELECT 1 FROM Watch AS n " +
    "WHERE n.playlistId = w.playlistId AND n.type = w.type AND n.`key` = w.`key` AND n.inRecent = 1 AND " +
    "(n.watchedAt > w.watchedAt OR (n.watchedAt = w.watchedAt AND n.episodeKey > w.episodeKey)))"

/** The last watch of each item, unless it was taken off what can be continued. */
internal const val TO_CONTINUE = "w.inContinue = 1 AND NOT EXISTS (SELECT 1 FROM Watch AS n " +
    "WHERE n.playlistId = w.playlistId AND n.type = w.type AND n.`key` = w.`key` AND " +
    "(n.watchedAt > w.watchedAt OR (n.watchedAt = w.watchedAt AND n.episodeKey > w.episodeKey)))"

/** A query with what goes in the place of each `?`: numbers and texts. */
internal class ShelfQuery(val sql: String, val arguments: List<Any>) {
    fun toRoom() = RoomRawQuery(sql) { statement ->
        arguments.forEachIndexed { index, argument ->
            when (argument) {
                is Number -> statement.bindLong(index + 1, argument.toLong())
                else -> statement.bindText(index + 1, argument.toString())
            }
        }
    }
}

/** Where the items of a shelf come from, and the column that orders them. */
private class ShelfRows(val from: String, val order: String, val arguments: List<Any>)

private fun rows(playlistId: Long, type: ItemType, shelf: Shelf): ShelfRows {
    val owner = listOf(playlistId, type.name)
    return when (shelf) {
        Shelf.All ->
            ShelfRows("Item AS i WHERE i.playlistId = ? AND i.type = ? AND i.$NOT_HIDDEN", "i.position", owner + owner)
        is Shelf.Of -> ShelfRows(
            "Item AS i WHERE i.playlistId = ? AND i.type = ? AND i.categoryKey = ?", "i.position", owner + shelf.categoryKey,
        )
        Shelf.Favorites -> ShelfRows("$FAVORITES WHERE f.playlistId = ? AND f.type = ?", "f.position", owner)
        Shelf.Recent -> ShelfRows("$RECENT WHERE w.playlistId = ? AND w.type = ? AND $IN_RECENT", "w.watchedAt DESC", owner)
    }
}

/**
 * [limit] items after the first [offset]. Skipping reads only the index, so it stays fast deep into
 * a long list. The recent ones end after [MAX_RECENT].
 */
internal fun pageQuery(playlistId: Long, type: ItemType, shelf: Shelf, offset: Int, limit: Int): ShelfQuery {
    val rows = rows(playlistId, type, shelf)
    val size = if (shelf == Shelf.Recent) limit.coerceAtMost(MAX_RECENT - offset).coerceAtLeast(0) else limit
    return ShelfQuery(
        "SELECT i.* FROM ${rows.from} ORDER BY ${rows.order} LIMIT ? OFFSET ?", rows.arguments + size + offset,
    )
}

/** How many items [pageQuery] can give. */
internal fun countQuery(playlistId: Long, type: ItemType, shelf: Shelf): ShelfQuery {
    val rows = rows(playlistId, type, shelf)
    if (shelf != Shelf.Recent) return ShelfQuery("SELECT COUNT(*) FROM ${rows.from}", rows.arguments)
    return ShelfQuery(
        "SELECT COUNT(*) FROM (SELECT 1 FROM ${rows.from} ORDER BY ${rows.order} LIMIT $MAX_RECENT)", rows.arguments,
    )
}

/** How many items are in front of the one with [key]. For the lists that can be long. */
internal fun placeQuery(playlistId: Long, type: ItemType, shelf: Shelf, key: String): ShelfQuery {
    val rows = rows(playlistId, type, shelf)
    return ShelfQuery(
        "SELECT COUNT(*) FROM ${rows.from} AND i.position < " +
            "(SELECT position FROM Item WHERE playlistId = ? AND type = ? AND `key` = ?)",
        rows.arguments + playlistId + type.name + key,
    )
}

/** 1 if the item with [key] is on the shelf, otherwise 0. For the same lists as [placeQuery]. */
internal fun hasQuery(playlistId: Long, type: ItemType, shelf: Shelf, key: String): ShelfQuery {
    val rows = rows(playlistId, type, shelf)
    return ShelfQuery("SELECT COUNT(*) FROM ${rows.from} AND i.`key` = ?", rows.arguments + key)
}
