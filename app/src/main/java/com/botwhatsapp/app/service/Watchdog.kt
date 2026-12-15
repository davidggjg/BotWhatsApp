package com.botwhatsapp.app.service

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.LogStore
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Safety net: aggressive OEM battery managers (Samsung in particular) can still
 * kill the service. WorkManager survives that, checks every 15 minutes whether
 * the bot should be running, and restarts it if not.
 */
object Watchdog {
    private const val WORK_NAME = "bot_watchdog"

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<WatchdogWorker>(15, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }
}

class WatchdogWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!BotApp.settings.botEnabled.first()) return Result.success()
        if (!BotBridge.isConnected()) {
            LogStore.warn("watchdog: bot is not connected, restarting the service")
            BotService.start(applicationContext)
        }
        return Result.success()
    }
}
