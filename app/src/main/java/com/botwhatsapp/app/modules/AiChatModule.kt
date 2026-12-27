package com.botwhatsapp.app.modules

import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.IncomingMessage
import com.botwhatsapp.app.engine.GroqChat
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/**
 * Answers messages with a model, in the chats the user picks.
 *
 * This is the one module that can speak to other people on the user's behalf
 * without them having asked for anything, so it is the most carefully fenced:
 * off by default, never in groups, never to a number outside the list, a daily
 * cap, and a hand-off word that makes it stop in that chat until the user says
 * otherwise. None of those are hypothetical risks — a model answering someone's
 * questions as if it were the user is exactly what the fences are for.
 *
 * A short history is kept per chat so a conversation makes sense, and it is
 * dropped when it goes quiet. Context for a model is also a copy of someone's
 * words, so no more of it is kept than a reply needs.
 */
class AiChatModule : BotModule {

    override val id = "ai_chat"

    override val title = "עונה עם AI"

    override val description =
        "עונה להודעות עם מודל שפה דרך Groq, רק בצ'אטים שתגדיר. " +
            "כבוי כברירת מחדל, ולא עובד בקבוצות."

    override val enabledByDefault = false

    override val settings = listOf(
        ModuleSetting.Text(
            key = CHATS,
            label = "מספרים שמותר לענות להם",
            help = "מספרים מופרדים בפסיק. ריק = לא עונה לאף אחד, כדי שהפעלה בטעות לא תשלח כלום.",
            default = "",
        ),
        ModuleSetting.Text(
            key = PROMPT,
            label = "הוראות למודל",
            help = "מי הוא, איך לענות, מה לא לעשות.",
            default = DEFAULT_PROMPT,
            multiline = true,
        ),
        ModuleSetting.Text(
            key = MODEL,
            label = "מודל",
            help = "שמות מודלים ב-Groq מתחלפים. ברירת מחדל: ${GroqChat.DEFAULT_MODEL}",
            default = GroqChat.DEFAULT_MODEL,
        ),
        ModuleSetting.Number(
            key = HISTORY,
            label = "כמה הודעות לזכור",
            help = "כולל התשובות של הבוט.",
            default = 8,
        ),
        ModuleSetting.Number(
            key = DAILY_CAP,
            label = "מקסימום תשובות ביום",
            default = 50,
        ),
        ModuleSetting.Text(
            key = STOP_WORD,
            label = "מילה שמכבה בצ'אט",
            help = "כשאתה כותב אותה בצ'אט, הבוט מפסיק לענות שם עד שתכתוב אותה שוב.",
            default = "עצור",
        ),
    )

    override suspend fun onMessage(message: IncomingMessage, context: ModuleContext): Boolean {
        if (message.isGroup || message.isStatus) return false
        val stopWord = context.store.text(STOP_WORD, "עצור").first().trim()

        // The user's own word, in that chat, is the switch.
        if (message.fromMe) {
            if (stopWord.isNotEmpty() && message.body.trim() == stopWord) {
                val key = pausedKey(message.chat)
                val wasPaused = context.store.readLong(key) > 0
                context.store.writeLong(key, if (wasPaused) 0 else System.currentTimeMillis())
                context.reply(
                    message,
                    if (wasPaused) "🤖 חוזר לענות בצ'אט הזה" else "🤖 מפסיק לענות בצ'אט הזה",
                )
                return true
            }
            return false
        }

        if (message.isSelfChat) return false
        if (message.body.isBlank()) return false
        if (context.store.readLong(pausedKey(message.chat)) > 0) return false

        val allowed = context.store.text(CHATS, "").first()
            .split(",", "\n")
            .map { it.trim().filter(Char::isDigit) }
            .filter { it.isNotEmpty() }
        if (allowed.isEmpty()) return false
        val who = message.chatUser.filter(Char::isDigit)
        if (allowed.none { who.endsWith(it) || it.endsWith(who) }) return false

        val cap = context.store.number(DAILY_CAP, 50).first()
        if (!withinDailyCap(context, cap)) {
            context.warn("daily reply cap of $cap reached")
            return false
        }

        val model = context.store.text(MODEL, GroqChat.DEFAULT_MODEL).first()
            .trim()
            .ifBlank { GroqChat.DEFAULT_MODEL }
        val keep = context.store.number(HISTORY, 8).first().coerceIn(2, 20)
        val history = loadHistory(context, message.chat)

        val turns = buildList {
            add(GroqChat.Turn("system", context.store.text(PROMPT, DEFAULT_PROMPT).first()))
            addAll(history)
            add(GroqChat.Turn("user", message.body))
        }

        BotBridge.setPresence(message.chat, "composing")
        val answer = try {
            GroqChat.complete(turns, model)
        } catch (e: Exception) {
            context.warn("Groq failed: ${e.message}")
            BotBridge.setPresence(message.chat, "paused")
            return false
        }
        BotBridge.setPresence(message.chat, "paused")

        context.reply(message, answer)
        saveHistory(
            context,
            message.chat,
            history + listOf(
                GroqChat.Turn("user", message.body),
                GroqChat.Turn("assistant", answer),
            ),
            keep,
        )
        countReply(context)
        return true
    }

