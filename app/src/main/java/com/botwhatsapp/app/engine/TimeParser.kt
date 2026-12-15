package com.botwhatsapp.app.engine

import java.util.Calendar

/**
 * Reads a time out of everyday Hebrew: "בעוד 20 דקות", "מחר ב-9",
 * "ביום ראשון בערב", "21:30".
 *
 * Returns the absolute moment, a label to show the user, and the text with the
 * time words taken out — what is left is the reminder itself.
 *
 * Note on the patterns: Java's \b is defined over ASCII word characters, so it
 * does not sit between a space and a Hebrew letter. Every pattern here is
 * anchored on whitespace or string edges instead.
 */
object TimeParser {

    data class Parsed(val atMillis: Long, val label: String, val remainder: String)

    fun parse(text: String, now: Calendar = Calendar.getInstance()): Parsed? {
        var rest = " $text "
        val target = now.clone() as Calendar
        target.set(Calendar.SECOND, 0)
        target.set(Calendar.MILLISECOND, 0)

        // "בעוד X" is absolute on its own — no day or clock needed.
        RELATIVE.find(rest)?.let { m ->
            val minutes = relativeMinutes(m) ?: return@let
            target.add(Calendar.MINUTE, minutes)
            rest = rest.removeRange(m.range)
            return Parsed(target.timeInMillis, describe(target, now), clean(rest))
        }

        var dayFound = false
        var timeFound = false

        DAY_WORDS.forEach { (pattern, offset) ->
            if (!dayFound) {
                pattern.find(rest)?.let { m ->
                    target.add(Calendar.DAY_OF_YEAR, offset)
                    rest = rest.removeRange(m.range)
                    dayFound = true
                }
            }
        }

        if (!dayFound) {
            WEEKDAY.find(rest)?.let { m ->
                val wanted = WEEKDAY_NAMES[m.groupValues[1]]
                if (wanted != null) {
                    var delta = (wanted - target.get(Calendar.DAY_OF_WEEK) + 7) % 7
                    if (delta == 0) delta = 7
                    target.add(Calendar.DAY_OF_YEAR, delta)
                    rest = rest.removeRange(m.range)
                    dayFound = true
                }
            }
        }

        // A part of the day gives a default hour, which an explicit clock overrides.
        var partHour: Int? = null
        PART_OF_DAY.forEach { (pattern, hour) ->
            if (partHour == null) {
                pattern.find(rest)?.let { m ->
                    partHour = hour
                    rest = rest.removeRange(m.range)
                }
            }
        }

        CLOCK.find(rest)?.let { m ->
            val written = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull()
            val minute = m.groupValues[2].toIntOrNull() ?: 0
            if (written != null && written in 0..23 && minute in 0..59) {
                // "בערב" plus "8" means 20:00, not 08:00.
                val part = partHour
                val hour = if (part != null && part >= 12 && written < 12) written + 12 else written
                target.set(Calendar.HOUR_OF_DAY, hour)
                target.set(Calendar.MINUTE, minute)
                rest = rest.removeRange(m.range)
                timeFound = true
            }
        }

        if (!timeFound) {
            val part = partHour
            when {
                part != null -> {
                    target.set(Calendar.HOUR_OF_DAY, part)
                    target.set(Calendar.MINUTE, 0)
                    timeFound = true
                }

                dayFound -> {
                    // "מחר" with no hour means the morning.
                    target.set(Calendar.HOUR_OF_DAY, DEFAULT_HOUR)
                    target.set(Calendar.MINUTE, 0)
                    timeFound = true
                }
            }
        }

        if (!timeFound) return null
        // A time that has already passed today means the same time tomorrow.
        if (!dayFound && target.timeInMillis <= now.timeInMillis) {
            target.add(Calendar.DAY_OF_YEAR, 1)
        }
        return Parsed(target.timeInMillis, describe(target, now), clean(rest))
    }

