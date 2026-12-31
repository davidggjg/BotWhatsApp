package com.botwhatsapp.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.data.CommandStore
import com.botwhatsapp.app.data.CookieJar
import com.botwhatsapp.app.data.MessageArchive
import com.botwhatsapp.app.data.ModuleStore
import com.botwhatsapp.app.data.ReminderStore
import com.botwhatsapp.app.data.Settings
import com.botwhatsapp.app.data.StarterCommands
import com.botwhatsapp.app.core.LogStore
import com.botwhatsapp.app.engine.ReminderScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BotApp : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        commands = CommandStore(this)
        reminders = ReminderStore(this)
        modules = ModuleStore(this)
        archive = MessageArchive(this)
        cookies = CookieJar(this)
        createChannels()
        BotBridge.attach(this)
        seedStarterCommands()
        // Alarms are lost on reboot and on a force-stop, so re-arm on every start.
        reminders.prune()
        ReminderScheduler.rescheduleAll(this)
    }

    /** Creates the ready-made commands, adding only ones not already present. */
    private fun seedStarterCommands() {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            if (settings.starterCommandsVersion.first() >= StarterCommands.VERSION) return@launch
            // Commands that grew new behaviour are updated in place, but only
            // while they still look exactly as they were shipped.
            commands.commands.value.forEach { command ->
                StarterCommands.replacements(command)?.let {
                    commands.upsert(it)
                    // Said out loud: an upgrade that quietly does nothing is
                    // indistinguishable from one that quietly worked.
                    LogStore.info("upgraded the '${it.name}' command")
                }
            }
            val existing = commands.commands.value.map { it.trigger.trim() }.toSet()
            StarterCommands.all()
                .filter { it.trigger.trim() !in existing }
                .forEach { commands.upsert(it) }
            settings.setStarterCommandsVersion(StarterCommands.VERSION)
        }
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SERVICE,
                getString(R.string.channel_service_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.channel_service_desc)
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS,
                getString(R.string.channel_alerts_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = getString(R.string.channel_alerts_desc) },
        )
    }

    companion object {
        const val CHANNEL_SERVICE = "bot_service"
        const val CHANNEL_ALERTS = "bot_alerts"

        lateinit var instance: BotApp
            private set
        lateinit var settings: Settings
            private set
        lateinit var commands: CommandStore
            private set
        lateinit var reminders: ReminderStore
            private set
        lateinit var modules: ModuleStore
            private set
        lateinit var archive: MessageArchive
            private set
        lateinit var cookies: CookieJar
            private set
    }
}
