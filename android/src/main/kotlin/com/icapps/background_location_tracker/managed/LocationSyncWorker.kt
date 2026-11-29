package com.icapps.background_location_tracker.managed

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.icapps.background_location_tracker.utils.Logger
import java.util.concurrent.TimeUnit
import kotlin.random.Random

internal class LocationSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val engine = LocationSyncEngine(applicationContext)
        val outcome = engine.drain()
        return if (outcome.shouldRetry) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    companion object {
        private const val TAG = "LocationSyncWorker"
        const val UNIQUE_WORK_NAME = "blt_managed_location_sync"
        private const val MAX_JITTER_SECONDS = 30L

        @Volatile
        internal var intervalChangedCallback: ((Context, Long) -> Unit)? = null

        @Volatile
        internal var stopCaptureCallback: ((Context, String) -> Unit)? = null

        fun enqueue(context: Context, immediate: Boolean = false) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val builder = OneTimeWorkRequestBuilder<LocationSyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)

            if (!immediate) {
                val jitterSec = Random.nextLong(0L, MAX_JITTER_SECONDS + 1L)
                if (jitterSec > 0L) {
                    builder.setInitialDelay(jitterSec, TimeUnit.SECONDS)
                }
            }

            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    builder.build()
                )
            }.onFailure { err ->
                Logger.warning(TAG, "Unable to enqueue LocationSyncWorker: ${err.message}")
            }
        }

        fun cancel(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
            }.onFailure { err ->
                Logger.warning(TAG, "Unable to cancel LocationSyncWorker: ${err.message}")
            }
        }
    }
}