    /** A short Hebrew description of when [target] falls, relative to [now]. */
    fun describe(target: Calendar, now: Calendar = Calendar.getInstance()): String {
        val time = "%02d:%02d".format(target.get(Calendar.HOUR_OF_DAY), target.get(Calendar.MINUTE))
        val days = dayDifference(now, target)
        return when (days) {
            0L -> "היום ב-$time"
            1L -> "מחר ב-$time"
            2L -> "מחרתיים ב-$time"
            in 3L..6L -> "ביום ${HEBREW_DAYS[target.get(Calendar.DAY_OF_WEEK) - 1]} ב-$time"
            else -> "%02d/%02d ב-%s".format(
                target.get(Calendar.DAY_OF_MONTH),
                target.get(Calendar.MONTH) + 1,
                time,
            )
        }
    }

    fun describe(atMillis: Long): String = describe(
        Calendar.getInstance().apply { timeInMillis = atMillis },
    )

    private fun dayDifference(from: Calendar, to: Calendar): Long {
        fun midnight(c: Calendar) = (c.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return (midnight(to) - midnight(from)) / 86_400_000L
    }

    private fun relativeMinutes(m: MatchResult): Int? {
        val amountText = m.groupValues[1].trim()
        val unit = m.groupValues[2]
        val amount = when {
            amountText.toIntOrNull() != null -> amountText.toInt()
            amountText.isEmpty() -> 1
            amountText in setOf("שתי", "שני", "שניים", "שתיים") -> 2
            amountText == "חצי" -> return if (unit.startsWith("ש")) 30 else null
            else -> 1
        }
        return when {
            unit.startsWith("שעתיים") -> 120
            unit.startsWith("שעה") || unit.startsWith("שעות") -> amount * 60
            unit.startsWith("יומיים") -> 2 * 24 * 60
            unit.startsWith("יום") || unit.startsWith("ימים") -> amount * 24 * 60
            unit.startsWith("שבועיים") -> 14 * 24 * 60
            unit.startsWith("שבוע") -> amount * 7 * 24 * 60
            else -> amount // דקה / דקות
        }
    }

    private fun clean(text: String): String = text
        .replace(FILLER, " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('-', '–', ',', ':')
        .trim()

    private const val DEFAULT_HOUR = 9

    private val HEBREW_DAYS = listOf("ראשון", "שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת")

    private val RELATIVE = Regex(
        "בעוד\\s*(\\d{1,4}|שתי|שני|שניים|שתיים|חצי)?\\s*" +
            "(שעתיים|שעות|שעה|דקות|דקה|יומיים|ימים|יום|שבועיים|שבוע)",
    )

    private val DAY_WORDS = listOf(
        Regex("מחרתיים") to 2,
        Regex("מחר") to 1,
        Regex("היום") to 0,
    )

    private val WEEKDAY = Regex("(?:ביום|יום)\\s+(ראשון|שני|שלישי|רביעי|חמישי|שישי)|(?:ב)?(שבת)")

    private val WEEKDAY_NAMES = mapOf(
        "ראשון" to Calendar.SUNDAY,
        "שני" to Calendar.MONDAY,
        "שלישי" to Calendar.TUESDAY,
        "רביעי" to Calendar.WEDNESDAY,
        "חמישי" to Calendar.THURSDAY,
        "שישי" to Calendar.FRIDAY,
        "שבת" to Calendar.SATURDAY,
    )

    private val PART_OF_DAY = listOf(
        Regex("בבוקר") to 9,
        Regex("בצהריים|בצהרים") to 13,
        Regex("אחה\"צ|אחרי הצהריים|אחרי הצהרים") to 16,
        Regex("בערב") to 20,
        Regex("בלילה") to 22,
    )

    /** "7:30", "7.30" or a bare hour written as "ב-7" / "ב 7". */
    private val CLOCK = Regex("(\\d{1,2})[:.](\\d{2})|(?:^|\\s)ב[-־ ]?(\\d{1,2})(?![\\d:.])")

    /** Words left over from a time phrase that add nothing to the reminder. */
    private val FILLER = Regex("(?:^|\\s)(?:ב|את|זה|לי|על|ש|בשעה|שעה)(?=\\s|$)")
}
