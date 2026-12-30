package io.github.ensarhamzic.breeze.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomRawQuery
import androidx.room.Transaction
import androidx.room.Update
import io.github.ensarhamzic.breeze.data.searchWords
import kotlinx.coroutines.flow.Flow

@Dao
interface CatalogDao {
    @Insert
    suspend fun insertPlaylist(playlist: Playlist): Long

    @Update
    suspend fun updatePlaylist(playlist: Playlist)

    @Query("UPDATE Playlist SET name = :name WHERE id = :id")
    suspend fun renamePlaylist(id: Long, name: String)

    /** In the order they were added. */
    @Query("SELECT * FROM Playlist ORDER BY id")
    fun playlists(): Flow<List<Playlist>>

    @Query("SELECT * FROM Playlist WHERE id = :id")
    suspend fun playlist(id: Long): Playlist?

    // A refresh passes the secret it works with, so it cannot write about a source that has since
    // been replaced. The updates return 0 then, and also if the playlist is gone.

    @Query("SELECT EXISTS (SELECT 1 FROM Playlist WHERE id = :id AND secret = :secret)")
    suspend fun hasSecret(id: Long, secret: ByteArray): Boolean

    @Query(
        "UPDATE Playlist SET secret = :newSecret, expiresAt = :expiresAt, maxConnections = :maxConnections, " +
            // A server that does not say it this time has not moved.
            "serverZone = IFNULL(:serverZone, serverZone) " +
            "WHERE id = :id AND secret = :secret",
    )
    suspend fun updateAccount(
        id: Long,
        secret: ByteArray,
        newSecret: ByteArray,
        expiresAt: Long?,
        maxConnections: Int?,
        serverZone: String? = null,
    ): Int

    @Query("UPDATE Playlist SET serverZone = :serverZone WHERE id = :id AND secret = :secret")
    suspend fun setServerZone(id: Long, secret: ByteArray, serverZone: String): Int

    @Query(
        "UPDATE Playlist SET updatedAt = :updatedAt, guideUrl = :guideUrl, lastError = NULL " +
            "WHERE id = :id AND secret = :secret",
    )
    suspend fun setRefreshed(id: Long, secret: ByteArray, updatedAt: Long, guideUrl: String?): Int

    @Query("UPDATE Playlist SET lastError = :lastError WHERE id = :id AND secret = :secret")
    suspend fun setLastError(id: Long, secret: ByteArray, lastError: String?): Int

    @Query("UPDATE Playlist SET guideUpdatedAt = :updatedAt WHERE id = :id AND secret = :secret")
    suspend fun setGuideUpdated(id: Long, secret: ByteArray, updatedAt: Long): Int

    @Query("UPDATE Playlist SET triedAt = :triedAt WHERE id = :id AND secret = :secret")
    suspend fun setTried(id: Long, secret: ByteArray, triedAt: Long): Int

    @Query("UPDATE Playlist SET guideTriedAt = :triedAt WHERE id = :id AND secret = :secret")
    suspend fun setGuideTried(id: Long, secret: ByteArray, triedAt: Long): Int

    /** Gives [playlist] a new source, and forgets what the old one said about single channels and series. */
    @Transaction
    suspend fun replaceSource(playlist: Playlist) {
        deleteAskedProgrammes(playlist.id)
        deleteAskedEpisodes(playlist.id)
        updatePlaylist(playlist)
    }

    /** What was asked for one channel. Another server can have another channel under the same key. */
    @Query("DELETE FROM Programme WHERE playlistId = :id AND $IS_OF_STREAM")
    suspend fun deleteAskedProgrammes(id: Long)

    /** Those of an Xtream server. The episodes of an M3U list came with the list, and stay until the next one. */
    @Query("DELETE FROM Episode WHERE playlistId = :id AND url IS NULL")
    suspend fun deleteAskedEpisodes(id: Long)

    /** Also removes the playlist's items, categories, episodes and guide. */
    @Query("DELETE FROM Playlist WHERE id = :id")
    suspend fun deletePlaylist(id: Long)

    @Insert
    suspend fun insertItems(items: List<Item>)

    @Insert
    suspend fun insertCategories(categories: List<Category>)

    /** Of all types, hidden ones too. */
    @Query("SELECT * FROM Category WHERE playlistId = :playlistId")
    fun categories(playlistId: Long): Flow<List<Category>>

    @Insert
    suspend fun insertEpisodes(episodes: List<Episode>)

    /** In the order of seasons and episodes, and those with the same number in the order of the server. */
    @Query("SELECT * FROM Episode WHERE playlistId = :playlistId AND seriesKey = :seriesKey ORDER BY season, number, rowid")
    fun episodes(playlistId: Long, seriesKey: String): Flow<List<Episode>>

    /**
     * Puts [episodes], which must all be of that series, in the place of those it had. Does nothing if the
     * playlist has another [secret] by now.
     */
    @Transaction
    suspend fun replaceEpisodes(playlistId: Long, secret: ByteArray, seriesKey: String, episodes: List<Episode>) {
        if (!hasSecret(playlistId, secret)) return
        deleteEpisodes(playlistId, seriesKey)
        putEpisodes(episodes)
    }

    @Query("DELETE FROM Episode WHERE playlistId = :playlistId AND seriesKey = :seriesKey")
    suspend fun deleteEpisodes(playlistId: Long, seriesKey: String)

    /** Some servers name the same episode twice. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putEpisodes(episodes: List<Episode>)

    @RawQuery
    suspend fun items(query: RoomRawQuery): List<Item>
}

/**
 * Items whose name contains every word of [query], ignoring case and diacritics. Hidden categories are left
 * out. Names that start
 * with the first word come first, then shorter names, then playlist order.
 */
suspend fun CatalogDao.search(
    playlistId: Long,
    type: ItemType,
    query: String,
    limit: Int = 200,
): List<Item> {
    val words = searchWords(query)
    if (words.isEmpty()) return emptyList()

    // instr, not LIKE, so that % and _ in a query are ordinary characters.
    val matches = words.joinToString("") { " AND instr(searchName, ?) > 0" }
    // In the order the rows are stored in. By itself SQLite goes by key, which jumps all over an M3U list.
    val sql = "SELECT * FROM Item INDEXED BY index_Item_playlistId_type_position_categoryKey " +
        "WHERE playlistId = ? AND type = ? AND $NOT_HIDDEN$matches " +
        "ORDER BY instr(searchName, ?) = 1 DESC, length(searchName), position LIMIT ?"

    return items(
        RoomRawQuery(sql) { statement ->
            var index = 1
            // The list, and then what is hidden in it.
            repeat(2) {
                statement.bindLong(index++, playlistId)
                statement.bindText(index++, type.name)
            }
            words.forEach { statement.bindText(index++, it) }
            statement.bindText(index++, words.first())
            statement.bindLong(index, limit.toLong())
        },
    )
}
