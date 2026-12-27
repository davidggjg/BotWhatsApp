package com.botwhatsapp.app.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.R
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.ConnState
import com.botwhatsapp.app.core.LogStore
import com.botwhatsapp.app.engine.ReminderScheduler
import com.botwhatsapp.app.modules.ModuleRegistry
import com.botwhatsapp.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Holds the WhatsApp connection for as long as the app is installed and the
 * user has not stopped the bot.
 *
 * Declared as a `specialUse` foreground service: `dataSync` would be capped at
 * 6 hours per day on Android 15+, which would drop the connection daily.
 */
class BotService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var registry: ModuleRegistry
    private var wakeLock: PowerManager.WakeLock? = null
    private val started = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        registry = ModuleRegistry(this)
        scope.launch { registry.start() }
        // API 34+ requires the foreground-service type at start time.
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification("מתחבר…"), fgsType)
        acquireWakeLock()
        observeState()
        observeMessages()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch {
                    BotApp.settings.setBotEnabled(false)
                    BotBridge.stop()
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            ACTION_RECONNECT -> scope.launch { restartBridge() }

            ACTION_DELIVER_REMINDER -> {
                val id = intent.getLongExtra(EXTRA_REMINDER_ID, 0)
                BotApp.reminders.byId(id)?.let { reminder ->
                    scope.launch { ReminderScheduler.sendToSelfChat(reminder) }
                }
            }
        }

        if (started.compareAndSet(false, true)) {
            scope.launch { startBridge() }
            Watchdog.schedule(this)
        }
        // START_STICKY: if Android kills us for memory, come back.
        return START_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The user swiped the app away; the bot should keep running.
        super.onTaskRemoved(rootIntent)
    }

    // -----------------------------------------------------------------

    private suspend fun startBridge() {
        BotBridge.start().onFailure {
            notify("שגיאת חיבור: ${it.message}")
        }
    }

    private suspend fun restartBridge() {
        LogStore.info("manual reconnect requested")
        BotBridge.stop()
        delay(1000)
        startBridge()
    }

    private fun observeState() {
        scope.launch {
            BotBridge.state.collect { state ->
                val detail = BotBridge.stateDetail.value
                notify(
                    when (state) {
                        ConnState.CONNECTED -> "מחובר · ${BotBridge.ownJid.value.substringBefore('@')}"
                        ConnState.CONNECTING -> "מתחבר…"
                        ConnState.PAIRING -> "ממתין לסריקת ברקוד"
                        ConnState.DISCONNECTED -> "מנותק — מנסה שוב"
                        ConnState.LOGGED_OUT -> "המכשיר הוסר מוואטסאפ — צריך לסרוק מחדש"
                        ConnState.ERROR -> "שגיאה: $detail"
                        ConnState.STOPPED -> "מופסק"
                    },
                )
                if (state == ConnState.CONNECTED) {
                    // WhatsApp wants a presence update once per connection; it
                    // decides from this whether to show the user as online.
                    BotBridge.setAvailability(BotApp.settings.appearOnline.first())
                }
                if (state == ConnState.LOGGED_OUT) {
                    alert("נדרש חיבור מחדש", "המכשיר הוסר מרשימת המכשירים המקושרים. פתח את האפליקציה וסרוק ברקוד.")
                }
            }
        }
    }

    private fun observeMessages() {
        scope.launch {
            BotBridge.messages.collect { message ->
                runCatching { registry.dispatch(message) }
                    .onFailure { LogStore.error("dispatch error: ${it.message}") }
            }
        }
        scope.launch {
            BotBridge.calls.collect { call ->
                runCatching { registry.dispatchCall(call) }
                    .onFailure { LogStore.error("call dispatch error: ${it.message}") }
            }
        }
    }

    // -----------------------------------------------------------------

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, BotService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, BotApp.CHANNEL_SERVICE)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "עצור", stop)
            .build()
    }

    private fun notify(text: String) {
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    private fun alert(title: String, body: String) {
        runCatching {
            NotificationManagerCompat.from(this).notify(
                ALERT_ID,
                NotificationCompat.Builder(this, BotApp.CHANNEL_ALERTS)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BotWhatsApp::connection").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val ALERT_ID = 1002
        const val ACTION_STOP = "com.botwhatsapp.app.STOP"
        const val ACTION_RECONNECT = "com.botwhatsapp.app.RECONNECT"
        const val ACTION_DELIVER_REMINDER = "com.botwhatsapp.app.DELIVER_REMINDER"
        const val EXTRA_REMINDER_ID = "reminder_id"

        fun start(context: Context) {
            val intent = Intent(context, BotService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun reconnect(context: Context) {
            context.startForegroundService(
                Intent(context, BotService::class.java).setAction(ACTION_RECONNECT),
            )
        }

        /**
         * Asks the running service to put a fired reminder into the user's own
         * WhatsApp chat. An exact alarm grants a short background-start window,
         * so this is allowed even if the service is not running.
         */
        fun deliverReminder(context: Context, id: Long) {
            runCatching {
                context.startForegroundService(
                    Intent(context, BotService::class.java)
                        .setAction(ACTION_DELIVER_REMINDER)
                        .putExtra(EXTRA_REMINDER_ID, id),
                )
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, BotService::class.java).setAction(ACTION_STOP))
        }

        /** Foreground-service type constant, kept for readability. */
        val fgsType: Int
            get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
    }
}
