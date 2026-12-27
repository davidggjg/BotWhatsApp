package com.botwhatsapp.app.modules

import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.IncomingCall
import kotlinx.coroutines.flow.first

/**
 * Declines incoming WhatsApp calls.
 *
 * WhatsApp has no "do not call me" setting, so the only way to have calls stop
 * is to decline each one as it arrives — which a linked device can do. The
 * caller sees an ordinary decline.
 *
 * Off by default, and deliberately narrow: by default it leaves alone anyone on
 * the allowlist, so turning it on does not quietly cut off the people the user
 * actually wants to hear from. An optional message explains the decline, sent
 * at most once a day to the same number so a persistent caller is not spammed.
 */
class CallBlockerModule : BotModule {

    override val id = "call_blocker"

    override val title = "חוסם שיחות"

    override val description =
        "דוחה אוטומטית שיחות נכנסות בוואטסאפ. אפשר לשלוח הודעה קצרה שמסבירה למה."

    override val enabledByDefault = false

    override val settings = listOf(
        ModuleSetting.Toggle(
            key = ALLOW_LIST,
            label = "לא לחסום מורשים",
            help = "מי שברשימת המורשים יוכל להתקשר כרגיל.",
            default = true,
        ),
        ModuleSetting.Toggle(
            key = VIDEO_ONLY,
            label = "רק שיחות וידאו",
            help = "שיחות קוליות יעברו.",
            default = false,
        ),
        ModuleSetting.Text(
            key = MESSAGE,
            label = "הודעה אחרי דחייה",
            help = "ריק = לא שולח כלום.",
            default = "שיחות כאן חסומות אוטומטית. כתוב לי הודעה ואחזור אליך.",
            multiline = true,
        ),
    )

    override suspend fun onMessage(
        message: com.botwhatsapp.app.core.IncomingMessage,
        context: ModuleContext,
    ): Boolean = false

    override suspend fun onCall(call: IncomingCall, context: ModuleContext): Boolean {
        if (call.isGroup) return false
        if (context.store.flag(VIDEO_ONLY, false).first() && !call.isVideo) return false

        if (context.store.flag(ALLOW_LIST, true).first()) {
            val allowed = BotApp.settings.allowlist.first()
                .split(",", "\n")
                .map { it.trim().filter(Char::isDigit) }
                .filter { it.isNotEmpty() }
            val caller = call.fromUser.filter(Char::isDigit)
            if (allowed.any { caller.endsWith(it) || it.endsWith(caller) }) {
                context.info("call from ${call.fromUser} allowed through")
                return false
            }
        }

        BotBridge.rejectCall(call.from, call.id)
            .onFailure {
                context.warn("could not decline the call: ${it.message}")
                return false
            }
        val kind = if (call.isVideo) "וידאו" else "קולית"
        context.info("declined a $kind call from ${call.fromUser}")

        val note = context.store.text(MESSAGE, "").first()
        if (note.isNotBlank() && !saidRecently(context, call.fromUser)) {
            context.send(call.from, note)
            context.store.writeLong(lastKey(call.fromUser), System.currentTimeMillis())
        }
        return true
    }

    /** One explanation a day per caller: the second call is not a second chance to annoy them. */
    private suspend fun saidRecently(context: ModuleContext, who: String): Boolean {
        val last = context.store.readLong(lastKey(who))
        return last > 0 && System.currentTimeMillis() - last < ONE_DAY_MS
    }

    private fun lastKey(who: String) = "told.$who"

    private companion object {
        const val ALLOW_LIST = "allow_list"
        const val VIDEO_ONLY = "video_only"
        const val MESSAGE = "message"
        const val ONE_DAY_MS = 24L * 60 * 60 * 1000
    }
}
