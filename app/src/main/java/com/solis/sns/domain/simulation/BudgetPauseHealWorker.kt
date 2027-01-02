package com.solis.sns.domain.simulation

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.solis.sns.SolisApplication
import java.util.concurrent.TimeUnit

/**
 * Periodic self-heal for stale budget pauses: every 30 minutes, unlock any
 * provider that is budget-paused while its settled usage is still below
 * 100% of its configured limits. No network is needed (on-device records
 * only), so this runs regardless of connectivity or simulation settings.
 */
class BudgetPauseHealWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? SolisApplication ?: return Result.success()
        val container = app.containerOrNull() ?: return Result.success()
        return runCatching {
            container.quotaManager.healStaleBudgetPauses()
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "solis_budget_pause_heal"
        const val INTERVAL_MINUTES = 30L

        fun schedule(context: Context) {
            // WorkManager may be uninitialized in unit tests / custom-init
            // setups; the screen-open and reserve-time heals still apply.
            runCatching {
                val request = PeriodicWorkRequestBuilder<BudgetPauseHealWorker>(
                    INTERVAL_MINUTES,
                    TimeUnit.MINUTES,
                ).build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
            }
        }
    }
}
