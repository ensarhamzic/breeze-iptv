package io.github.ensarhamzic.breeze.data.refresh

import io.github.ensarhamzic.breeze.data.RefreshEvery
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.guide.GuideImporter
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val guideEvery = RefreshEvery.H12

/** How long after an attempt that did not bring all of it the next one has to wait. */
private val attemptWait = 1.hours

/**
 * Whether what was last loaded at [updatedAt] is due again. A time after [now] means that the clock
 * was moved back, so nothing is known about its age.
 */
fun isStale(updatedAt: Long?, every: RefreshEvery, now: Long): Boolean {
    val hours = every.hours ?: return false
    return updatedAt == null || updatedAt > now || now - updatedAt >= hours.hours.inWholeMilliseconds
}

private fun isWaiting(triedAt: Long?, now: Long) =
    triedAt != null && now - triedAt in 0 until attemptWait.inWholeMilliseconds

/** What is known about the guide of a playlist besides its time. [FAILED] also if only a part of it arrived. */
enum class GuideState { IDLE, LOADING, FAILED }

/**
 * The refreshing that nobody asked for, from the background job and from opening the app, and the guide
 * that comes with a list. It throws
 * only on cancellation and an [Error]: what goes wrong is tried again later.
 */
class AutoRefresh(
    private val dao: CatalogDao,
    private val playlists: PlaylistRepository,
    private val settings: SettingsStore,
    private val lists: RefreshService,
    private val guides: GuideImporter,
    private val online: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** So that of two checks of a playlist, the second one sees what the first one did. */
    private val checking = ConcurrentHashMap<Long, Mutex>()

    /** What holds that lock now, so that it can be stopped. */
    private val running = ConcurrentHashMap<Long, Job>()

    /** How many changes of a playlist are waiting or being made. */
    private val changes = ConcurrentHashMap<Long, Int>()

    private val guideStates = ConcurrentHashMap<Long, MutableStateFlow<GuideState>>()

    /** How the last guide in this process ended, or that one is loading. */
    fun guide(playlistId: Long): StateFlow<GuideState> = mutableGuide(playlistId).asStateFlow()

    private fun mutableGuide(playlistId: Long) = guideStates.getOrPut(playlistId) { MutableStateFlow(GuideState.IDLE) }

    /** One playlist after another. */
    suspend fun checkAll() = quietly {
        playlists.playlists.first().forEach { check(it.id) }
    }

    suspend fun checkActive() = quietly {
        playlists.active.first()?.let { check(it.id) }
    }

    /** Refreshes the list of the playlist if it is due, and then its guide if that is. */
    suspend fun check(playlistId: Long) {
        inTurn(playlistId) {
            // Apart, so that the guide is tried whatever happens to the list.
            quietly { checkList(playlistId) }
            quietly { checkGuide(playlistId) }
        }
    }

    /** One after another for each playlist. Does nothing if [whileStopped] is waiting for its turn. */
    private suspend fun inTurn(playlistId: Long, work: suspend () -> Unit) {
        checking.getOrPut(playlistId) { Mutex() }.withLock {
            coroutineScope {
                val job = launch(start = CoroutineStart.LAZY) { work() }
                running[playlistId] = job
                // Looked at after that, and the other way round there, so that one of the two sees the other.
                if (changes.containsKey(playlistId)) job.cancel()
                // Stopping it is no failure of the caller, which can have other playlists to check.
                job.join()
                running.remove(playlistId)
            }
        }
    }

    /**
     * Makes a [change] to the playlist while nothing of it is loading: what is running is cancelled, and
     * what comes in the meantime waits.
     */
    suspend fun whileStopped(playlistId: Long, change: suspend () -> Unit) {
        changes.merge(playlistId, 1, Int::plus)
        var isWaiting = true
        val begin = {
            if (isWaiting) changes.computeIfPresent(playlistId) { _, count -> (count - 1).takeIf { it > 0 } }
            isWaiting = false
        }
        try {
            running[playlistId]?.cancel()
            checking.getOrPut(playlistId) { Mutex() }.withLock {
                begin()
                lists.stop(playlistId)
                mutableGuide(playlistId).value = GuideState.IDLE
                change()
            }
        } finally {
            begin()
        }
    }

    /**
     * Refreshes the guide of the playlist if it is due, whatever the settings and earlier failures say.
     * For after a list refresh that the person asked for. With [evenFresh] it need not be due either.
     */
    suspend fun loadGuide(playlistId: Long, evenFresh: Boolean = false) =
        inTurn(playlistId) { quietly { checkGuide(playlistId, asked = true, evenFresh) } }

    private suspend fun checkList(playlistId: Long) {
        val every = settings.settings.first().refreshEvery
        val playlist = dao.playlist(playlistId) ?: return
        val now = clock()
        if (!isStale(playlist.updatedAt, every, now) || isWaiting(playlist.triedAt, now)) return
        // Without a network nothing is tried, so there is nothing to wait after either.
        if (!online()) return
        // Before the request, so that it counts also if the process is killed during it.
        dao.setTried(playlistId, playlist.secret, now)
        lists.refresh(playlistId)
    }

    private suspend fun checkGuide(playlistId: Long, asked: Boolean = false, evenFresh: Boolean = false) {
        if (!asked && settings.settings.first().refreshEvery == RefreshEvery.MANUAL) return
        // A stopped check leaves its list refresh running, and a server may allow only one connection.
        lists.awaitRunning(playlistId)
        // Read after the list, which can bring a new guide address.
        val playlist = dao.playlist(playlistId) ?: return
        val now = clock()
        if (!evenFresh && !isStale(playlist.guideUpdatedAt, guideEvery, now)) return
        if (!asked && isWaiting(playlist.guideTriedAt, now)) return
        if (!guides.hasSomethingToLoad(playlist)) return
        // Again, because the network can be gone after the list.
        if (!online()) return
        dao.setGuideTried(playlistId, playlist.secret, now)
        val state = mutableGuide(playlistId)
        state.value = GuideState.LOADING
        var end = GuideState.IDLE
        try {
            guides.refresh(playlistId)
            val updatedAt = dao.playlist(playlistId)?.guideUpdatedAt
            // Only a complete one changes the time.
            if (updatedAt == playlist.guideUpdatedAt) end = GuideState.FAILED
        } finally {
            state.value = end
        }
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nobody is there to tell, and a message could hold a login.
        }
    }
}
