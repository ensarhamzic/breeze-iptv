package io.github.ensarhamzic.breeze.data.refresh

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.ensarhamzic.breeze.BreezeApp
import io.github.ensarhamzic.breeze.data.RefreshEvery
import io.github.ensarhamzic.breeze.data.SettingsStore
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val WORK_NAME = "refresh"

/** The guide is due this often, however seldom the lists are. */
private const val MAX_INTERVAL_HOURS = 12

/** Checks every playlist in the background. */
class RefreshWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        (applicationContext as BreezeApp).container.autoRefresh.checkAll()
        // Also after a failure: a retry by WorkManager would download large lists again and again.
        return Result.success()
    }
}

/** One periodic job, or none for [RefreshEvery.MANUAL]. Calling it again does not start the job anew. */
fun scheduleRefresh(work: WorkManager, every: RefreshEvery) {
    val hours = every.hours
    if (hours == null) {
        work.cancelUniqueWork(WORK_NAME)
        return
    }
    val interval = minOf(hours, MAX_INTERVAL_HOURS).toLong()
    val constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .setRequiresBatteryNotLow(true)
        .build()
    val request = PeriodicWorkRequestBuilder<RefreshWorker>(interval, TimeUnit.HOURS)
        .setConstraints(constraints)
        .build()
    work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
}

/** Schedules again whenever the setting changes. Does not return while the settings can be read. */
suspend fun followSettings(settings: SettingsStore, work: WorkManager) {
    settings.settings
        .map { it.refreshEvery }
        .distinctUntilChanged()
        // The job that is already scheduled stays.
        .catch { if (it !is IOException) throw it }
        .collect { scheduleRefresh(work, it) }
}
