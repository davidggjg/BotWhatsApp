package com.botwhatsapp.app.modules

import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.IncomingMessage
import kotlinx.coroutines.flow.first

/**
 * Keeps a short record of conversations, so the bot can answer questions about
 * what was said — "סכם 100" and anything else that needs more than the one
 * message in front of it.
 *
 * It is on by default because the commands that need it are useless without
 * it, and off is one switch away. What it keeps is deliberately thin: who
 * wrote, when, and the text. Media is not copied, only noted as a word like
 * "תמונה". Nothing leaves the phone except the part a summary is actually
 * asked about, and only when the user asks for one.
 *
 * Three days by default. A summary is for a conversation someone is still
 * having; a month of other people's messages on a phone is a different thing
 * entirely, and not one anybody asked for.
 */
class HistoryModule : BotModule {

    override val id = "history"

    override val title = "היסטוריית שיחות"

    override val description =
        "שומר את ההודעות האחרונות בכל שיחה, כדי ש\"סכם 100\" ידע מה היה. " +
            "טקסט בלבד — מדיה לא נשמרת, רק מצוין שהייתה."

    override val enabledByDefault = true

    override val settings = listOf(
        ModuleSetting.Number(
            key = KEEP_DAYS,
            label = "כמה ימים לשמור",
            help = "הודעות ישנות יותר נמחקות מעצמן.",
            default = 3,
        ),
        ModuleSetting.Action(
            key = "clear",
            label = "מחיקת ההיסטוריה",
            button = "מחק הכל",
        ) {
            val count = BotApp.archive.count()
            BotApp.archive.clear()
            "נמחקו $count הודעות"
        },
    )

    override suspend fun onMessage(message: IncomingMessage, context: ModuleContext): Boolean {
        if (message.isStatus) return false
        if (message.body.isBlank() && message.mediaType.isBlank()) return false
        val keepDays = context.store.number(KEEP_DAYS, 3).first().coerceIn(1, 30)
        runCatching { BotApp.archive.remember(message, keepDays) }
            .onFailure { context.warn("could not record the message: ${it.message}") }
        // Recording is not handling: every other module still sees it.
        return false
    }

    private companion object {
        const val KEEP_DAYS = "keep_days"
    }
}
