package com.solis.sns.domain.simulation

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.solis.sns.SolisApplication
import com.solis.sns.data.local.prefs.ActivityPace
import com.solis.sns.data.local.prefs.SolisSettings
import java.util.concurrent.TimeUnit

/**
 * Periodic WorkManager worker running autonomous AI simulation cycles in the background.
 * Defaults to UNMETERED (Wi-Fi) + BatteryNotLow; configurable to allow mobile data in Settings.
 */
class SimulationWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? SolisApplication ?: return Result.success()
        val container = app.containerOrNull() ?: return Result.success()
        return runCatching {
            container.simulationEngine.runCycle(manualTrigger = false)
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "solis_autonomous_simulation"

        fun schedule(context: Context, settings: SolisSettings) {
            val wm = WorkManager.getInstance(context)
            if (settings.globalSimulationPaused) {
                wm.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }

            val intervalMinutes = when (settings.activityPace) {
                ActivityPace.RELAXED -> 60L
                ActivityPace.NORMAL -> 30L
                ActivityPace.LIVELY -> 15L
            }

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(
                    if (settings.allowBackgroundOnMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED,
                )
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<SimulationWorker>(intervalMinutes, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            wm.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }
    }
}
