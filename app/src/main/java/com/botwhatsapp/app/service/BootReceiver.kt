package com.botwhatsapp.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.LogStore
import com.botwhatsapp.app.engine.ReminderScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Restarts the bot after a reboot or an app update. */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                ReminderScheduler.rescheduleAll(context)
                if (BotApp.settings.autoStartOnBoot.first() && BotApp.settings.botEnabled.first()) {
                    LogStore.info("auto-starting after ${intent.action}")
                    BotService.start(context)
                    Watchdog.schedule(context)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
