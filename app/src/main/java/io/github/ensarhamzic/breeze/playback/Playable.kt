package io.github.ensarhamzic.breeze.playback

import io.github.ensarhamzic.breeze.data.db.ItemType

/**
 * One thing to watch. [url] holds the login, so it must never be shown, stored or logged. With [past] it is
 * a program from the archive of that channel, which plays like a movie, and [url] is still that of the channel.
 */
data class Playable(
    val playlistId: Long,
    val type: ItemType,
    val key: String,
    val episodeKey: String = "",
    val title: String,
    val url: String,
    val past: Past? = null,
) {
    val isLive: Boolean get() = type == ItemType.LIVE && past == null

    /** A new title alone does not make it another stream. */
    internal fun isSameStream(other: Playable?): Boolean = other != null && copy(title = other.title) == other

    override fun toString() = "Playable($type, $playlistId, hidden)"
}

sealed interface PlayState {
    data object Idle : PlayState

    /** [attempt] is above 0 while a stream that failed or stopped is being opened again. */
    data class Opening(val attempt: Int) : PlayState

    data object Playing : PlayState

    data object Paused : PlayState

    /** A movie was played to its end. */
    data object Ended : PlayState

    data class Failed(val reason: FailReason) : PlayState
}

enum class FailReason {
    /** The server never gave an answer that could be used. */
    UNREACHABLE,

    /** The server answered with an error, such as 403. */
    REFUSED,

    /** The phone or the app can't play this kind of stream. */
    UNSUPPORTED,

    /** It played, then dropped or stopped, and did not come back. */
    LOST,
}

/** [playedMs] is how long the item really played, without pauses, waiting and skipped parts. */
data class Progress(
    val positionMs: Long = 0,
    /** Null for live, and while it is not known. */
    val durationMs: Long? = null,
    val playedMs: Long = 0,
    val buffering: Boolean = false,
    /** False for live, and until it is known. */
    val canSeek: Boolean = false,
)

/** In pixels. [pixelRatio] is the width of one pixel divided by its height. */
data class PictureSize(val width: Int, val height: Int, val pixelRatio: Float)

enum class TrackKind { AUDIO, TEXT }

/** A sound track or subtitles. [id] is good only until the tracks change. */
data class Track(
    val id: String,
    val kind: TrackKind,
    /** A language code such as "en", if the stream names one. */
    val language: String?,
    val label: String?,
    val selected: Boolean,
    /** False if the phone can't decode it. */
    val playable: Boolean,
)
