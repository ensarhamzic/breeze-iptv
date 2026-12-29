package io.github.ensarhamzic.breeze.data.refresh

import android.app.Activity
import android.content.res.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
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
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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
        withTimeout(10_000) { while (waiting().isEmpty()) delay(20) }

        val job = waiting().single()
        assertEquals(NetworkType.CONNECTED, job.constraints.requiredNetworkType)
        assertTrue(job.constraints.requiresBatteryNotLow())
        assertEquals(TimeUnit.HOURS.toMillis(12), job.periodicityInfo?.repeatIntervalMillis)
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

    @Test fun the_worker_succeeds_with_nothing_to_do() = runBlocking {
        val worker = TestListenableWorkerBuilder<RefreshWorker>(app).build()

        assertEquals(ListenableWorker.Result.success(), worker.doWork())
    }

    @Test fun rotation_is_not_opening_the_app_but_coming_back_is() {
        var opened = 0
        app.registerActivityLifecycleCallbacks(OpenWatcher { opened++ })
        val activity = Robolectric.buildActivity(Activity::class.java)

        activity.setup()
        assertEquals(1, opened)
        val landscape = Configuration(app.resources.configuration)
        landscape.orientation = Configuration.ORIENTATION_LANDSCAPE
        activity.configurationChange(landscape)
        assertEquals(1, opened)
        activity.pause().stop()
        activity.restart().start().resume()
        assertEquals(2, opened)
    }
}
