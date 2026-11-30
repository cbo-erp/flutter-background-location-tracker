package com.icapps.background_location_tracker.delivery

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.icapps.background_location_tracker.flutter.DeliveryResult
import com.icapps.background_location_tracker.flutter.FlutterBackgroundManager
import com.icapps.background_location_tracker.utils.Logger
import java.util.concurrent.TimeUnit

internal class DeliveryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = storeFactory(applicationContext)
        store.pruneExpired(clockMs() - PendingDeliveryStore.TTL_MS)

        val rows = store.getOldest(BATCH_SIZE)
        if (rows.isEmpty()) return Result.success()

        var ackedCount = 0
        var nackedCount = 0

        for (row in rows) {
            when (deliverHandler(applicationContext, row)) {
                DeliveryResult.ACKED -> {
                    store.ack(row.id, clockMs())
                    ackedCount++
                }
                DeliveryResult.NACKED -> {
                    store.nack(row.id)
                    nackedCount++
                }
                DeliveryResult.ENGINE_UNAVAILABLE -> {
                    Logger.warning(TAG, "Background engine unavailable; retrying delivery batch without NACK")
                    return Result.retry()
                }
            }
        }

        if (store.count() > 0) {
            // Add a short delay if any row was NACKed to avoid JobScheduler quota exhaustion.
            enqueue(applicationContext, immediate = (nackedCount == 0), replaceExisting = true)
        }
        return Result.success()
    }

    companion object {
        private const val TAG = "DeliveryWorker"
        const val UNIQUE_WORK_NAME = "blt_delivery_work"
        const val BATCH_SIZE = 50
        private const val NACK_DELAY_MS = 500L
        private const val DEBOUNCE_DELAY_MS = 250L

        @Volatile
        internal var clockMs: () -> Long = { System.currentTimeMillis() }

        @Volatile
        internal var storeFactory: (Context) -> PendingDeliveryStore = { ctx ->
            PendingDeliveryStore.getInstance(ctx)
        }

        @Volatile
        internal var deliverHandler: suspend (Context, PendingDelivery) -> DeliveryResult = { ctx, row ->
            FlutterBackgroundManager.sendLocationToChannel(ctx, row)
        }

        internal fun resetTestHooks() {
            clockMs = { System.currentTimeMillis() }
            storeFactory = { ctx -> PendingDeliveryStore.getInstance(ctx) }
            deliverHandler = { ctx, row -> FlutterBackgroundManager.sendLocationToChannel(ctx, row) }
        }

        fun enqueue(
            context: Context,
            immediate: Boolean = true,
            replaceExisting: Boolean = false
        ) {
            runCatching {
                val builder = OneTimeWorkRequestBuilder<DeliveryWorker>()
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                if (!immediate) {
                    builder.setInitialDelay(NACK_DELAY_MS, TimeUnit.MILLISECONDS)
                } else if (!replaceExisting) {
                    builder.setInitialDelay(DEBOUNCE_DELAY_MS, TimeUnit.MILLISECONDS)
                }
                val policy = if (replaceExisting) {
                    ExistingWorkPolicy.REPLACE
                } else {
                    ExistingWorkPolicy.KEEP
                }
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(UNIQUE_WORK_NAME, policy, builder.build())
            }.onFailure { err ->
                Logger.warning(TAG, "Unable to enqueue DeliveryWorker: ${err.message}")
            }
        }

        fun cancel(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(UNIQUE_WORK_NAME)
            }.onFailure { err ->
                Logger.warning(TAG, "Unable to cancel DeliveryWorker: ${err.message}")
            }
        }
    }
}
