package io.github.ensarhamzic.breeze.data.refresh

import android.app.Activity
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.ensarhamzic.breeze.BreezeApp
import io.github.ensarhamzic.breeze.OpenWatcher
import io.github.ensarhamzic.breeze.data.RefreshEvery
import io.github.ensarhamzic.breeze.data.RefreshEvery.H12
import io.github.ensarhamzic.breeze.data.RefreshEvery.H24
import io.github.ensarhamzic.breeze.data.RefreshEvery.H48
import io.github.ensarhamzic.breeze.data.RefreshEvery.MANUAL
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.annotation.Config

private const val NOW = 1_800_000_000_000

private val Int.ago get() = NOW - hours.inWholeMilliseconds

/** The app as it starts, with a WorkManager that a test can look into. */
class ScheduledApp : BreezeApp() {
    override fun onCreate() {
        WorkManagerTestInitHelper.initializeTestWorkManager(this)
        super.onCreate()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = ScheduledApp::class)
class RefreshScheduleTest {
    private val app get() = RuntimeEnvironment.getApplication() as ScheduledApp
    private val work get() = WorkManager.getInstance(app)

    private fun jobs(): List<WorkInfo> = work.getWorkInfosForUniqueWork("refresh").get()

    private fun waiting() = jobs().filterNot { it.state.isFinished }

    private val catalog get() = app.container.db.catalogDao()

    private suspend fun addPlaylist(): Long =
        catalog.insertPlaylist(Playlist(0, "Home", PlaylistKind.M3U, byteArrayOf(1), null, null, null, null, null))

    /** Waits for the job that the first playlist brings, so that it cannot come in the middle of a test. */
    @Before fun started() = runBlocking {
        addPlaylist()
        withTimeout(10_000) { while (waiting().isEmpty()) delay(20) }
    }

    @Test fun the_last_playlist_takes_the_job_with_it() = runBlocking {
        val second = addPlaylist()
        val job = waiting().single().id

        catalog.deletePlaylist(second)
        delay(300)
        assertEquals(job, waiting().single().id)

        catalog.playlists().first().forEach { catalog.deletePlaylist(it.id) }
        withTimeout(10_000) { while (waiting().isNotEmpty()) delay(20) }

        addPlaylist()
        withTimeout(10_000) { while (waiting().isEmpty()) delay(20) }
    }

    @After fun close() {
        app.container.db.close()
        WorkManagerTestInitHelper.closeWorkDatabase()
    }

    @Test fun stale_rules() {
        assertTrue(isStale(null, H24, NOW))
        assertTrue(isStale(25.ago, H24, NOW))
        assertFalse(isStale(23.ago, H24, NOW))
        assertFalse(isStale(999.ago, MANUAL, NOW))
        assertFalse(isStale(null, MANUAL, NOW))
    }

    @Test fun stale_exactly_at_the_limit() {
        for (every in listOf(H12, H24, H48)) {
            val limit = every.hours!!.ago
            assertTrue(isStale(limit, every, NOW))
            assertFalse(isStale(limit + 1, every, NOW))
        }
    }

    @Test fun a_time_in_the_future_is_stale() {
        assertTrue(isStale(NOW + 1, H24, NOW))
        assertFalse(isStale(NOW, H24, NOW))
        assertFalse(isStale(NOW + 1, MANUAL, NOW))
    }

    @Test fun starting_the_app_schedules_one_job() = runBlocking {
        val job = waiting().single()
        assertEquals(NetworkType.UNMETERED, job.constraints.requiredNetworkType)
        assertTrue(job.constraints.requiresBatteryNotLow())
        assertEquals(TimeUnit.HOURS.toMillis(12), job.periodicityInfo?.repeatIntervalMillis)
    }

    @Test fun a_job_from_before_gets_the_new_condition() {
        val old = PeriodicWorkRequestBuilder<RefreshWorker>(12, TimeUnit.HOURS)
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build()
        work.enqueueUniquePeriodicWork("refresh", ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, old).result.get()
        assertEquals(NetworkType.CONNECTED, waiting().single().constraints.requiredNetworkType)

        scheduleRefresh(work, H24)

        val job = waiting().single()
        assertEquals(old.id, job.id)
        assertEquals(NetworkType.UNMETERED, job.constraints.requiredNetworkType)
    }

    @Test fun manual_cancels_background_work() {
        scheduleRefresh(work, H24)

        scheduleRefresh(work, MANUAL)

        assertEquals(emptyList<WorkInfo>(), waiting())
    }

    @Test fun changing_interval_replaces_work() {
        scheduleRefresh(work, H24)
        val first = waiting().single()

        for (every in listOf(H12, H48, H48)) scheduleRefresh(work, every)

        val job = waiting().single()
        assertEquals(first.id, job.id)
        assertEquals(TimeUnit.HOURS.toMillis(12), job.periodicityInfo?.repeatIntervalMillis)
        assertEquals(first.nextScheduleTimeMillis, job.nextScheduleTimeMillis)
    }

    @Test fun work_can_be_scheduled_again_after_manual() {
        for (every in listOf<RefreshEvery>(H24, MANUAL, H12)) scheduleRefresh(work, every)

        assertEquals(1, waiting().size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun a_read_error_does_not_end_following_the_settings() = runTest {
        var reads = 0
        val store = SettingsStore(
            object : DataStore<Preferences> {
                override val data = flow {
                    if (reads++ == 0) throw IOException("busy")
                    emit(preferencesOf(stringPreferencesKey("refreshEvery") to "MANUAL"))
                }

                override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences) =
                    error("Not written")
            },
        )

        val following = launch { followSettings(store, flowOf(true), work) }
        runCurrent()
        assertEquals(1, waiting().size)

        advanceUntilIdle()

        assertEquals(emptyList<WorkInfo>(), waiting())
        assertEquals(2, reads)
        following.cancel()
    }

    @Test fun online_needs_a_network_with_internet_but_not_a_validated_one() {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        assertFalse(isOnline(app))

        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        assertTrue(isOnline(app))

        shadowOf(manager).setDefaultNetworkActive(false)
        shadowOf(manager).setActiveNetworkInfo(null)
        assertFalse(isOnline(app))
    }

    @Test fun the_worker_succeeds_with_nothing_to_do() = runBlocking {
        val worker = TestListenableWorkerBuilder<RefreshWorker>(app).build()

        catalog.playlists().first().forEach { catalog.deletePlaylist(it.id) }
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
    }

    @Test fun rotation_is_not_opening_the_app_but_coming_back_is() {
        var opened = 0
        var left = 0
        app.registerActivityLifecycleCallbacks(OpenWatcher(left = { left++ }) { opened++ })
        val activity = Robolectric.buildActivity(Activity::class.java)

        activity.setup()
        assertEquals(1, opened)
        val landscape = Configuration(app.resources.configuration)
        landscape.orientation = Configuration.ORIENTATION_LANDSCAPE
        activity.configurationChange(landscape)
        assertEquals(1, opened)
        assertEquals(0, left)
        activity.pause().stop()
        assertEquals(1, left)
        activity.restart().start().resume()
        assertEquals(2, opened)
    }
}
