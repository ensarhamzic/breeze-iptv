package io.github.ensarhamzic.breeze.playback

import android.view.SurfaceView
import androidx.media3.common.text.Cue
import kotlinx.coroutines.flow.MutableStateFlow

/** Plays nothing, but its position and pictures move with [clock] as those of a real one would. */
class FakePlayer(private val clock: () -> Long) : StreamPlayer {
    class Open(val item: Playable, val container: Container?, val startMs: Long, val playing: Boolean, val at: Long)

    override val picture = MutableStateFlow<PictureSize?>(null)
    override val tracks = MutableStateFlow(emptyList<Track>())
    override val cues = MutableStateFlow(emptyList<Cue>())

    val opens = mutableListOf<Open>()
    val log = mutableListOf<String>()

    /** What happens when a stream is opened. It becomes ready at once if nothing else is said. */
    var onOpen: (Open) -> Unit = { ready() }

    /** The most streams that were ever open together. */
    var mostOpen = 0
        private set
    val isOpen get() = events != null

    var hasVideo = true
    var hasSurface = true
    var durationMs: Long? = null

    /** False stops the position or the pictures while everything else goes on. */
    var positionMoves = true
        set(value) { settle(); field = value }
    var framesMove = true
        set(value) { settle(); field = value }

    private var events: ((StreamEvent) -> Unit)? = null
    private var open = 0
    private var isReady = false
    private var playing = false
    private var held = false
    private var position = 0L
    private var played = 0L
    private var frames = 0L
    private var settledAt = 0L

    private fun settle() {
        val passed = clock() - settledAt
        settledAt = clock()
        if (!isReady || !playing || held) return
        if (positionMoves) {
            position += passed
            played += passed
        }
        if (framesMove && hasVideo && hasSurface) frames += passed / 40
    }

    override fun open(item: Playable, container: Container?, startMs: Long, playing: Boolean, events: (StreamEvent) -> Unit) {
        settle()
        log += "open ${item.key}"
        mostOpen = maxOf(mostOpen, ++open)
        this.events = events
        this.playing = playing
        isReady = false
        held = false
        position = startMs
        played = 0
        frames = 0
        val opened = Open(item, container, startMs, playing, clock())
        opens += opened
        onOpen(opened)
    }

    override fun close() {
        settle()
        log += "stop"
        open--
        events = null
        isReady = false
    }

    override fun forget() = Unit

    override fun setPlaying(playing: Boolean) {
        settle()
        log += if (playing) "resume" else "pause"
        this.playing = playing
    }

    override fun seekTo(positionMs: Long) {
        settle()
        position = positionMs
    }

    override fun now(): Snapshot {
        settle()
        return Snapshot(position, durationMs, played, !isReady, frames.toInt(), hasVideo && hasSurface)
    }

    override fun choose(kind: TrackKind, id: String?) {
        log += "choose $kind $id"
    }

    override fun show(view: SurfaceView) = Unit

    override fun hide(view: SurfaceView) = Unit

    fun ready() {
        settle()
        isReady = true
        events?.invoke(StreamEvent.Ready)
    }

    fun buffer() {
        settle()
        isReady = false
        events?.invoke(StreamEvent.Buffering)
    }

    fun hold(on: Boolean) {
        settle()
        held = on
        events?.invoke(StreamEvent.HeldBack(on))
    }

    fun send(event: StreamEvent) {
        settle()
        events?.invoke(event)
    }

    fun fail(reason: FailReason, forGood: Boolean = false, tryAs: Container? = null) =
        send(StreamEvent.Failed(Problem(reason, forGood, tryAs)))
}
