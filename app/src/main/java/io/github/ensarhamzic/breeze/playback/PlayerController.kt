package io.github.ensarhamzic.breeze.playback

import android.view.SurfaceView
import androidx.media3.common.text.Cue
import io.github.ensarhamzic.breeze.data.isFinished
import io.github.ensarhamzic.breeze.playback.PlayState.Ended
import io.github.ensarhamzic.breeze.playback.PlayState.Failed
import io.github.ensarhamzic.breeze.playback.PlayState.Idle
import io.github.ensarhamzic.breeze.playback.PlayState.Opening
import io.github.ensarhamzic.breeze.playback.PlayState.Paused
import io.github.ensarhamzic.breeze.playback.PlayState.Playing
import kotlin.math.abs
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

/**
 * The limits for a movie or program count from the last bytes that came, because opening it again throws
 * away what has arrived. This one does not. An index of 5 MB takes 15 s from a slow server, and
 * whatever takes so much longer is too slow to be watched.
 */
private const val ARRIVING_LIMIT_MS = 120_000L

/** A shorter limit just after the network changed, when the old connection is most likely dead. */
private const val CHANGED_NETWORK_STALL_MS = 2_000L

/** Pictures further apart than this are not a moving picture. */
private const val MOVING_GAP_MS = 3_000L

/** How often in a row a stream is quickly reopened only because its picture stands still. */
private const val PICTURE_REOPENS = 2

/** After those, for a channel that is known to have a moving picture. */
private const val PICTURE_REOPEN_GAP_MS = 30_000L

/** A paused channel lets its connection go after this, because it may be the only one the server allows. */
private const val LIVE_REST_MS = 10_000L
private const val AWAY_CLOSE_MS = 60_000L

/** Nobody can jump closer to the end of what is in an archive. */
private const val ARCHIVE_EDGE_MS = 10_000L

/** So much can be missing at the end of an archived program, or of what there is so far of one that is still on. */
private const val ARCHIVE_GAP_MS = 120_000L

/** How often an archived program that has not played yet is asked for again when the server says it has none. */
private const val ARCHIVE_RETRIES = 2

/**
 * How long it is asked for again when the server only refuses it. For some seconds that can be about the
 * connection of the channel that was closed just before.
 */
private const val ARCHIVE_REFUSED_MS = 10_000L

/**
 * Decides what plays, and brings a stream back by itself when it fails, ends or freezes. The app has
 * one of these, with one player, so there is never more than one stream.
 *
 * Can be called from any thread. The work is done in [scope], which must run on the one thread that
 * [player] belongs to. [clock] is in milliseconds and must run evenly with the delays of [scope]. [wallClock]
 * tells how much of a program that is still on can be in the archive.
 */
