package com.botwhatsapp.app.modules

import com.botwhatsapp.app.core.IncomingMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Answers someone who writes to you, once, and then stays quiet.
 *
 * Deliberately narrow: private chats only, never a group, never your own
 * messages, and at most one reply per person per cooldown. Those limits are
 * what stop it becoming a nuisance or a loop between two bots.
 */
class AutoReplyModule : BotModule {

    override val id = "autoreply"

    override val title = "מענה אוטומטי"

    override val description =
        "כשמישהו פותח איתך שיחה בפרטי, הבוט עונה לו פעם אחת. לא בקבוצות, ולא שוב " +
            "לאותו אדם עד שעובר הזמן שהגדרת."

    override val enabledByDefault = false

    override val settings = listOf(
        ModuleSetting.Text(
            key = KEY_TEXT,
            label = "ההודעה שתישלח",
            help = "אפשר {name} לשם ששלח, ו-{time} לשעה.",
            default = "היי {name}, קיבלתי את ההודעה ואחזור אליך 🙂",
            multiline = true,
        ),
        ModuleSetting.Number(
            key = KEY_COOLDOWN_HOURS,
            label = "שעות עד מענה נוסף לאותו אדם",
            help = "כדי שלא יקבל תשובה אוטומטית על כל הודעה.",
            default = 12,
        ),
        ModuleSetting.Toggle(
            key = KEY_ONLY_ALLOWLIST,
            label = "רק למספרים שברשימת המורשים",
            help = "כבוי: עונה לכל מי שכותב בפרטי.",
            default = false,
        ),
        ModuleSetting.Toggle(
            key = KEY_SKIP_MEDIA,
            label = "לא לענות על הודעות מדיה",
            default = false,
        ),
    )

    override suspend fun onMessage(message: IncomingMessage, context: ModuleContext): Boolean {
        if (message.fromMe || message.isGroup || message.isSelfChat) return false
        if (!context.settings.botEnabled.first()) return false
        if (message.body.isBlank() && !message.hasMedia) return false
        if (message.hasMedia && context.store.flag(KEY_SKIP_MEDIA, false).first()) return false

        if (context.store.flag(KEY_ONLY_ALLOWLIST, false).first()) {
            val allowed = context.settings.allowlist.first()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (allowed.none { message.senderUser.endsWith(it) }) return false
        }

        val template = context.store.text(KEY_TEXT, "").first()
        if (template.isBlank()) return false
        // Never answer our own text coming back, which is how two bots would
        // talk to each other forever.
        if (message.body.trim() == template.trim()) return false

        val cooldownHours = context.store.number(KEY_COOLDOWN_HOURS, 12).first().coerceAtLeast(0)
        val stateKey = "last.${message.senderUser}"
        val last = context.store.readLong(stateKey)
        val now = System.currentTimeMillis()
        if (last != 0L && now - last < cooldownHours * 3_600_000L) return false

        context.store.writeLong(stateKey, now)
        delay(context.settings.replyDelayMs.first().toLong())
        context.reply(message, expand(template, message))
        context.info("replied to ${message.senderUser}")
        return true
    }

    private fun expand(template: String, message: IncomingMessage): String {
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date())
        return template
            .replace("{name}", message.pushName.ifBlank { "" })
            .replace("{time}", time)
            .replace("  ", " ")
            .trim()
    }

    private companion object {
        const val KEY_TEXT = "text"
        const val KEY_COOLDOWN_HOURS = "cooldown_hours"
        const val KEY_ONLY_ALLOWLIST = "only_allowlist"
        const val KEY_SKIP_MEDIA = "skip_media"
    }
}
