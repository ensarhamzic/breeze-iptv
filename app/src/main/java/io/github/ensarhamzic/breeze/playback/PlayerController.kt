package io.github.ensarhamzic.breeze.playback

import android.view.SurfaceView
import androidx.media3.common.text.Cue
import io.github.ensarhamzic.breeze.playback.PlayState.Ended
import io.github.ensarhamzic.breeze.playback.PlayState.Failed
import io.github.ensarhamzic.breeze.playback.PlayState.Idle
import io.github.ensarhamzic.breeze.playback.PlayState.Opening
import io.github.ensarhamzic.breeze.playback.PlayState.Paused
import io.github.ensarhamzic.breeze.playback.PlayState.Playing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * How long a channel must stay chosen before it opens. No stream opens sooner than this after the
 * last one closed either, so that a server which allows one connection notices.
 */
private const val SETTLE_MS = 300L
private const val CHECK_MS = 1_000L
private const val GOOD_MS = 10_000L
private const val OPENING_LIMIT_MS = 15_000L
private const val LIVE_STALL_MS = 8_000L
private const val MOVIE_STALL_MS = 20_000L

/** A shorter limit just after the network changed, when the old connection is most likely dead. */
private const val CHANGED_NETWORK_STALL_MS = 2_000L
private const val AWAY_CLOSE_MS = 60_000L

/**
 * Decides what plays, and brings a stream back by itself when it fails, ends or freezes. The app has
 * one of these, with one player, so there is never more than one stream.
 *
 * Can be called from any thread. The work is done in [scope], which must run on the one thread that
 * [player] belongs to. [clock] is in milliseconds and must run evenly with the delays of [scope].
 */
