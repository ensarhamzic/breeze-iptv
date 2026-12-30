package io.github.ensarhamzic.breeze.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class ItemType { LIVE, MOVIE, SERIES }

enum class PlaylistKind { XTREAM, M3U }

@Entity
data class Playlist(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val name: String,
    val kind: PlaylistKind,
    val secret: ByteArray,
    val expiresAt: Long?,
    val maxConnections: Int?,
    val updatedAt: Long?,
    val guideUpdatedAt: Long?,
    val lastError: String?,
    /** The guide addresses an M3U list names, one per line, without the login like stored links. */
    val guideUrl: String? = null,
    /** When the list was last asked for by itself, not by the person. */
    val triedAt: Long? = null,
    /** The same for the TV guide. */
    val guideTriedAt: Long? = null,
    /** The time zone the server gives its times in, by a name that [java.time.ZoneId] knows. */
    val serverZone: String? = null,
)

@Entity(
    primaryKeys = ["playlistId", "type", "key"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [
        // The category too, so that skipping hidden ones needs no look at the row.
        Index("playlistId", "type", "position", "categoryKey"),
        Index("playlistId", "type", "categoryKey", "position"),
    ],
)
data class Item(
    val playlistId: Long,
    val type: ItemType,
    val key: String,
    val name: String,
    val searchName: String,
    val logo: String?,
    val categoryKey: String,
    val position: Int,
    val epgId: String?,
    val ext: String?,
    /** Set only for M3U playlists. */
    val url: String?,
    /** For how many days past programs of a channel can be watched. Null if they can't be. */
    val archiveDays: Int? = null,
    /**
     * Set only for M3U playlists: the addresses of those, one per line, with places for the time and without
     * the login like stored links.
     */
    val archiveUrl: String? = null,
)

@Entity(
    primaryKeys = ["playlistId", "type", "key"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("playlistId", "type", "position")],
)
data class Category(
    val playlistId: Long,
    val type: ItemType,
    val key: String,
    val name: String,
    val position: Int,
)

/** Some servers give the same episode to two series, and then each of them has its own row. */
@Entity(
    primaryKeys = ["playlistId", "seriesKey", "key"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("playlistId", "seriesKey", "season", "number")],
)
data class Episode(
    val playlistId: Long,
    val seriesKey: String,
    val key: String,
    val season: Int,
    val number: Int,
    val name: String,
    val ext: String?,
    /** Set only for M3U playlists. */
    val url: String?,
    /** These two are known only from an Xtream server. */
    val durationSec: Int? = null,
    val picture: String? = null,
)

/** A program in the TV guide, on every channel of the playlist with this [epgId]. */
@Entity(
    primaryKeys = ["playlistId", "epgId", "start"],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class Programme(
    val playlistId: Long,
    val epgId: String,
    val start: Long,
    val stop: Long,
    val title: String,
)
