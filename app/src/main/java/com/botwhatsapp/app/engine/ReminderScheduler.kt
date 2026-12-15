package com.botwhatsapp.app.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.R
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.LogStore
import com.botwhatsapp.app.data.Reminder
import com.botwhatsapp.app.service.ReminderReceiver
import com.botwhatsapp.app.ui.MainActivity
import kotlinx.coroutines.delay

/**
 * Sets and delivers reminders.
 *
 * A reminder is delivered twice over: as a phone notification, which always
 * works, and as a message in the user's own WhatsApp chat, which is where they
 * will look for it later. It is never sent back into the conversation it was
 * set from — the other person has no part in it.
 */
object ReminderScheduler {

    fun schedule(context: Context, reminder: Reminder) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = PendingIntent.getBroadcast(
            context,
            reminder.id.toInt(),
            Intent(context, ReminderReceiver::class.java)
                .setAction(ReminderReceiver.ACTION_FIRE)
                .putExtra(ReminderReceiver.EXTRA_ID, reminder.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        runCatching {
            if (exact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.dueAt, intent)
            } else {
                // Without the exact-alarm permission Android may hold it back a
                // few minutes in Doze; better late than not at all.
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.dueAt, intent)
            }
        }.onFailure { LogStore.error("could not set reminder: ${it.message}") }
    }

    fun cancel(context: Context, id: Long) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = PendingIntent.getBroadcast(
            context,
            id.toInt(),
            Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.ACTION_FIRE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )
        if (intent != null) manager.cancel(intent)
    }

    /**
     * Re-arms every pending reminder. Alarms do not survive a reboot, so this
     * runs on boot and whenever the app starts.
     */
    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        BotApp.reminders.pending.value.forEach { reminder ->
            if (reminder.dueAt > now) {
                schedule(context, reminder)
            } else {
                // Missed while the phone was off — deliver it now.
                schedule(context, reminder.copy(dueAt = now + 5_000))
            }
        }
    }

    /**
     * Posts the notification. Safe to call from a broadcast receiver. A message
     * scheduled into someone else's chat is not announced on the phone: it is
     * something the user arranged to send, not something to be reminded of.
     */
    fun postNotification(context: Context, reminder: Reminder) {
        if (reminder.deliverTo.isNotBlank()) return
        val open = PendingIntent.getActivity(
            context,
            reminder.id.toInt(),
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val body = buildString {
            append(reminder.text.ifBlank { "תזכורת" })
            if (reminder.link.isNotBlank()) append("\n${reminder.link}")
            if (reminder.sourceName.isNotBlank()) append("\n— מהשיחה עם ${reminder.sourceName}")
        }
        runCatching {
            NotificationManagerCompat.from(context).notify(
                NOTIFICATION_BASE + reminder.id.toInt(),
                NotificationCompat.Builder(context, BotApp.CHANNEL_ALERTS)
                    .setContentTitle(context.getString(R.string.reminder_title))
                    .setContentText(body.lineSequence().first())
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build(),
            )
        }
    }

    /**
     * Sends it where it belongs: the chat it was scheduled into, or the user's
     * own chat for a plain reminder. Waits a little for the connection, since
     * the alarm may well have woken the phone up.
     */
    suspend fun sendToSelfChat(reminder: Reminder) {
        if (reminder.deliverTo.isNotBlank()) {
            if (!awaitConnection()) {
                LogStore.warn("scheduled message ${reminder.id}: not connected, not sent")
                return
            }
            BotBridge.sendText(reminder.deliverTo, reminder.text)
                .onFailure { LogStore.error("scheduled message ${reminder.id}: ${it.message}") }
                .onSuccess { LogStore.info("scheduled message ${reminder.id} sent") }
            return
        }
        val chat = awaitSelfChat() ?: run {
            LogStore.warn("reminder ${reminder.id}: not connected, notification only")
            return
        }
        val text = buildString {
            append("⏰ *תזכורת*")
            if (reminder.text.isNotBlank()) append("\n${reminder.text}")
            if (reminder.link.isNotBlank()) append("\n${reminder.link}")
            if (reminder.sourceName.isNotBlank()) append("\n\n_מהשיחה עם ${reminder.sourceName}_")
        }
        BotBridge.sendText(chat, text)
            .onFailure { LogStore.error("reminder ${reminder.id}: send failed — ${it.message}") }
    }

    private suspend fun awaitSelfChat(): String? {
        repeat(30) {
            if (BotBridge.isConnected()) {
                val jid = BotBridge.selfChatJid()
                if (jid.isNotBlank()) return jid
            }
            delay(2_000)
        }
        return null
    }

    private suspend fun awaitConnection(): Boolean {
        repeat(30) {
            if (BotBridge.isConnected()) return true
            delay(2_000)
        }
        return false
    }

    private const val NOTIFICATION_BASE = 2000
}