class PlayerController(
    private val player: StreamPlayer,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) {
    private val _current = MutableStateFlow<Playable?>(null)
    private val _state = MutableStateFlow<PlayState>(Idle)
    private val _progress = MutableStateFlow(Progress())

    val current: StateFlow<Playable?> = _current.asStateFlow()
    val state: StateFlow<PlayState> = _state.asStateFlow()

    /** Renewed about once a second while a stream is open. */
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    /** These three stay as they were while the stream is being reopened. */
    val picture: StateFlow<PictureSize?> get() = player.picture
    val tracks: StateFlow<List<Track>> get() = player.tracks
    val cues: StateFlow<List<Cue>> get() = player.cues

    // About the item.
    private var container: Container? = null
    private var containerChanged = false
    private var startMs = 0L
    private var playedMs = 0L
    private var hasPlayed = false

    /** Whether the person wants it to play. False while paused, also by the system. */
    private var wanted = false

    // About the current series of attempts.
    private var failures = 0
    private var reconnecting = false
    private var failedForGood = false

    // About the stream that is open.
    private var isOpen = false
    private var ready = false
    private var heldBack = false
    private var networkChanged = false
    private var goodMs = 0L
    private var openingSince = 0L
    private var lastClockMs: Long? = null
    private var measuredAt = 0L
    private var movedAt = 0L
    private var lastFrames = 0
    private var framesSeen = false
    private var frameAt = 0L

    private var closedAt = Long.MIN_VALUE / 2
    private var opening: Job? = null
    private var openingIsRetry = false
    private var checking: Job? = null
    private var closing: Job? = null

    private var onScreen = true
    private var inPicture = false
    private var away = false

    /** Plays [item] from [startMs], which only counts for a movie. */
    fun play(item: Playable, startMs: Long = 0) = onThread {
        if (item.isSameStream(_current.value)) {
            when (_state.value) {
                is Failed, Ended -> restart(startMs)
                Paused -> goOn()
                else -> Unit
            }
        } else {
            val wait = if (_state.value == Idle) 0 else SETTLE_MS
            close()
            player.forget()
            _current.value = item
            container = null
            containerChanged = false
            playedMs = 0
            hasPlayed = false
            restart(startMs, wait)
        }
    }

    /** For the button on the error, and to skip the wait before the next attempt. */
    fun retry() = onThread {
        when (_state.value) {
            is Failed -> newSeries()
            Ended -> restart(0)
            is Opening -> if (openingIsRetry) newSeries()
            else -> Unit
        }
    }

    fun pause() = onThread { hold() }

    fun resume() = onThread { goOn() }

    fun stop() = onThread {
        if (_current.value == null) return@onThread
        close()
        player.forget()
        wanted = false
        _current.value = null
        _state.value = Idle
        _progress.value = Progress()
    }

    /** Does nothing for live. */
    fun seekTo(positionMs: Long) = onThread {
        if (_current.value?.isLive != false) return@onThread
        startMs = positionMs.coerceAtLeast(0)
        if (isOpen) {
            measure()
            player.seekTo(startMs)
            // The jump itself is not playing.
            lastClockMs = player.now().clockMs
            movedAt = clock()
        } else if (_state.value == Ended) {
            restart(startMs)
        }
        _progress.value = _progress.value.copy(positionMs = startMs)
    }

    /** Null turns that kind off. */
    fun choose(kind: TrackKind, id: String?) = onThread { player.choose(kind, id) }

    fun show(view: SurfaceView) = onThread { player.show(view) }

    /** Does nothing if another view has taken over, as after rotation. */
    fun hide(view: SurfaceView) = onThread { player.hide(view) }

    fun appLeft() = onThread {
        onScreen = false
        checkAway()
    }

    fun appReturned() = onThread {
        onScreen = true
        checkAway()
    }

    /** The screen says when it enters and leaves picture in picture, where watching goes on. */
    fun setPictureInPicture(on: Boolean) = onThread {
        inPicture = on
        checkAway()
    }

    /** The network came back, or another one took over. */
    fun networkReturned() = onThread {
        if (_current.value == null || away || !wanted) return@onThread
        when {
            _state.value is Failed -> if (!failedForGood) newSeries()
            openingIsRetry -> newSeries()
            !isOpen -> Unit
            // It may well live on: the old network often stays for a while.
            ready && !player.now().buffering -> {
                measure()
                networkChanged = true
                // It has to prove itself again on this network.
                goodMs = 0
            }
            else -> {
                keepPosition()
                newSeries()
            }
        }
    }

    private fun onThread(action: () -> Unit) {
        scope.launch { action() }
    }

    private fun restart(startMs: Long, waitMs: Long = 0) {
        this.startMs = startMs
        _progress.value = Progress(positionMs = startMs, playedMs = playedMs)
        // A movie that is asked for while nobody looks waits for them.
        wanted = !away || _current.value?.isLive == true
        newSeries(waitMs)
    }

    private fun newSeries(waitMs: Long = 0) {
        failures = 0
        reconnecting = hasPlayed
        failedForGood = false
        openIn(waitMs)
    }

    private fun openIn(waitMs: Long, isRetry: Boolean = false) {
        close()
        if (away || !wanted) {
            _state.value = Paused
            return
        }
        showState()
        openingIsRetry = isRetry
        opening = scope.launch {
            delay(maxOf(waitMs, closedAt + SETTLE_MS - clock()))
            opening = null
            openingIsRetry = false
            open()
        }
    }

    private fun open() {
        val item = _current.value ?: return
        val now = clock()
        isOpen = true
        goodMs = 0
        lastClockMs = null
        measuredAt = now
        framesSeen = false
        lastFrames = 0
        restartLimits()
        checking = scope.launch {
            while (true) {
                delay(CHECK_MS)
                check()
            }
        }
        player.open(item, container, if (item.isLive) 0 else startMs, wanted, ::onEvent)
    }

    /** Closes the stream, if one is open, and gives up everything that was going to happen. */
    private fun close() {
        opening?.cancel()
        opening = null
        openingIsRetry = false
        checking?.cancel()
        closing?.cancel()
        if (isOpen) {
            player.close()
            closedAt = clock()
        }
        isOpen = false
        ready = false
        heldBack = false
        networkChanged = false
    }

    private fun onEvent(event: StreamEvent) {
        when (event) {
            StreamEvent.Ready -> {
                ready = true
                hasPlayed = true
                movedAt = clock()
                showState()
            }
            StreamEvent.Buffering -> Unit
            StreamEvent.Ended -> {
                if (_current.value?.isLive == true) {
                    failed(Problem(FailReason.LOST))
                } else {
                    measure()
                    close()
                    _state.value = Ended
                }
                return
            }
            StreamEvent.PausedBySystem -> {
                measure()
                wanted = false
                showState()
            }
            is StreamEvent.HeldBack -> {
                measure()
                heldBack = event.held
                restartLimits()
                showState()
            }
            is StreamEvent.Failed -> {
                failed(event.problem)
                return
            }
        }
        measure()
    }

    private fun failed(problem: Problem) {
        measure()
        keepPosition()
        val onNewNetwork = networkChanged
        close()
        if (problem.tryAs != null && !containerChanged) {
            containerChanged = true
            container = problem.tryAs
            openIn(0)
            return
        }
        when {
            problem.forGood -> {
                failedForGood = true
                _state.value = Failed(problem.reason)
            }
            !wanted -> _state.value = Paused
            onNewNetwork -> newSeries()
            else -> {
                failures++
                reconnecting = true
                val wait = retryDelayMs(failures)
                if (wait != null) openIn(wait, isRetry = true) else _state.value = Failed(finalReason(problem))
            }
        }
    }

    private fun finalReason(problem: Problem) =
        if (problem.reason == FailReason.UNREACHABLE && hasPlayed) FailReason.LOST else problem.reason

    private fun hold() {
        if (_current.value == null || _state.value is Failed || _state.value == Ended) return
        wanted = false
        if (isOpen) {
            measure()
            player.setPlaying(false)
        } else {
            close()
        }
        _state.value = Paused
    }

    private fun goOn() {
        when {
            _current.value == null || away -> Unit
            _state.value is Failed -> newSeries()
            _state.value == Ended -> restart(0)
            _state.value != Paused -> Unit
            else -> {
                wanted = true
                if (isOpen) {
                    player.setPlaying(true)
                    restartLimits()
                    showState()
                } else {
                    newSeries()
                }
            }
        }
    }

    private fun checkAway() {
        val gone = !onScreen && !inPicture
        if (gone == away) return
        away = gone
        val item = _current.value ?: return
        val state = _state.value
        if (gone) {
            if (state is Failed || state == Ended) return
            if (item.isLive) {
                close()
                _state.value = Paused
            } else {
                hold()
                closing = scope.launch {
                    delay(AWAY_CLOSE_MS)
                    keepPosition()
                    close()
                }
            }
        } else {
            closing?.cancel()
            if (item.isLive && wanted && !failedForGood) newSeries()
        }
    }

    private fun showState() {
        _state.value = when {
            !wanted || heldBack -> Paused
            ready -> Playing
            reconnecting -> Opening(maxOf(1, failures))
            else -> Opening(failures)
        }
    }

    private fun keepPosition() {
        if (ready && _current.value?.isLive == false) startMs = player.now().positionMs
    }

    /** Starts all the limits over, as after a pause. */
    private fun restartLimits() {
        val now = clock()
        openingSince = now
        movedAt = now
        frameAt = now
    }

    /** Looks how far the stream has come since the last time. */
    private fun measure(): Snapshot {
        val snapshot = player.now()
        val now = clock()
        if (snapshot.clockMs != lastClockMs) {
            lastClockMs?.let {
                val played = (snapshot.clockMs - it).coerceIn(0, now - measuredAt)
                playedMs += played
                goodMs += played
            }
            lastClockMs = snapshot.clockMs
            movedAt = now
        }
        measuredAt = now
        if (goodMs >= GOOD_MS) {
            failures = 0
            networkChanged = false
        }
        _progress.value = Progress(
            // Not known yet, or not reached yet.
            positionMs = if (ready) snapshot.positionMs else _progress.value.positionMs,
            durationMs = snapshot.durationMs?.takeIf { _current.value?.isLive == false },
            playedMs = playedMs,
            buffering = snapshot.buffering,
        )
        return snapshot
    }

    private fun check() {
        val snapshot = measure()
        val now = clock()
        if (!wanted || heldBack) {
            restartLimits()
            return
        }
        val live = _current.value?.isLive == true
        // Pictures that never came are not a freeze, and nothing is drawn without a surface.
        if (snapshot.frames > 0) framesSeen = true
        if (snapshot.frames != lastFrames || !ready || !snapshot.drawsVideo || !framesSeen) frameAt = now
        lastFrames = snapshot.frames

        val stallLimit = when {
            networkChanged && snapshot.buffering -> CHANGED_NETWORK_STALL_MS
            live -> LIVE_STALL_MS
            else -> MOVIE_STALL_MS
        }
        val stuck = when {
            !ready -> now - openingSince >= OPENING_LIMIT_MS
            now - movedAt >= stallLimit -> true
            else -> live && now - frameAt >= LIVE_STALL_MS
        }
        if (stuck) failed(Problem(FailReason.UNREACHABLE))
    }
}
