package io.github.ensarhamzic.breeze.data.refresh

import io.github.ensarhamzic.breeze.data.xtream.LoadError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface RefreshState {
    data object Idle : RefreshState

    /** [count] entries have arrived so far. */
    data class Loading(val count: Int) : RefreshState

    /** The old list is still there. With Xtream, the types that arrived before are new. */
    data class Failed(val error: LoadError) : RefreshState

    /** The new list has fewer than half as many items as the old one, which is still there. */
    data class MuchSmaller(val before: Int, val after: Int) : RefreshState
}

/**
 * Refreshes playlists, each one at most once at a time. The work runs in [scope], so it goes on
 * when the caller goes away.
 */
class RefreshService(private val importer: CatalogImporter, private val scope: CoroutineScope) {
    private class Run(val acceptSmaller: Boolean, val result: Deferred<RefreshState>)

    private val states = HashMap<Long, MutableStateFlow<RefreshState>>()

    /** The running refresh of each playlist, and after it the one that waits for it. */
    private val runs = HashMap<Long, List<Run>>()

    /** How the last refresh in this process ended, or how far the current one is. */
    fun state(playlistId: Long): StateFlow<RefreshState> = mutableState(playlistId).asStateFlow()

    /**
     * Returns the state the refresh ends in. Joins a refresh that is already running, unless that
     * one would turn down a list that [acceptSmaller] allows; then a new one follows it.
     */
    suspend fun refresh(playlistId: Long, acceptSmaller: Boolean = false): RefreshState =
        run(playlistId, acceptSmaller).await()

    private fun run(playlistId: Long, acceptSmaller: Boolean): Deferred<RefreshState> =
        synchronized(runs) {
            val current = runs[playlistId].orEmpty()
            current.firstOrNull { it.acceptSmaller || !acceptSmaller }?.let { return it.result }

            val previous = current.lastOrNull()?.result
            val result = scope.async(start = CoroutineStart.LAZY) {
                previous?.join()
                val state = mutableState(playlistId)
                importer.refresh(playlistId, acceptSmaller) { state.value = RefreshState.Loading(it) }
                    .also { state.value = it }
            }
            val run = Run(acceptSmaller, result)
            runs[playlistId] = current + run
            // Before anyone who waits for the result can ask for the next refresh.
            result.invokeOnCompletion { forget(playlistId, run) }
            result.start()
            result
        }

    private fun forget(playlistId: Long, run: Run) = synchronized(runs) {
        val left = runs[playlistId].orEmpty() - run
        if (left.isEmpty()) runs.remove(playlistId) else runs[playlistId] = left
    }

    private fun mutableState(playlistId: Long): MutableStateFlow<RefreshState> =
        synchronized(states) { states.getOrPut(playlistId) { MutableStateFlow(RefreshState.Idle) } }
}
