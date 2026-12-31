package com.solis.sns

import android.app.Application
import com.solis.sns.domain.simulation.SimulationWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

open class SolisApplication : Application() {

    @Volatile
    private var _container: SolisAppContainer? = null

    val container: SolisAppContainer
        get() = _container ?: synchronized(this) {
            _container ?: SolisAppContainer(applicationContext).also { _container = it }
        }

    fun containerOrNull(): SolisAppContainer? = runCatching { container }.getOrNull()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val c = container
        c.notificationHelper.ensureChannels()
        appScope.launch {
            c.selfImprovementEngine.ensureInitialWeights()
            val settings = c.preferences.current()
            if (settings.onboardingCompleted) {
                SimulationWorker.schedule(applicationContext, settings)
            }
        }
    }
}
