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
import io.github.ensarhamzic.breeze.data.retryUnreadable
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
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
        // A list and its guide can have 100 MB. Opening the app refreshes on any network.
        .setRequiredNetworkType(NetworkType.UNMETERED)
        .setRequiresBatteryNotLow(true)
        .build()
    val request = PeriodicWorkRequestBuilder<RefreshWorker>(interval, TimeUnit.HOURS)
        .setConstraints(constraints)
        .build()
    work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
}

/** Schedules again whenever the setting changes. Without a playlist there is no job. Does not return. */
suspend fun followSettings(settings: SettingsStore, hasPlaylists: Flow<Boolean>, work: WorkManager) {
    // The job that is already scheduled stays while the settings cannot be read.
    val chosen = settings.settings.map { it.refreshEvery }.retryUnreadable()
    combine(chosen, hasPlaylists) { every, isNeeded -> if (isNeeded) every else RefreshEvery.MANUAL }
        .distinctUntilChanged()
        .collect { scheduleRefresh(work, it) }
}