    // -----------------------------------------------------------------

    private fun pausedKey(chat: String) = "paused.${chat.substringBefore('@')}"

    private fun historyKey(chat: String) = "history.${chat.substringBefore('@')}"

    /** Replies are counted per calendar day, reset simply by the day changing. */
    private suspend fun withinDailyCap(context: ModuleContext, cap: Int): Boolean {
        if (cap <= 0) return false
        val today = System.currentTimeMillis() / ONE_DAY_MS
        if (context.store.readLong(DAY_KEY) != today) return true
        return context.store.readLong(COUNT_KEY) < cap
    }

    private suspend fun countReply(context: ModuleContext) {
        val today = System.currentTimeMillis() / ONE_DAY_MS
        if (context.store.readLong(DAY_KEY) != today) {
            context.store.writeLong(DAY_KEY, today)
            context.store.writeLong(COUNT_KEY, 1)
        } else {
            context.store.writeLong(COUNT_KEY, context.store.readLong(COUNT_KEY) + 1)
        }
    }

    private suspend fun loadHistory(context: ModuleContext, chat: String): List<GroqChat.Turn> {
        val raw = context.store.text(historyKey(chat), "").first()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val saved = mutableListOf<GroqChat.Turn>()
            var stale = false
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                if (System.currentTimeMillis() - item.optLong("at") > HISTORY_TTL_MS) {
                    stale = true
                    continue
                }
                saved += GroqChat.Turn(item.getString("role"), item.getString("content"))
            }
            if (stale && saved.isEmpty()) emptyList() else saved
        }.getOrDefault(emptyList())
    }

    private suspend fun saveHistory(
        context: ModuleContext,
        chat: String,
        turns: List<GroqChat.Turn>,
        keep: Int,
    ) {
        val now = System.currentTimeMillis()
        val array = JSONArray()
        turns.takeLast(keep).forEach { turn ->
            array.put(
                JSONObject()
                    .put("role", turn.role)
                    .put("content", turn.content)
                    .put("at", now),
            )
        }
        context.store.setText(historyKey(chat), array.toString())
    }

    private companion object {
        const val CHATS = "chats"
        const val PROMPT = "prompt"
        const val MODEL = "model"
        const val HISTORY = "history_size"
        const val DAILY_CAP = "daily_cap"
        const val STOP_WORD = "stop_word"
        const val DAY_KEY = "count.day"
        const val COUNT_KEY = "count.value"
        const val ONE_DAY_MS = 24L * 60 * 60 * 1000

        /** A conversation that went quiet overnight starts fresh. */
        const val HISTORY_TTL_MS = 6L * 60 * 60 * 1000

        const val DEFAULT_PROMPT =
            "אתה עונה בוואטסאפ בשם בעל המכשיר. ענה בעברית, קצר וענייני, " +
                "בלי להמציא עובדות. אם לא ברור מה רוצים — תשאל. " +
                "אל תתחייב בשמו לפגישות, לתשלומים או להבטחות, " +
                "ואם מבקשים משהו כזה תגיד שתעביר את ההודעה."
    }
}
