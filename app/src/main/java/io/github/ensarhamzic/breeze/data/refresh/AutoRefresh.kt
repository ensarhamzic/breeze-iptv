package io.github.ensarhamzic.breeze.data.refresh

import io.github.ensarhamzic.breeze.data.RefreshEvery
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.guide.GuideImporter
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val guideEvery = RefreshEvery.H12

/** How long after an attempt that brought nothing the next one has to wait. */
private val listWait = 1.hours
private val guideWait = 6.hours

/**
 * Whether what was last loaded at [updatedAt] is due again. A time after [now] means that the clock
 * was moved back, so nothing is known about its age.
 */
fun isStale(updatedAt: Long?, every: RefreshEvery, now: Long): Boolean {
    val hours = every.hours ?: return false
    return updatedAt == null || updatedAt > now || now - updatedAt >= hours.hours.inWholeMilliseconds
}

private fun isWaiting(triedAt: Long?, wait: Duration, now: Long) =
    triedAt != null && now - triedAt in 0 until wait.inWholeMilliseconds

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

    /** One playlist after another. */
    suspend fun checkAll() = quietly {
        playlists.playlists.first().forEach { check(it.id) }
    }

    suspend fun checkActive() = quietly {
        playlists.active.first()?.let { check(it.id) }
    }

    /** Refreshes the list of the playlist if it is due, and then its guide if that is. */
    suspend fun check(playlistId: Long) {
        checking.getOrPut(playlistId) { Mutex() }.withLock {
            // Apart, so that the guide is tried whatever happens to the list.
            quietly { checkList(playlistId) }
            quietly { checkGuide(playlistId) }
        }
    }

    /**
     * Refreshes the guide of the playlist if it is due, whatever the settings and earlier failures say.
     * For after a list refresh that the person asked for.
     */
    suspend fun loadGuide(playlistId: Long) {
        checking.getOrPut(playlistId) { Mutex() }.withLock {
            quietly { checkGuide(playlistId, asked = true) }
        }
    }

    private suspend fun checkList(playlistId: Long) {
        val every = settings.settings.first().refreshEvery
        val playlist = dao.playlist(playlistId) ?: return
        val now = clock()
        if (!isStale(playlist.updatedAt, every, now) || isWaiting(playlist.triedAt, listWait, now)) return
        // Without a network nothing is tried, so there is nothing to wait after either.
        if (!online()) return
        // Before the request, so that it counts also if the process is killed during it.
        dao.setTried(playlistId, playlist.secret, now)
        lists.refresh(playlistId)
    }

    private suspend fun checkGuide(playlistId: Long, asked: Boolean = false) {
        if (!asked && settings.settings.first().refreshEvery == RefreshEvery.MANUAL) return
        // A stopped check leaves its list refresh running, and a server may allow only one connection.
        lists.awaitRunning(playlistId)
        // Read after the list, which can bring a new guide address.
        val playlist = dao.playlist(playlistId) ?: return
        val now = clock()
        if (!isStale(playlist.guideUpdatedAt, guideEvery, now)) return
        if (!asked && isWaiting(playlist.guideTriedAt, guideWait, now)) return
        if (!guides.hasSomethingToLoad(playlist)) return
        // Again, because the network can be gone after the list.
        if (!online()) return
        dao.setGuideTried(playlistId, playlist.secret, now)
        guides.refresh(playlistId)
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
