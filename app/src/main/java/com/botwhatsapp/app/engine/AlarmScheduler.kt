package com.botwhatsapp.app.engine

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import java.util.Calendar
import java.util.regex.Pattern

/**
 * Turns a free-text instruction into a device alarm, e.g.
 * "7:30", "מחר ב 6:15", "בעוד 20 דקות".
 */
class AlarmScheduler(private val context: Context) {

    fun schedule(text: String): String {
        relativeMinutes(text)?.let { minutes ->
            val target = Calendar.getInstance().apply { add(Calendar.MINUTE, minutes) }
            return fire(target.get(Calendar.HOUR_OF_DAY), target.get(Calendar.MINUTE), text)
        }

        val clock = CLOCK.matcher(text)
        if (clock.find()) {
            // Either "7:30" (groups 1+2) or a bare "ב7" (group 3).
            val hour = (clock.group(1) ?: clock.group(3))?.toIntOrNull()
            val minute = clock.group(2)?.toIntOrNull() ?: 0
            if (hour != null && hour in 0..23 && minute in 0..59) return fire(hour, minute, text)
        }
        throw IllegalStateException("could not find a time in: \"$text\"")
    }

    private fun relativeMinutes(text: String): Int? {
        val m = RELATIVE.matcher(text)
        if (!m.find()) return null
        val amount = m.group(1)?.toIntOrNull() ?: return null
        val unit = m.group(2) ?: return null
        return if (unit.startsWith("ש") || unit.startsWith("h")) amount * 60 else amount
    }

    private fun fire(hour: Int, minute: Int, label: String): String {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            throw IllegalStateException("no clock app available to set the alarm")
        }
        context.startActivity(intent)
        return "⏰ נקבעה התראה ל-%02d:%02d".format(hour, minute)
    }

    private companion object {
        val CLOCK: Pattern = Pattern.compile("(\\d{1,2})[:.](\\d{2})|\\bב[- ]?(\\d{1,2})\\b")
        val RELATIVE: Pattern = Pattern.compile("(\\d{1,3})\\s*(דקות|דקה|שעות|שעה|min|minutes|hours|hour)")
    }
}
