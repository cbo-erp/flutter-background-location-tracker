package com.icapps.background_location_tracker.managed

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.icapps.background_location_tracker.utils.Logger
import java.util.concurrent.TimeUnit

internal class CutoffWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val action = inputData.getString(KEY_CUTOFF_ACTION) ?: return Result.success()
        val db = TrackingDatabase.getInstance(applicationContext)
        val session = db.getSession()
        if (session == null || !session.isActive) {
            return Result.success()
        }

        when (action) {
            ACTION_PRE_FLUSH -> {
                Logger.debug(TAG, "Executing pre-cutoff flush")
                preFlushHandler?.invoke(applicationContext)
                    ?: LocationSyncEngine(applicationContext).drain(PRE_FLUSH_TIMEOUT_MS)
            }

            ACTION_HARD_STOP -> {
                Logger.debug(TAG, "Executing hard cutoff capture stop")
                hardStopHandler?.invoke(applicationContext)
                    ?: ManagedTrackingController.stopCaptureOnly(applicationContext, "SHIFT_CUTOFF")
            }
        }
        return Result.success()
    }

    companion object {
        private const val TAG = "CutoffWorker"
        const val PRE_FLUSH_WORK_NAME = "blt_cutoff_pre_flush"
        const val HARD_STOP_WORK_NAME = "blt_cutoff_hard_stop"

        const val KEY_CUTOFF_ACTION = "cutoff_action"
        const val ACTION_PRE_FLUSH = "PRE_FLUSH"
        const val ACTION_HARD_STOP = "HARD_STOP"
        private const val PRE_FLUSH_TIMEOUT_MS = 10_000L

        @Volatile
        internal var preFlushHandler: (suspend (Context) -> Unit)? = null

        @Volatile
        internal var hardStopHandler: ((Context) -> Unit)? = null

        fun schedule(
            context: Context,
            punchDateYmd: String,
            timezoneId: String,
            nowMs: Long = System.currentTimeMillis()
        ) {
            val appCtx = context.applicationContext
            val preCutoffDelay = ShiftTimeUtil.millisUntilPreCutoff(nowMs, punchDateYmd, timezoneId)
            val hardCutoffDelay = ShiftTimeUtil.millisUntilHardCutoff(nowMs, punchDateYmd, timezoneId)

            runCatching {
                val wm = WorkManager.getInstance(appCtx)
                if (preCutoffDelay != null && preCutoffDelay > 0L) {
                    val preRequest = OneTimeWorkRequestBuilder<CutoffWorker>()
                        .setInitialDelay(preCutoffDelay, TimeUnit.MILLISECONDS)
                        .setInputData(Data.Builder().putString(KEY_CUTOFF_ACTION, ACTION_PRE_FLUSH).build())
                        .build()
                    wm.enqueueUniqueWork(PRE_FLUSH_WORK_NAME, ExistingWorkPolicy.REPLACE, preRequest)
                } else {
                    wm.cancelUniqueWork(PRE_FLUSH_WORK_NAME)
                }

                val hardRequest = OneTimeWorkRequestBuilder<CutoffWorker>()
                    .setInitialDelay(hardCutoffDelay, TimeUnit.MILLISECONDS)
                    .setInputData(Data.Builder().putString(KEY_CUTOFF_ACTION, ACTION_HARD_STOP).build())
                    .build()
                wm.enqueueUniqueWork(HARD_STOP_WORK_NAME, ExistingWorkPolicy.REPLACE, hardRequest)
            }.onFailure { err ->
                Logger.warning(TAG, "Unable to schedule CutoffWorker: ${err.message}")
            }
        }

        fun cancel(context: Context) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                wm.cancelUniqueWork(PRE_FLUSH_WORK_NAME)
                wm.cancelUniqueWork(HARD_STOP_WORK_NAME)
            }.onFailure { err ->
                Logger.warning(TAG, "Unable to cancel CutoffWorker: ${err.message}")
            }
        }
    }
}
