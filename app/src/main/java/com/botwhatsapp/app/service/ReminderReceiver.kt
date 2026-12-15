package com.botwhatsapp.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.LogStore
import com.botwhatsapp.app.engine.ReminderScheduler

/**
 * Wakes on a reminder's alarm. The notification goes out here, immediately;
 * sending the WhatsApp copy needs the connection, so that is handed to
 * [BotService], which can take as long as it needs.
 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        val id = intent.getLongExtra(EXTRA_ID, 0)
        val reminder = BotApp.reminders.byId(id) ?: run {
            LogStore.warn("reminder $id fired but is no longer stored")
            return
        }
        LogStore.info("reminder $id fired")
        ReminderScheduler.postNotification(context, reminder)
        BotApp.reminders.markFired(id)
        BotService.deliverReminder(context, id)
    }

    companion object {
        const val ACTION_FIRE = "com.botwhatsapp.app.REMINDER_FIRE"
        const val EXTRA_ID = "reminder_id"
    }
}
