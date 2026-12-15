package com.botwhatsapp.app.modules

import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.IncomingMessage
import com.botwhatsapp.app.data.MessageArchive
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * Shows what someone deleted.
 *
 * WhatsApp sends a deletion as an ordinary message naming the one to remove,
 * so the only way to show it afterwards is to have kept it. That is why this
 * module is off until the user turns it on, keeps messages for a limited
 * number of days, and says so on its own card.
 */
class DeletedMessagesModule : BotModule {

    override val id = "deleted"

    override val title = "הודעות מחוקות"

    override val description =
        "כשמישהו מוחק הודעה, היא נשלחת אליך להודעות השמורות. כדי שזה יעבוד הבוט " +
            "שומר במכשיר את ההודעות שמגיעות אליך, למספר הימים שתגדיר, ומוחק אותן אחר כך."

    override val enabledByDefault = false

    override val settings = listOf(
        ModuleSetting.Number(
            key = KEY_KEEP_DAYS,
            label = "כמה ימים לשמור הודעות",
            help = "אחרי זה הן נמחקות מהמכשיר.",
            default = 7,
        ),
        ModuleSetting.Toggle(
            key = KEY_WITH_MEDIA,
            label = "לשלוח גם תמונות וסרטונים שנמחקו",
            help = "אפשרי רק אם הקובץ עדיין זמין בוואטסאפ.",
            default = true,
        ),
        ModuleSetting.Toggle(
            key = KEY_DIRECT_ONLY,
            label = "רק שיחות פרטיות",
            help = "דלוק: לא שומר ולא מדווח על קבוצות.",
            default = false,
        ),
        ModuleSetting.Action(
            key = "clear",
            label = "מה ששמור במכשיר",
            help = "מוחק מיד את כל ההודעות ששמורות כאן.",
            button = "מחק הכל",
            run = {
                val had = BotApp.archive.count()
                BotApp.archive.clear()
                "נמחקו $had הודעות"
            },
        ),
    )

    private val archive: MessageArchive get() = BotApp.archive

    override suspend fun onStart(context: ModuleContext) {
        archive.prune(context.store.number(KEY_KEEP_DAYS, 7).first())
    }

    override suspend fun onMessage(message: IncomingMessage, context: ModuleContext): Boolean {
        if (context.store.flag(KEY_DIRECT_ONLY, false).first() && message.isGroup) return false

        if (message.isRevoke) {
            report(message, context)
            // A deletion carries no content of its own; no other module wants it.
            return true
        }

        // Only other people's messages: the user deleting their own is not news.
        if (!message.fromMe && (message.body.isNotBlank() || message.hasMedia)) {
            archive.remember(message, context.store.number(KEY_KEEP_DAYS, 7).first())
        }
        return false
    }

    private suspend fun report(message: IncomingMessage, context: ModuleContext) {
        val original = archive.find(message.revokedId) ?: run {
            context.info("a message was deleted but it was not in the archive")
            return
        }
        val self = BotBridge.selfChatJid()
        if (self.isBlank()) {
            context.warn("not linked yet; cannot report the deleted message")
            return
        }

        val who = original.pushName.ifBlank { original.senderUser }
        val where = if (original.isGroup) "בקבוצה" else "בשיחה עם"
        val text = buildString {
            append("🗑️ *$who מחק הודעה*")
            if (original.body.isNotBlank()) append("\n\n${original.body}")
            if (original.mediaType.isNotBlank() && original.body.isBlank()) {
                append("\n\n(${original.mediaType})")
            }
            append("\n\n_$where ${original.chatUser.ifBlank { original.chat }}_")
        }
        context.send(self, text)

        if (original.mediaType.isNotBlank() && context.store.flag(KEY_WITH_MEDIA, true).first()) {
            sendMedia(original, self, context)
        }
    }

    private suspend fun sendMedia(
        original: MessageArchive.Entry,
        self: String,
        context: ModuleContext,
    ) {
        val info = BotBridge.mediaInfo(original.id).getOrElse {
            context.info("the deleted media is no longer available")
            return
        }
        val file = File(BotBridge.workDir, "deleted_${original.id}")
        try {
            BotBridge.downloadMedia(original.id, file).getOrThrow()
            BotBridge.sendFile(
                chat = self,
                file = file,
                kind = info.mediaType,
                mimeType = info.mimeType,
                seconds = info.seconds,
            ).getOrThrow()
        } catch (e: Exception) {
            context.info("could not resend the deleted media: ${e.message}")
        } finally {
            file.delete()
        }
    }

    private companion object {
        const val KEY_KEEP_DAYS = "keep_days"
        const val KEY_WITH_MEDIA = "with_media"
        const val KEY_DIRECT_ONLY = "direct_only"
    }
}
