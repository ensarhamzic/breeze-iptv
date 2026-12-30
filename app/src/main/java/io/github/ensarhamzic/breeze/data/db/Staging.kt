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

@Suppress(RoomWarnings.INDEX_FROM_EMBEDDED_ENTITY_IS_DROPPED)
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
 * [source] is the position of the guide address it came from, and [stop] is null until it is known.
 * With [endOnly] it only says that the program before it ends here, and is not a program itself.
 */
@Entity(
    primaryKeys = ["playlistId", "epgId", "start", "endOnly"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class StagedProgramme(
    val playlistId: Long,
    val source: Int,
    val epgId: String,
    val start: Long,
    val endOnly: Boolean,
    val stop: Long?,
    val title: String,
)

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

    /** For a list that does not name episodes. Those that were asked for stay as long as their series. */
    @Query(
        "DELETE FROM Episode WHERE playlistId = :playlistId AND seriesKey NOT IN " +
            "(SELECT `key` FROM Item WHERE playlistId = :playlistId AND type = 'SERIES')",
    )
    suspend fun deleteLeftEpisodes(playlistId: Long)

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

    // The TV guide

    /** The channels a guide is wanted for. */
    @Query(
        "SELECT DISTINCT epgId FROM Item WHERE playlistId = :playlistId AND type = 'LIVE' AND epgId IS NOT NULL",
    )
    suspend fun guideIds(playlistId: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addProgrammes(programmes: List<StagedProgramme>)

    /** Those that stay without a stop are the last ones on their channel. */
    @Query(
        "UPDATE StagedProgramme SET stop = (SELECT MIN(later.start) FROM StagedProgramme AS later " +
            "WHERE later.playlistId = StagedProgramme.playlistId AND later.epgId = StagedProgramme.epgId " +
            "AND later.start > StagedProgramme.start) " +
            "WHERE playlistId = :playlistId AND source = :source AND stop IS NULL AND NOT endOnly",
    )
    suspend fun fillMissingStops(playlistId: Long, source: Int)

    /** Leaves only programs to publish: not [StagedProgramme.endOnly], with a stop, and not over at [from]. */
    @Query(
        "DELETE FROM StagedProgramme WHERE playlistId = :playlistId AND source = :source " +
            "AND (endOnly OR stop IS NULL OR stop <= :from)",
    )
    suspend fun deleteUnusedProgrammes(playlistId: Long, source: Int, from: Long)

    @Query("SELECT DISTINCT epgId FROM StagedProgramme WHERE playlistId = :playlistId AND source = :source")
    suspend fun stagedGuideIds(playlistId: Long, source: Int): List<String>

    @Query("SELECT EXISTS (SELECT 1 FROM StagedProgramme WHERE playlistId = :playlistId)")
    suspend fun hasProgrammes(playlistId: Long): Boolean

    /** The whole guide, but not what was asked for one channel: a guide often has nothing about those. */
    @Query("DELETE FROM Programme WHERE playlistId = :playlistId AND NOT $IS_OF_STREAM")
    suspend fun deleteProgrammes(playlistId: Long)

    // Until all addresses are loaded, the programs from a cut one are kept under another id, because a
    // later address can have the whole channel. No real id has capital letters.

    /** Of two cut addresses, the first one keeps the channel. */
    @Query(
        "DELETE FROM StagedProgramme WHERE playlistId = :playlistId AND source = :source AND EXISTS " +
            "(SELECT 1 FROM StagedProgramme AS cut WHERE cut.playlistId = :playlistId " +
            "AND cut.epgId = 'Cut:' || StagedProgramme.epgId)",
    )
    suspend fun deleteAlreadyCut(playlistId: Long, source: Int)

    @Query("UPDATE StagedProgramme SET epgId = 'Cut:' || epgId WHERE playlistId = :playlistId AND source = :source")
    suspend fun setCutAside(playlistId: Long, source: Int)

    @Query(
        "DELETE FROM StagedProgramme WHERE playlistId = :playlistId AND epgId GLOB 'Cut:*' AND EXISTS " +
            "(SELECT 1 FROM StagedProgramme AS whole WHERE whole.playlistId = :playlistId " +
            "AND whole.epgId = substr(StagedProgramme.epgId, 5))",
    )
    suspend fun deleteUnneededCut(playlistId: Long)

    /** After [deleteUnneededCut]. */
    @Query("UPDATE StagedProgramme SET epgId = substr(epgId, 5) WHERE playlistId = :playlistId AND epgId GLOB 'Cut:*'")
    suspend fun takeCutBack(playlistId: Long)

    /**
     * For a guide that was cut: an old program that goes on after the last new one begins where that one
     * ends. Comes before [deleteReplacedProgrammes], which would remove it.
     */
    @Query(
        "UPDATE OR IGNORE Programme SET start = (SELECT stop FROM StagedProgramme AS staged " +
            "WHERE staged.playlistId = :playlistId AND staged.epgId = Programme.epgId ORDER BY staged.start DESC LIMIT 1) " +
            "WHERE playlistId = :playlistId AND start < (SELECT stop FROM StagedProgramme AS staged " +
            "WHERE staged.playlistId = :playlistId AND staged.epgId = Programme.epgId ORDER BY staged.start DESC LIMIT 1) " +
            "AND stop > (SELECT stop FROM StagedProgramme AS staged " +
            "WHERE staged.playlistId = :playlistId AND staged.epgId = Programme.epgId ORDER BY staged.start DESC LIMIT 1)",
    )
    suspend fun shortenReplacedProgrammes(playlistId: Long)

    /**
     * For a guide that was cut: on each channel only the time that its staged programs are about, so
     * that later ones stay.
     */
    @Query(
        "DELETE FROM Programme WHERE playlistId = :playlistId " +
            "AND start < (SELECT stop FROM StagedProgramme AS staged WHERE staged.playlistId = :playlistId " +
            "AND staged.epgId = Programme.epgId ORDER BY staged.start DESC LIMIT 1) " +
            "AND stop > (SELECT MIN(staged.start) FROM StagedProgramme AS staged WHERE staged.playlistId = :playlistId " +
            "AND staged.epgId = Programme.epgId)",
    )
    suspend fun deleteReplacedProgrammes(playlistId: Long)

    @Query("DELETE FROM Programme WHERE playlistId = :playlistId AND stop <= :before")
    suspend fun deleteEndedProgrammes(playlistId: Long, before: Long)

    @Query(
        "INSERT INTO Programme (playlistId, epgId, start, stop, title) " +
            "SELECT playlistId, epgId, start, stop, title FROM StagedProgramme " +
            "WHERE playlistId = :playlistId ORDER BY epgId, start",
    )
    suspend fun publishProgrammes(playlistId: Long)

    @Query("DELETE FROM StagedProgramme WHERE playlistId = :playlistId")
    suspend fun clearProgrammes(playlistId: Long)

    @Query("DELETE FROM StagedProgramme")
    suspend fun clearAllProgrammes()
}
