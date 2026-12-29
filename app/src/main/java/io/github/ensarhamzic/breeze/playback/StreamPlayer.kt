package io.github.ensarhamzic.breeze.playback

import android.view.SurfaceView
import androidx.media3.common.text.Cue
import kotlinx.coroutines.flow.StateFlow

/** How a stream is packed. */
enum class Container { PROGRESSIVE, HLS }

/** Why a stream stopped. Never holds an address. */
data class Problem(
    val reason: FailReason,
    /** Trying again would give the same. */
    val forGood: Boolean = false,
    /** The content turned out to be packed like this instead. */
    val tryAs: Container? = null,
)

sealed interface StreamEvent {
    data object Ready : StreamEvent

    data object Buffering : StreamEvent

    data object Ended : StreamEvent

    /** Another app took over the sound for good, or the headphones were unplugged. */
    data object PausedBySystem : StreamEvent

    /** Playing waits by itself while another app needs the sound for a moment, as in a call. */
    data class HeldBack(val held: Boolean) : StreamEvent

    data class Failed(val problem: Problem) : StreamEvent
}

/** What the player is doing at one moment. */
data class Snapshot(
    val positionMs: Long,
    val durationMs: Long?,
    /** Moves only while media plays. Unlike [positionMs], a live playlist that slides does not move it back. */
    val clockMs: Long,
    val buffering: Boolean,
    /** Pictures drawn since the decoder started. */
    val frames: Int,
    /** There is a video track and a surface to draw it on. */
    val drawsVideo: Boolean,
)

/**
 * The player as [PlayerController] sees it: it carries out orders and decides nothing. All calls and
 * events are on one thread.
 */
interface StreamPlayer {
    val picture: StateFlow<PictureSize?>
    val tracks: StateFlow<List<Track>>
    val cues: StateFlow<List<Cue>>

    /**
     * Opens a new connection. [container] is null to tell it from the address. Nothing is sent to
     * [events] once [close] is called.
     */
    fun open(item: Playable, container: Container?, startMs: Long, playing: Boolean, events: (StreamEvent) -> Unit)

    /** Ends the stream and closes its connection at once. The last picture stays. */
    fun close()

    /** Drops the tracks, the chosen ones too, and the picture size, before another item. */
    fun forget()

    fun setPlaying(playing: Boolean)

    fun seekTo(positionMs: Long)

    fun now(): Snapshot

    /** Null turns that kind off. */
    fun choose(kind: TrackKind, id: String?)

    fun show(view: SurfaceView)

    /** Does nothing if another view has taken over. */
    fun hide(view: SurfaceView)
}
