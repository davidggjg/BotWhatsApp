package com.botwhatsapp.app.modules

import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.IncomingMessage
import com.botwhatsapp.app.engine.MediaGallery
import kotlinx.coroutines.flow.first
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps a copy of the statuses people post.
 *
 * WhatsApp deletes a status after 24 hours and offers no way to keep one. A
 * linked device receives every status it would show on screen, so saving one is
 * only a matter of writing the file down before it expires.
 *
 * Off by default, and it says plainly what it does: this stores other people's
 * media on the phone, and they are not told. Saving everyone's status is the
 * wide setting; the narrow one is a list of numbers worth keeping.
 */
class StatusSaverModule : BotModule {

    override val id = "status_saver"

    override val title = "שומר סטטוסים"

    override val description =
        "שומר סטטוסים שאחרים מפרסמים לגלריה של הטלפון, לפני שהם נעלמים אחרי 24 שעות. " +
            "הם לא יודעים על זה."

    override val enabledByDefault = false

    override val settings = listOf(
        ModuleSetting.Text(
            key = ONLY_FROM,
            label = "רק מהמספרים האלה",
            help = "מספרים מופרדים בפסיק. ריק = כולם.",
            default = "",
        ),
        ModuleSetting.Toggle(
            key = PHOTOS,
            label = "תמונות",
            default = true,
        ),
        ModuleSetting.Toggle(
            key = VIDEOS,
            label = "סרטונים",
            default = true,
        ),
        ModuleSetting.Toggle(
            key = NOTIFY,
            label = "לשלוח לי הודעה על כל שמירה",
            help = "שורה בהודעות השמורות עם מי פרסם ומה נשמר.",
            default = false,
        ),
        ModuleSetting.Toggle(
            key = SEND_TO_ME,
            label = "לשלוח לי את הסטטוס עצמו",
            help = "הקובץ נשלח להודעות השמורות שלך, לא רק נשמר בגלריה.",
            default = false,
        ),
    )

    override suspend fun onMessage(message: IncomingMessage, context: ModuleContext): Boolean {
        if (!message.isStatus || message.fromMe) return false
        val kind = message.mediaType
        if (kind != "image" && kind != "video") return false

        if (kind == "image" && !context.store.flag(PHOTOS, true).first()) return false
        if (kind == "video" && !context.store.flag(VIDEOS, true).first()) return false

        val wanted = context.store.text(ONLY_FROM, "").first()
            .split(",", "\n")
            .map { it.trim().filter(Char::isDigit) }
            .filter { it.isNotEmpty() }
        if (wanted.isNotEmpty()) {
            val who = message.senderUser.filter(Char::isDigit)
            if (wanted.none { who.endsWith(it) || it.endsWith(who) }) return false
        }

        val info = BotBridge.mediaInfo(message.id).getOrElse {
            context.warn("status from ${message.senderUser}: media unreachable")
            return false
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "status_${message.senderUser}_$stamp." +
            MediaGallery.extensionFor(info.mimeType, kind)
        val temp = File(BotBridge.workDir, name)
        try {
            BotBridge.downloadMedia(message.id, temp).getOrElse {
                context.warn("status from ${message.senderUser}: download failed (${it.message})")
                return false
            }
            val where = MediaGallery.save(
                context.android, temp, name, info.mimeType, kind, ALBUM,
            )
            if (where == null) {
                context.warn("status from ${message.senderUser}: could not be saved to the gallery")
                return false
            }
            val who = message.pushName.ifBlank { message.senderUser }
            context.info("saved a $kind status from $who")
            val self = BotBridge.selfChatJid()
            if (context.store.flag(SEND_TO_ME, false).first() && self.isNotBlank()) {
                BotBridge.sendFile(
                    chat = self,
                    file = temp,
                    kind = kind,
                    caption = "סטטוס של $who",
                    mimeType = info.mimeType,
                ).onFailure { context.warn("could not send the status on: ${it.message}") }
            } else if (context.store.flag(NOTIFY, false).first() && self.isNotBlank()) {
                val what = if (kind == "image") "תמונה" else "סרטון"
                context.send(self, "💾 נשמר $what מהסטטוס של $who")
            }
        } finally {
            temp.delete()
        }
        // Statuses are not commands, but other modules may still want to see
        // them (the archive, for one), so do not claim the message.
        return false
    }

    private companion object {
        const val ONLY_FROM = "only_from"
        const val PHOTOS = "photos"
        const val VIDEOS = "videos"
        const val NOTIFY = "notify"
        const val SEND_TO_ME = "send_to_me"
        const val ALBUM = "BotWhatsApp Statuses"
    }
}
