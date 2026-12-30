package io.github.ensarhamzic.breeze.data.refresh

import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll

sealed interface RefreshState {
    data object Idle : RefreshState

    /** [count] entries have arrived so far. */
    data class Loading(val count: Int) : RefreshState

    /** The old list is still there. With Xtream, the types that arrived before are new. */
    data class Failed(val error: LoadError) : RefreshState

    /**
     * Some types have fewer than half as many items as before, so their old lists are still there;
     * with M3U the others are too. Only those types are in [types], because growth in another one would
     * hide the loss.
     */
    data class MuchSmaller(val types: List<Shrunk>) : RefreshState
}

/** A type with the number of items it has, and that of the list that was held back. */
data class Shrunk(val type: ItemType, val before: Int, val after: Int)

/**
 * Refreshes playlists, each one at most once at a time. The work runs in [scope], so it goes on
 * when the caller goes away. [onStart] is called when one really begins.
 */
class RefreshService(
    private val importer: CatalogImporter,
    private val scope: CoroutineScope,
    private val onStart: () -> Unit = {},
) {
    private class Run(val accepted: TurnedDown?) {
        lateinit var result: Deferred<RefreshState>

        /** Whether it is too late to join, because the source may have changed unnoticed. */
        var closed = false
    }

    private val lock = Any()
    private val states = HashMap<Long, MutableStateFlow<RefreshState>>()

    /** What the last [RefreshState.MuchSmaller] of each playlist was about. */
    private val turnedDown = HashMap<Long, TurnedDown>()

    /** The running refresh of each playlist, and after it the ones that wait for it. */
    private val runs = HashMap<Long, List<Run>>()

    /** How the last refresh in this process ended, or how far the current one is. */
    fun state(playlistId: Long): StateFlow<RefreshState> = mutableState(playlistId).asStateFlow()

    /** Returns when no refresh of the playlist is running or waiting. Cancelling it stops none. */
    suspend fun awaitRunning(playlistId: Long) {
        while (true) {
            val running = synchronized(lock) {
                runs[playlistId]?.firstOrNull { !it.result.isCompleted }?.result
            } ?: return
            running.join()
        }
    }

    /**
     * Cancels every refresh of the playlist and returns when none is left. Whoever waits for one is
     * cancelled too. For before the playlist is changed or removed.
     */
    suspend fun stop(playlistId: Long) {
        while (true) {
            val running = synchronized(lock) {
                runs[playlistId].orEmpty().onEach { it.closed = true }.map { it.result }.filterNot { it.isCompleted }
            }
            if (running.isEmpty()) break
            running.forEach { it.cancel() }
            running.joinAll()
        }
        synchronized(lock) { turnedDown.remove(playlistId) }
        mutableState(playlistId).value = RefreshState.Idle
    }

    /** Takes the question of a [RefreshState.MuchSmaller] away until the next refresh. */
    fun dismiss(playlistId: Long) {
        val state = mutableState(playlistId)
        val current = state.value
        // Not if a refresh has begun in the meantime.
        if (current is RefreshState.MuchSmaller) state.compareAndSet(current, RefreshState.Idle)
    }

    /**
     * Returns the state the refresh ends in. Joins one that is running or waiting, if that does the
     * same or more.
     *
     * [acceptSmaller] takes the list that the last [RefreshState.MuchSmaller] was about, and still
     * asks if what arrives is much smaller than that. Without one it makes no difference.
     */
    suspend fun refresh(playlistId: Long, acceptSmaller: Boolean = false): RefreshState =
        run(playlistId, acceptSmaller).await()

    private fun run(playlistId: Long, acceptSmaller: Boolean): Deferred<RefreshState> =
        synchronized(lock) {
            // Taken now: what a refresh in between turns down is not what was accepted.
            val accepted = if (acceptSmaller) turnedDown[playlistId] else null
            val current = runs[playlistId].orEmpty()
            current.firstOrNull { !it.closed && (accepted == null || it.accepted === accepted) }
                ?.let { return it.result }

            val previous = current.lastOrNull()?.result
            val run = Run(accepted)
            run.result = scope.async(start = CoroutineStart.LAZY) {
                previous?.join()
                work(playlistId, run)
            }
            runs[playlistId] = current + run
            run.result.invokeOnCompletion { forget(playlistId, run) }
            run.result.start()
            run.result
        }

    private suspend fun work(playlistId: Long, run: Run): RefreshState {
        val state = mutableState(playlistId)
        // For when the import breaks down and there is no result.
        var end: RefreshState = RefreshState.Failed(LoadError.INTERRUPTED)
        try {
            onStart()
            val result = importer.refresh(
                playlistId,
                run.accepted,
                onClosing = { close(run) },
                onReplaced = { forgetCount(playlistId, it) },
                onCount = { state.value = RefreshState.Loading(it) },
            )
            end = result.state
            remember(playlistId, result)
            return end
        } catch (e: CancellationException) {
            end = RefreshState.Idle
            throw e
        } finally {
            // First, so that whoever reacts to the state gets a new refresh and not this one.
            close(run)
            state.value = end
        }
    }

    private fun close(run: Run) = synchronized(lock) { run.closed = true }

    /** A failure leaves the last answer as it was: it can still be accepted. */
    private fun remember(playlistId: Long, result: RefreshResult) = synchronized(lock) {
        when {
            result.turnedDown != null -> turnedDown[playlistId] = result.turnedDown
            result.state == RefreshState.Idle -> turnedDown.remove(playlistId)
        }
    }

    /** Its count was about a list that has now been replaced, so it allows nothing any more. */
    private fun forgetCount(playlistId: Long, type: ItemType) = synchronized(lock) {
        val old = turnedDown[playlistId] ?: return@synchronized
        val left = old.counts - type
        when {
            left.isEmpty() -> turnedDown.remove(playlistId)
            left.size < old.counts.size -> turnedDown[playlistId] = TurnedDown(old.source, left)
        }
    }

    private fun forget(playlistId: Long, run: Run) = synchronized(lock) {
        val left = runs[playlistId].orEmpty() - run
        if (left.isEmpty()) runs.remove(playlistId) else runs[playlistId] = left
    }

    private fun mutableState(playlistId: Long): MutableStateFlow<RefreshState> =
        synchronized(lock) { states.getOrPut(playlistId) { MutableStateFlow(RefreshState.Idle) } }
}
