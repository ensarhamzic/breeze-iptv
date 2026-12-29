package io.github.ensarhamzic.breeze.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomWarnings

// Where a refresh collects a new list before it replaces the old one. Screens watch the main tables
// only, so nothing on them reloads while a list is loading. Each table has the columns of the one it
// ends up in, and its key makes the first of two rows with the same key stay.

@Suppress(RoomWarnings.INDEX_FROM_EMBEDDED_ENTITY_IS_DROPPED)
@Entity(
    primaryKeys = ["playlistId", "type", "key"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class StagedItem(@Embedded val item: Item)

@Entity(
    primaryKeys = ["playlistId", "type", "key"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class StagedCategory(@Embedded val category: Category)

@Suppress(RoomWarnings.INDEX_FROM_EMBEDDED_ENTITY_IS_DROPPED)
@Entity(
    primaryKeys = ["playlistId", "key"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class StagedEpisode(@Embedded val episode: Episode)

/**
 * The steps of a refresh. The caller puts them in transactions. Android 8 has SQLite 3.18, so there
 * is no `ON CONFLICT DO UPDATE` and there are no window functions here.
 */
@Dao
interface StagingDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addItems(items: List<StagedItem>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addCategories(categories: List<StagedCategory>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addEpisodes(episodes: List<StagedEpisode>)

    @Query("SELECT MAX(rowid) FROM StagedEpisode")
    suspend fun lastEpisodeRow(): Long?

    /**
     * What [addEpisodes] added since [row] was the last one. Asking once is about three times as
     * fast as letting each insert return its row.
     */
    @Query("SELECT `key` FROM StagedEpisode WHERE rowid > :row")
    suspend fun episodeKeysAfter(row: Long): List<String>

    /** Returns -1 for each one whose key was already there. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addSeries(series: List<StagedItem>): List<Long>

    @Query(
        "UPDATE StagedItem SET logo = :logo " +
            "WHERE playlistId = :playlistId AND type = 'SERIES' AND `key` = :key AND logo IS NULL",
    )
    suspend fun addMissingSeriesLogo(playlistId: Long, key: String, logo: String)

    @Query("SELECT COUNT(*) FROM StagedItem WHERE playlistId = :playlistId AND type = :type")
    suspend fun stagedCount(playlistId: Long, type: ItemType): Int

    @Query("SELECT COUNT(*) FROM Item WHERE playlistId = :playlistId AND type = :type")
    suspend fun currentCount(playlistId: Long, type: ItemType): Int

    @Query("DELETE FROM Item WHERE playlistId = :playlistId AND type = :type")
    suspend fun deleteItems(playlistId: Long, type: ItemType)

    @Query(
        "INSERT INTO Item (playlistId, type, `key`, name, searchName, logo, categoryKey, position, epgId, ext, url) " +
            "SELECT playlistId, type, `key`, name, searchName, logo, categoryKey, position, epgId, ext, url " +
            "FROM StagedItem WHERE playlistId = :playlistId AND type = :type ORDER BY rowid",
    )
    suspend fun publishItems(playlistId: Long, type: ItemType)

    @Query("DELETE FROM Category WHERE playlistId = :playlistId AND type = :type")
    suspend fun deleteCategories(playlistId: Long, type: ItemType)

    /** Only the categories that have items, so [publishItems] comes first. */
    @Query(
        "INSERT INTO Category (playlistId, type, `key`, name, position) " +
            "SELECT playlistId, type, `key`, name, position FROM StagedCategory AS c " +
            "WHERE playlistId = :playlistId AND type = :type AND EXISTS (SELECT 1 FROM Item AS i " +
            "WHERE i.playlistId = c.playlistId AND i.type = c.type AND i.categoryKey = c.`key`)",
    )
    suspend fun publishCategories(playlistId: Long, type: ItemType)

    @Query("DELETE FROM Episode WHERE playlistId = :playlistId")
    suspend fun deleteEpisodes(playlistId: Long)

    @Query(
        "INSERT INTO Episode (playlistId, seriesKey, `key`, season, number, name, ext, url) " +
            "SELECT playlistId, seriesKey, `key`, season, number, name, ext, url " +
            "FROM StagedEpisode WHERE playlistId = :playlistId ORDER BY rowid",
    )
    suspend fun publishEpisodes(playlistId: Long)

    @Query("DELETE FROM StagedItem WHERE playlistId = :playlistId")
    suspend fun clearItems(playlistId: Long)

    @Query("DELETE FROM StagedCategory WHERE playlistId = :playlistId")
    suspend fun clearCategories(playlistId: Long)

    @Query("DELETE FROM StagedEpisode WHERE playlistId = :playlistId")
    suspend fun clearEpisodes(playlistId: Long)

    @Query("DELETE FROM StagedItem")
    suspend fun clearAllItems()

    @Query("DELETE FROM StagedCategory")
    suspend fun clearAllCategories()

    @Query("DELETE FROM StagedEpisode")
    suspend fun clearAllEpisodes()
}
