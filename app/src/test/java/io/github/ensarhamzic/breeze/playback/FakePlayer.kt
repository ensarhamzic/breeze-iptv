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

    /**
     * How many streams in a row failed, refused or stood still, told without the controller. A stream that
     * was closed while its sound went on starts it over. One that only changed the container doesn't count.
     */
    var failuresInARow = 0
        private set

    /** The last failure was one that trying again can't fix. */
    var failedForGood = false
        private set
    private var hasFailed = false
    private var triedAs: Container? = null
    private var movedAt = 0L
    private var closedAt = 0L

    var hasVideo = true
    var hasSurface = true
    var durationMs: Long? = null
    var canSeek = true

    /** A stream that can't seek begins at its beginning, wherever it was asked to. */
    var startsAtZero = false

    /** A playlist that loses its beginning, so that the position stays where it is. */
    var slides = false

    /** Everything that arrived was played, but the length said that there is more. */
    var isOver = false

    /** What arrives in a second. */
    var bytesPerSecond = 0L
        set(value) { settle(); field = value }
    private var bytes = 0L

    /** False stops the position or the pictures while everything else goes on. */
    var positionMoves = true
        set(value) { settle(); field = value }
    var framesMove = true
        set(value) { settle(); field = value }

    private var events: ((StreamEvent) -> Unit)? = null
    private var open = 0
    private var isReady = false
    private var playing = false
    private var position = 0L
    private var played = 0L
    private var frames = 0L
    private var settledAt = 0L

    private fun settle() {
        val passed = clock() - settledAt
        settledAt = clock()
        bytes += passed * bytesPerSecond / 1_000
        if (!isReady || !playing) return
        if (positionMoves) {
            position += passed
            played += passed
            movedAt = clock()
        }
        if (framesMove && hasVideo && hasSurface) frames += passed / 40
    }

    override fun open(item: Playable, container: Container?, startMs: Long, playing: Boolean, events: (StreamEvent) -> Unit) {
        settle()
        log += "open ${item.key}"
        mostOpen = maxOf(mostOpen, ++open)
        // An attempt with the delay of a retry comes later than this.
        if (container != null && container == triedAs && clock() - closedAt <= 300) failuresInARow--
        hasFailed = false
        failedForGood = false
        triedAs = null
        this.events = events
        this.playing = playing
        isReady = false
        isOver = false
        position = if (startsAtZero) 0 else startMs
        played = 0
        frames = 0
        val opened = Open(item, container, startMs, playing, clock())
        opens += opened
        onOpen(opened)
    }

    override fun close() {
        settle()
        log += "stop"
        val stoodStill = !isReady || clock() - movedAt >= 2_000
        if (hasFailed || stoodStill) failuresInARow++ else failuresInARow = 0
        closedAt = clock()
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
        return Snapshot(if (slides) 0 else position, durationMs, played, !isReady, frames.toInt(), hasVideo && hasSurface, canSeek, isOver, slides, bytes)
    }

    override fun choose(kind: TrackKind, id: String?) {
        log += "choose $kind $id"
    }

    /** Where the picture was drawn, one after another. Null when it was taken away. */
    val views = mutableListOf<SurfaceView?>()

    override fun show(view: SurfaceView) {
        views += view
    }

    override fun hide(view: SurfaceView) {
        views += null
    }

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

    /** One picture on its own. */
    fun picture() {
        settle()
        frames++
    }

    fun send(event: StreamEvent) {
        settle()
        if (event is StreamEvent.Failed) {
            triedAs = event.problem.tryAs
            failedForGood = event.problem.forGood
        }
        if (event is StreamEvent.Failed || event == StreamEvent.Ended) hasFailed = true
        events?.invoke(event)
    }

    /** As a movie ends that was played to its last second. */
    fun end() {
        settle()
        durationMs?.let { position = it }
        send(StreamEvent.Ended)
    }

    fun fail(reason: FailReason, forGood: Boolean = false, tryAs: Container? = null, isMissing: Boolean = false) =
        send(StreamEvent.Failed(Problem(reason, forGood, tryAs, isMissing = isMissing)))
}

/** The sound of the phone, which other apps and calls can take. */
class FakeSound : SoundFocus {
    var answer = FocusAnswer.GRANTED
    var requests = 0
        private set
    var refusals = 0
        private set
    val isHeld get() = changes != null
    private var changes: ((FocusChange) -> Unit)? = null

    override fun request(changes: (FocusChange) -> Unit): FocusAnswer {
        requests++
        if (answer == FocusAnswer.REFUSED) refusals++ else this.changes = changes
        return answer
    }

    override fun release() {
        changes = null
    }

    fun call() {
        answer = FocusAnswer.LATER
        changes?.invoke(FocusChange.LOST_FOR_NOW)
    }

    fun callEnds() {
        answer = FocusAnswer.GRANTED
        changes?.invoke(FocusChange.GAINED)
    }

    fun taken() {
        val taken = changes
        changes = null
        taken?.invoke(FocusChange.LOST)
    }
}

class FakeHeadphones : Headphones {
    private var unplugged: (() -> Unit)? = null
    val isWatched get() = unplugged != null

    override fun watch(unplugged: () -> Unit) {
        check(!isWatched)
        this.unplugged = unplugged
    }

    override fun stop() {
        unplugged = null
    }

    fun unplug() {
        unplugged?.invoke()
    }
}