class PlayerController(
    private val player: StreamPlayer,
    private val sound: SoundFocus,
    private val headphones: Headphones,
    private val scope: CoroutineScope,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val clock: () -> Long,
) {
    private val _current = MutableStateFlow<Playable?>(null)
    private val _state = MutableStateFlow<PlayState>(Idle)
    private val _progress = MutableStateFlow(Progress())
    private val _hasPlayed = MutableStateFlow(false)
    private val _isAway = MutableStateFlow(false)

    val current: StateFlow<Playable?> = _current.asStateFlow()
    val state: StateFlow<PlayState> = _state.asStateFlow()

    /** The current item has shown a picture or played sound at least once since it was chosen. */
    val hasPlayed: StateFlow<Boolean> = _hasPlayed.asStateFlow()

    /** Nobody can see the app, not even its small window. */
    val isAway: StateFlow<Boolean> = _isAway.asStateFlow()

    /** Renewed about once a second while a stream is open. */
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    /** These three stay as they were while the stream is being reopened. */
    val picture: StateFlow<PictureSize?> get() = player.picture
    val tracks: StateFlow<List<Track>> get() = player.tracks
    val cues: StateFlow<List<Cue>> get() = player.cues

    // About the item.
    private var pictureReopens = 0
    private var pictureReopenedAt = 0L

    /** Its picture has moved for [GOOD_MS] in a row, so one that stands still is always a freeze. */
    private var hasMoved = false

    /** This channel sends sound with a still picture, so the picture says nothing about a freeze. */
    private var pictureIgnored = false
    private var startMs = 0L
    private var playedMs = 0L

    /**
     * Whether it should play, now or by itself later, as after a call. False while paused. The headphones
     * matter just as long, also when no stream is open.
     */
    private var wanted = false
        set(value) {
            if (value == field) return
            field = value
            if (value) headphones.watch(::hold) else headphones.stop()
        }

    // About a program from an archive. Every place in it can be had from the server as a stream of its own, so
    // its times are counted from the beginning of the program and not of the stream.

    /** Where in the program the stream begins. */
    private var baseMs = 0L

    /** What the clock of the stream showed there. */
    private var baseClockMs = 0L

    /** Its streams can only be read from their beginning, so every other place is asked for. */
    private var asksForPlaces = false

    /** Which of the addresses is used, and the one that has worked, by playlist. */
    private var form = 0
    private val goodForms = HashMap<Long, Int>()
    private var hasTriedForm = false

    /** The server does not know the address that was tried first. */
    private var missedForm = false

    /** Where a stream ended too early. */
    private var cutAt: Long? = null

    // About the current series of attempts.
    private var failures = 0

    /** Those among them where the server said that there is no such archived program. */
    private var misses = 0

    /** When the server first refused an archived program that has not played yet. */
    private var refusedSince: Long? = null
    private var reconnecting = false
    private var failedForGood = false

    /** How the stream is packed, once something else than the address says has worked. */
    private var container: Container? = null

    /** What is tried in this attempt instead, because of how the content looked. */
    private var trying: Container? = null
    private var hasTriedOther = false

    /** The player was told that this stream can only be read from its beginning. */
    private var knowsStart = false

    // About the stream that is open.
    private var isOpen = false
    private var ready = false
    private var networkChanged = false
    private var goodMs = 0L

    /** Played since the last new picture. Counts once another one comes. */
    private var unsureMs = 0L
    private var openingSince = 0L
    private var lastClockMs: Long? = null
    private var measuredAt = 0L
    private var movedAt = 0L
    private var lastBytes = 0L
    private var bytesAt = 0L
    private var lastFrames = 0
    private var framesSeen = false
    private var frameAt = 0L
    private var movingSince = 0L

    private enum class Sound { NONE, HELD, WAITING }

    private var soundIs = Sound.NONE

    private var closedAt = Long.MIN_VALUE / 2
    private var opening: Job? = null
    private var openingIsRetry = false
    private var checking: Job? = null

    /** Closes the stream of a paused channel, or of a movie after the app was left. */
    private var closing: Job? = null

    private var onScreen = true
    private var inPicture = false
    private var away = false
        set(value) {
            field = value
            _isAway.value = value
        }

    /**
     * Plays [item] from [startMs], which only counts for a movie. Without it a movie that failed goes on
     * from its place, and any other starts from the beginning.
     */
    fun play(item: Playable, startMs: Long? = null) = onThread {
        if (item.isSameStream(_current.value)) {
            watchPictureAgain()
            failures = 0
            misses = 0
            refusedSince = null
            when (_state.value) {
                is Failed -> restart(startMs ?: this.startMs)
                Ended -> restart(startMs ?: 0)
                Paused -> goOn()
                else -> Unit
            }
        } else {
            val wait = if (_state.value == Idle) 0 else SETTLE_MS
            close()
            player.forget()
            _current.value = item
            watchPictureAgain()
            hasMoved = false
            asksForPlaces = false
            cutAt = null
            playedMs = 0
            _hasPlayed.value = false
            _progress.value = Progress()
            restart(startMs ?: 0, wait)
        }
    }

    /** For the button on the error, and to skip the wait before the next attempt. */
    fun retry() = onThread {
        if (_state.value is Opening) {
            if (openingIsRetry) newSeries()
        } else {
            goOn()
        }
    }

    /** What has failed plays nothing that could be paused, and it may still return with the network. */
    fun pause() = onThread { if (_state.value !is Failed) hold() }

    fun resume() = onThread { goOn() }

    fun stop() = onThread {
        if (_current.value == null) return@onThread
        close()
        releaseSound()
        player.forget()
        wanted = false
        _current.value = null
        _state.value = Idle
        _progress.value = Progress()
    }

    /** Does nothing for live, and for a stream that is known to have only one place to begin. */
    fun seekTo(positionMs: Long) = onThread {
        _current.value?.past?.let { return@onThread seekIn(it, positionMs) }
        if (_current.value?.isLive != false || (ready && !player.now().canSeek)) return@onThread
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

    /** Within the stream if that is possible, and else with another one that begins there. */
    private fun seekIn(past: Past, positionMs: Long) {
        if (isOpen) measure()
        val snapshot = if (ready) player.now() else null
        val last = (reachable(past) - ARCHIVE_EDGE_MS).coerceAtLeast(0)
        var place = positionMs.coerceIn(0, last)
        val inside = place - baseMs
        val isInside = snapshot != null && snapshot.canSeek && !snapshot.slides && inside in 0 until (snapshot.durationMs ?: 0)
        if (!isInside && asksForPlaces) {
            place = beginning(past, place, from = _progress.value.positionMs)
            if (place > last) return
        }
        cutAt = null
        startMs = place
        if (isInside) {
            player.seekTo(inside)
            lastClockMs = player.now().clockMs
            movedAt = clock()
        } else if (_state.value == Ended) {
            restart(place)
        } else if (isOpen || opening != null) {
            // Several jumps in a row ask only for the last one.
            newSeries(SETTLE_MS, isAsked = true)
        }
        _progress.value = _progress.value.copy(positionMs = place)
    }

    /**
     * The place where a stream for [place] begins. Many servers know only minutes, and then a small step
     * ahead must not lead behind the place that it came [from].
     */
    private fun beginning(past: Past, place: Long, from: Long): Long {
        val begins = linkTo(past, place).from - past.start
        return (if (place > from && begins <= from) begins + 60_000 else begins).coerceAtLeast(0)
    }

    /** The other channels of a playlist can have more addresses than this one. */
    private fun linkTo(past: Past, place: Long): CatchUpLink =
        past.links.link(form.coerceAtMost(past.links.forms - 1), past.start + place, past.stop, wallClock())

    /** How much of a program can be in the archive by now. */
    private fun reachable(past: Past): Long = minOf(past.lengthMs, wallClock() - past.start)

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
        watchPictureAgain()
        when {
            _state.value is Failed -> if (!failedForGood) newSeries()
            openingIsRetry -> newSeries()
            !isOpen -> Unit
            soundIs != Sound.HELD -> networkChanged = true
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

    /** Android found that the internet can be reached. A stream that is open or opening is left alone. */
    fun networkConfirmed() = onThread {
        if (_current.value == null || away || !wanted) return@onThread
        if (openingIsRetry || (_state.value is Failed && !failedForGood)) newSeries()
    }

    private fun onThread(action: () -> Unit) {
        scope.launch { action() }
    }

    private fun restart(startMs: Long, waitMs: Long = 0) {
        this.startMs = startMs
        _progress.value = _progress.value.copy(positionMs = startMs, playedMs = playedMs, buffering = false)
        // A movie that is asked for while nobody looks waits for them.
        wanted = !away || _current.value?.isLive == true
        dropOldRequest()
        newSeries(waitMs)
    }

    /** [isAsked] if the person wants another place, and nothing has failed. */
    private fun newSeries(waitMs: Long = 0, isAsked: Boolean = false) {
        failures = 0
        misses = 0
        refusedSince = null
        reconnecting = _hasPlayed.value && !isAsked
        failedForGood = false
        container = null
        trying = null
        hasTriedOther = false
        knowsStart = false
        hasTriedForm = false
        form = goodForms[_current.value?.playlistId] ?: 0
        openIn(waitMs)
    }

    private fun openIn(waitMs: Long, isRetry: Boolean = false) {
        close()
        if (away || !wanted || !askForSound()) {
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
        unsureMs = 0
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
        val past = item.past
        if (past == null) {
            player.open(item, trying ?: container, if (item.isLive) 0 else startMs, wanted, ::onEvent)
        } else {
            val link = linkTo(past, startMs)
            baseMs = link.from - past.start
            val inside = if (asksForPlaces) 0 else startMs - baseMs
            player.open(item.copy(url = link.url), trying ?: container, inside, wanted, ::onEvent)
        }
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
        networkChanged = false
    }

    private fun onEvent(event: StreamEvent) {
        when (event) {
            StreamEvent.Ready -> {
                if (!ready) baseClockMs = player.now().let { it.clockMs - it.positionMs }
                ready = true
                _current.value?.let { if (it.past != null && it.past.links.forms > 1) goodForms[it.playlistId] = form }
                _hasPlayed.value = true
                trying?.let { container = it }
                movedAt = clock()
                showState()
            }
            StreamEvent.Buffering -> Unit
            StreamEvent.Ended -> {
                measure()
                if (_current.value?.isLive == true) {
                    failed(Problem(FailReason.LOST))
                } else {
                    over()
                }
                return
            }
            is StreamEvent.Failed -> {
                failed(event.problem)
                return
            }
        }
        measure()
    }

    /** Nothing is left of the stream of a movie or program. */
    private fun over() {
        if (!isCutOff(_progress.value)) return finish()
        val past = _current.value?.past ?: return cutOff()
        val place = _progress.value.positionMs
        // An archive that ends twice at the same place has no more.
        val endsAgain = cutAt?.let { abs(place - it) < ARCHIVE_EDGE_MS } == true
        when {
            !endsAgain -> {
                cutAt = place
                cutOff()
            }
            // Ended means for a program that is still on that it has caught up with the channel.
            isStillOn(past) -> failed(Problem(FailReason.LOST, forGood = true))
            else -> finish()
        }
    }

    private fun finish() {
        close()
        releaseSound()
        wanted = false
        _state.value = Ended
    }

    /** Whether a movie that is over now has more, going by its length. */
    private fun isCutOff(progress: Progress): Boolean {
        _current.value?.past?.let { return progress.positionMs < reachable(it) - gap(it) }
        val length = progress.durationMs ?: return false
        return length > 0 && !isFinished(progress.positionMs, length)
    }

    /** An archive is written in pieces, and often begins and ends a little beside the program. */
    private fun gap(past: Past): Long =
        if (isStillOn(past)) ARCHIVE_GAP_MS else minOf(past.lengthMs / 20, ARCHIVE_GAP_MS)

    private fun isStillOn(past: Past): Boolean = reachable(past) < past.lengthMs

    /** Opened again it goes on there, or starts over if it can't seek, for which nobody asked. */
    private fun cutOff() = failed(Problem(FailReason.LOST, forGood = !_progress.value.canSeek))

    private fun failed(problem: Problem) {
        // It would start over, as above.
        if (problem.onlyFromStart && ready && !_progress.value.canSeek) return cutOff()
        measure()
        keepPosition()
        val onNewNetwork = networkChanged
        close()
        if (problem.tryAs != null && !hasTriedOther) {
            // Not kept unless it works: a page that says the account is in use looks like another container.
            hasTriedOther = true
            trying = problem.tryAs
            openIn(0)
            return
        }
        trying = null
        hasTriedOther = false
        val past = _current.value?.past
        if (past != null && problem.onlyFromStart && !asksForPlaces) {
            asksForPlaces = true
            openIn(0)
            return
        }
        // What has played is there. The server only still counts the connection that was closed.
        val isRefused = past != null && !_hasPlayed.value && isRefusal(problem)
        if (isRefused && refusedSince == null) refusedSince = clock()
        // Some servers know only the other address for the same.
        if (isRefused && past.links.forms > 1) {
            if (!hasTriedForm) {
                hasTriedForm = true
                // One that has worked is the right one, also when this program is missing.
                missedForm = problem.isMissing && _current.value?.playlistId !in goodForms
                form = if (form == 0) 1 else 0
                openIn(0)
                return
            }
            // The one that the server knows but refuses is the right one.
            if (!missedForm || problem.isMissing) form = goodForms[_current.value?.playlistId] ?: 0
        }
        // Also from the beginning it is worth a second try, now without a look at the end of the file.
        if (past == null && problem.onlyFromStart && (startMs > 0 || !knowsStart)) {
            startMs = 0
            knowsStart = true
            openIn(0)
            return
        }
        when {
            problem.forGood || (past == null && problem.onlyFromStart) -> {
                failedForGood = true
                wanted = false
                fail(problem.reason)
            }
            !wanted || soundIs != Sound.HELD -> _state.value = Paused
            onNewNetwork -> newSeries()
            else -> {
                failures++
                reconnecting = true
                val wait = if (isRefused) refusedDelayMs(problem) else retryDelayMs(failures)
                when {
                    wait != null -> openIn(wait, isRetry = true)
                    isRefused -> fail(FailReason.REFUSED)
                    else -> fail(finalReason(problem))
                }
            }
        }
    }

    /** The same as [retryDelayMs] for an archived program that has not played yet. */
    private fun refusedDelayMs(problem: Problem): Long? {
        if (problem.isMissing) return if (++misses > ARCHIVE_RETRIES) null else retryDelayMs(failures)
        val left = ARCHIVE_REFUSED_MS - (clock() - (refusedSince ?: clock()))
        return if (left <= 0) null else retryDelayMs(failures)?.coerceAtMost(left)
    }

    /** Whether the server does not give it: it says so, or sends something in which there is nothing to play. */
    private fun isRefusal(problem: Problem) = problem.reason == FailReason.REFUSED ||
        (problem.reason == FailReason.UNSUPPORTED && !problem.forGood && player.tracks.value.isEmpty())

    private fun fail(reason: FailReason) {
        releaseSound()
        _state.value = Failed(reason)
    }

    /** Only the picture stands still. Not an error, so it doesn't use up the attempts. */
    private fun pictureFroze() {
        if (pictureReopens == PICTURE_REOPENS) {
            if (!hasMoved) {
                pictureIgnored = true
                return
            }
            if (clock() - pictureReopenedAt < PICTURE_REOPEN_GAP_MS) return
        } else {
            pictureReopens++
        }
        pictureReopenedAt = clock()
        // It was connected and played its sound, so refusals before that say nothing about the next ones.
        failures = 0
        unsureMs = 0
        reconnecting = true
        trying = null
        hasTriedOther = false
        openIn(retryDelayMs(pictureReopens) ?: 0, isRetry = true)
    }

    private fun watchPictureAgain() {
        pictureReopens = 0
        pictureIgnored = false
    }

    private fun finalReason(problem: Problem): FailReason {
        // An archived program that has played is there and can be played, whatever a busy server sends instead.
        val isLost = _hasPlayed.value && (problem.reason == FailReason.UNREACHABLE || _current.value?.past != null)
        return if (isLost) FailReason.LOST else problem.reason
    }

    private fun hold() {
        // Without headphones, what failed doesn't return by itself either.
        wanted = false
        if (_current.value == null || _state.value is Failed || _state.value == Ended) return
        rest()
        releaseSound()
        _state.value = Paused
    }

    /** Stops playing. The stream stays open, but that of a channel only for a while. */
    private fun rest() {
        if (!isOpen) {
            close()
            return
        }
        measure()
        player.setPlaying(false)
        if (_current.value?.isLive == true && closing?.isActive != true) closeLater(LIVE_REST_MS)
    }

    private fun closeLater(ms: Long) {
        closing?.cancel()
        closing = scope.launch {
            delay(ms)
            keepPosition()
            close()
        }
    }

    /** False if something else has the sound, or if it is refused, which is like a pause. */
    private fun askForSound(): Boolean {
        if (soundIs == Sound.NONE) {
            when (sound.request(::onSound)) {
                FocusAnswer.GRANTED -> soundIs = Sound.HELD
                FocusAnswer.LATER -> soundIs = Sound.WAITING
                FocusAnswer.REFUSED -> wanted = false
            }
        }
        return soundIs == Sound.HELD
    }

    private fun releaseSound() {
        if (soundIs != Sound.NONE) sound.release()
        soundIs = Sound.NONE
    }

    /**
     * For when the person acts. Another app that took the sound for a moment may never say that it is
     * done, but a new request can be granted.
     */
    private fun dropOldRequest() {
        if (soundIs == Sound.WAITING) releaseSound()
    }

    private fun onSound(change: FocusChange) {
        when (change) {
            FocusChange.GAINED -> {
                soundIs = Sound.HELD
                if (wanted && !away) carryOn()
            }
            FocusChange.LOST_FOR_NOW -> {
                soundIs = Sound.WAITING
                rest()
                _state.value = Paused
            }
            FocusChange.LOST -> hold()
        }
    }

    /** Plays the stream that is open, or opens it, once there is sound. */
    private fun carryOn() {
        when {
            !isOpen -> newSeries()
            askForSound() -> {
                closing?.cancel()
                // The stream may have died meanwhile, and then all the attempts are needed.
                failures = 0
                player.setPlaying(true)
                restartLimits()
                showState()
            }
            else -> _state.value = Paused
        }
    }

    /** The person wants it to play. */
    private fun goOn() {
        if (_current.value == null || away) return
        when (_state.value) {
            Ended -> restart(0)
            is Failed, Paused -> {
                wanted = true
                dropOldRequest()
                carryOn()
            }
            else -> Unit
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
                releaseSound()
                _state.value = Paused
            } else {
                // The screen of a call covers the app. That is not a pause by the person.
                if (soundIs == Sound.WAITING) releaseSound() else hold()
                closeLater(AWAY_CLOSE_MS)
            }
        } else {
            closing?.cancel()
            if (wanted && !failedForGood && (item.isLive || state == Paused)) carryOn()
        }
    }

    private fun showState() {
        _state.value = when {
            !wanted || soundIs != Sound.HELD -> Paused
            ready -> Playing
            reconnecting -> Opening(maxOf(1, failures))
            else -> Opening(failures)
        }
    }

    private fun keepPosition() {
        if (ready && _current.value?.isLive == false) startMs = placeOf(player.now())
    }

    private fun placeOf(snapshot: Snapshot): Long {
        val past = _current.value?.past ?: return snapshot.positionMs
        val played = if (snapshot.slides) snapshot.clockMs - baseClockMs else snapshot.positionMs
        return (baseMs + played).coerceIn(0, past.lengthMs)
    }

    /** Starts all the limits over, as after a pause. */
    private fun restartLimits() {
        val now = clock()
        openingSince = now
        movedAt = now
        frameAt = now
        movingSince = now
    }

    /** Looks how far the stream has come since the last time. */
    private fun measure(): Snapshot {
        val snapshot = player.now()
        val now = clock()
        val seesNewPicture = watchPicture(snapshot, now)
        val before = _progress.value
        val live = _current.value?.isLive != false
        if (snapshot.clockMs != lastClockMs) {
            lastClockMs?.let { unsureMs += (snapshot.clockMs - it).coerceIn(0, now - measuredAt) }
            lastClockMs = snapshot.clockMs
            movedAt = now
        }
        if (snapshot.bytes != lastBytes) {
            lastBytes = snapshot.bytes
            bytesAt = now
        }
        measuredAt = now
        val past = _current.value?.past
        if (past != null && ready && (!snapshot.canSeek || snapshot.slides)) asksForPlaces = true
        if (seesNewPicture) {
            playedMs += unsureMs
            goodMs += unsureMs
            unsureMs = 0
        }
        if (goodMs >= GOOD_MS) {
            failures = 0
            networkChanged = false
        }
        _progress.value = Progress(
            // Not known yet, or not reached yet.
            positionMs = if (ready) placeOf(snapshot) else before.positionMs,
            durationMs = if (live) null else past?.lengthMs ?: snapshot.durationMs ?: before.durationMs,
            playedMs = playedMs,
            buffering = snapshot.buffering,
            canSeek = past != null || !live && if (ready) snapshot.canSeek else before.canSeek,
        )
        return snapshot
    }

    /**
     * Whether there is a new picture, or none to expect: there is no video or surface, none came and the
     * channel isn't known for moving ones, or this is a movie, where a still picture is nothing special.
     */
    private fun watchPicture(snapshot: Snapshot, now: Long): Boolean {
        val isNew = snapshot.frames != lastFrames
        lastFrames = snapshot.frames
        if (snapshot.frames > 0) framesSeen = true
        val expected = _current.value?.isLive == true && ready && wanted && soundIs == Sound.HELD &&
            snapshot.drawsVideo && (framesSeen || hasMoved)
        if (!expected) movingSince = now
        if (!expected || isNew) {
            if (now - frameAt >= MOVING_GAP_MS) movingSince = now
            frameAt = now
        }
        if (now - movingSince >= GOOD_MS && frameAt == now) {
            hasMoved = true
            watchPictureAgain()
        }
        return !expected || isNew || pictureIgnored
    }

    private fun check() {
        val snapshot = measure()
        val now = clock()
        if (!wanted || soundIs != Sound.HELD) {
            restartLimits()
            return
        }
        val live = _current.value?.isLive == true
        val past = _current.value?.past
        val place = _progress.value.positionMs
        val stallLimit = when {
            !ready -> OPENING_LIMIT_MS
            networkChanged && snapshot.buffering -> CHANGED_NETWORK_STALL_MS
            live -> LIVE_STALL_MS
            else -> MOVIE_STALL_MS
        }
        val since = if (ready) movedAt else openingSince
        val isArriving = !live && (!ready || snapshot.buffering) && now - bytesAt < stallLimit
        val tooSlow = isArriving && now - since >= ARRIVING_LIMIT_MS
        val stuck = tooSlow || (!isArriving && now - since >= stallLimit)
        // Video that stops arriving stops the sound too, a little later. That is the stall above.
        val stillMoves = movedAt == now && !snapshot.buffering
        when {
            // The stream of a program can go on with the next one, or wait for more at the end of an archive.
            past != null && ready && place >= past.lengthMs -> finish()
            past != null && ready && stuck && !isCutOff(_progress.value) -> finish()
            stuck -> {
                // Another try would take as long again.
                if (tooSlow && !ready) failures = RETRIES
                failed(Problem(FailReason.UNREACHABLE))
            }
            ready && snapshot.isOver && (past != null || isCutOff(_progress.value)) -> over()
            live && stillMoves && !pictureIgnored && now - frameAt >= LIVE_STALL_MS -> pictureFroze()
        }
    }
}
